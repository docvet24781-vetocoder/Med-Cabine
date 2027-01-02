package com.medcabine.app.data

import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.SaleLineEntity
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SaleRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val operationGate = DatabaseOperationGate(1L)
    private val repository = SaleRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao(),
        stockMovementDao = database.stockMovementDao(),
        operationGate = operationGate
    ) { FIXED_TIME }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun recordsMultiLineSaleAndDecreasesStockAtomically() = runBlocking {
        seedWorkspace()
        val first = seedProduct("sale-a")
        val second = seedProduct("sale-b")
        seedStock(first.id, 5_000L)
        seedStock(second.id, 2_500L)

        val sale = repository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(
                SaleLineDraft(first.id, 1_500L, 2_000L),
                SaleLineDraft(second.id, 500L, 3_000L)
            ),
            occurredAt = SALE_TIME,
            customerName = "  Client Alpha ",
            note = " Ticket 18 "
        )

        assertEquals(OperationType.SALE.name, sale.operationType)
        assertEquals(4_500L, sale.amountMinor)
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM sale_lines WHERE operationId = ?", bind = { it.bindText(1, sale.id) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM sale_requests WHERE operationId = ?", bind = { it.bindText(1, sale.id) }))
        assertEquals(3_500L, database.stockMovementDao().getBalance(WORKSPACE, first.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, second.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'", bind = { it.bindText(1, sale.id) }))
        assertEquals("Client Alpha", database.operationDao().getSaleRequestByOperation(WORKSPACE, sale.id)?.customerName)
    }

    @Test
    fun insufficientStockRejectsEntireSaleWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        val enough = seedProduct("enough")
        val short = seedProduct("short")
        seedStock(enough.id, 5_000L)
        seedStock(short.id, 500L)

        val error = runCatching {
            repository.recordSale(
                WORKSPACE,
                listOf(SaleLineDraft(enough.id, 1_000L, 100L), SaleLineDraft(short.id, 1_000L, 100L))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'", bind = { it.bindText(1, WORKSPACE) }))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE'"))
        assertEquals(5_000L, database.stockMovementDao().getBalance(WORKSPACE, enough.id))
        assertEquals(500L, database.stockMovementDao().getBalance(WORKSPACE, short.id))
    }

    @Test
    fun saleRequestReplayIsIdempotentAndPayloadMismatchIsRejected() = runBlocking {
        seedWorkspace()
        val product = seedProduct("replay")
        seedStock(product.id, 5_000L)
        val request = "sale-replay-1"
        val lines = listOf(SaleLineDraft(product.id, 1_000L, 500L))
        val first = repository.recordSale(WORKSPACE, lines, SALE_TIME, "Client", "Note", request)
        val replay = repository.recordSale(WORKSPACE, lines, SALE_TIME, "Client", "Note", request)
        assertEquals(first.id, replay.id)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE'"))
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))

        val mismatch = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 2_000L, 500L)), SALE_TIME, "Client", "Note", request)
        }.exceptionOrNull()
        assertNotNull(mismatch)
        assertTrue(mismatch!!.message.orEmpty().contains("different sale data"))
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun cancelledSaleRequestCannotBeReplayedAsSuccessfulSale() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancelled-replay")
        seedStock(product.id, 3_000L)
        val request = "cancelled-sale-request"
        val lines = listOf(SaleLineDraft(product.id, 1_000L, 400L))
        val original = repository.recordSale(WORKSPACE, lines, SALE_TIME, requestId = request)
        repository.cancelSale(WORKSPACE, original.id)

        val replayError = runCatching {
            repository.recordSale(WORKSPACE, lines, SALE_TIME, requestId = request)
        }.exceptionOrNull()

        assertNotNull(replayError)
        assertTrue(replayError!!.message.orEmpty().contains("already cancelled"))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
    }

    @Test
    fun saleDraftSurvivesReloadAndIsClearedAtomicallyAfterSale() = runBlocking {
        seedWorkspace()
        val product = seedProduct("draft-product")
        repository.saveSaleDraft(
            workspaceId = WORKSPACE,
            requestId = "sale-draft-request",
            customerName = "Draft Client",
            note = "Resume later",
            lines = listOf(SaleDraftLineInput(product.id, "1.250", "12.50"))
        )

        val restored = repository.loadSaleDraft(WORKSPACE)
        assertNotNull(restored)
        assertEquals("sale-draft-request", restored!!.requestId)
        assertEquals("Draft Client", restored.customerName)
        assertEquals("Resume later", restored.note)
        assertEquals(1, restored.lines.size)
        assertEquals(product.id, restored.lines.single().product.id)
        assertEquals("1.250", restored.lines.single().quantity)
        assertEquals("12.50", restored.lines.single().unitPrice)

        seedStock(product.id, 5_000L)
        repository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 1_250L, 1_250L)),
            occurredAt = SALE_TIME,
            customerName = "Draft Client",
            note = "Resume later",
            requestId = "sale-draft-request"
        )
        assertNull(repository.loadSaleDraft(WORKSPACE))
    }

    @Test
    fun saleDraftsAreIsolatedByWorkspace() = runBlocking {
        seedWorkspace()
        seedWorkspace("other")
        val product = seedProduct("draft-isolated", "other")
        repository.saveSaleDraft(
            workspaceId = "other",
            requestId = "other-draft",
            customerName = "",
            note = "",
            lines = listOf(SaleDraftLineInput(product.id, "2", "3.00"))
        )
        assertNull(repository.loadSaleDraft(WORKSPACE))
        assertEquals("other-draft", repository.loadSaleDraft("other")?.requestId)
    }

    @Test
    fun saleCannotUseForeignWorkspaceProduct() = runBlocking {
        seedWorkspace()
        seedWorkspace("other")
        val foreign = seedProduct("foreign", "other")
        seedStock(foreign.id, 5_000L, "other")
        val error = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(foreign.id, 1_000L, 100L)))
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(5_000L, database.stockMovementDao().getBalance("other", foreign.id))
    }

    @Test
    fun cancellationPostsCompensatingMovementsAndKeepsAuditableSale() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancel")
        seedStock(product.id, 4_000L)
        val sale = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_500L, 700L)))
        val cancelled = repository.cancelSale(WORKSPACE, sale.id)
        assertTrue(cancelled.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'", bind = { it.bindText(1, sale.id) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE id = ? AND isVoided = 1", bind = { it.bindText(1, sale.id) }))
        assertEquals(1, repository.observeSales(WORKSPACE).first().size)

        val replayedCancellation = repository.cancelSale(WORKSPACE, sale.id)
        assertTrue(replayedCancellation.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
            bind = { it.bindText(1, sale.id) }
        ))
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun saleCorrectionsRejectStockMovementsWithBrokenBalanceArithmeticWithoutMutations() = runBlocking {
        seedWorkspace()
        val cancelProduct = seedProduct("broken-arithmetic-cancel")
        val editProduct = seedProduct("broken-arithmetic-edit")
        seedStock(cancelProduct.id, 4_000L)
        seedStock(editProduct.id, 4_000L)

        suspend fun seedCorruptedSale(operationId: String, productId: String, requestId: String) {
            val lineId = "line-" + operationId
            database.operationDao().insert(
                OperationEntity(
                    id = operationId,
                    workspaceId = WORKSPACE,
                    operationType = OperationType.SALE.name,
                    amountMinor = 500L,
                    occurredAt = SALE_TIME,
                    createdAt = FIXED_TIME,
                    note = "Corrupted ledger fixture"
                )
            )
            database.operationDao().insertSaleLines(
                listOf(SaleLineEntity(lineId, WORKSPACE, operationId, productId, 1_000L, 500L, 500L))
            )
            database.operationDao().insertSaleRequest(
                com.medcabine.app.data.local.SaleRequestEntity(
                    WORKSPACE, requestId, operationId, "fixture-fingerprint-" + operationId, null
                )
            )
            database.stockMovementDao().insertAll(
                listOf(
                    StockMovementEntity(
                        id = "movement-" + operationId,
                        workspaceId = WORKSPACE,
                        productId = productId,
                        quantityDeltaMilli = -1_000L,
                        quantityBeforeMilli = 4_000L,
                        quantityAfterMilli = 2_999L,
                        movementType = "SALE",
                        sourceOperationId = operationId,
                        sourceLineId = lineId,
                        reversalOfMovementId = null,
                        idempotencyKey = "key-" + operationId,
                        occurredAt = SALE_TIME,
                        createdAt = FIXED_TIME,
                        note = "Invalid balance arithmetic"
                    )
                )
            )
        }

        seedCorruptedSale("broken-cancel-sale", cancelProduct.id, "broken-cancel-request")
        seedCorruptedSale("broken-edit-sale", editProduct.id, "broken-edit-request")

        val cancellationError = runCatching {
            repository.cancelSale(WORKSPACE, "broken-cancel-sale")
        }.exceptionOrNull()
        val editError = runCatching {
            repository.updateSale(
                workspaceId = WORKSPACE,
                operationId = "broken-edit-sale",
                lines = listOf(SaleLineDraft(editProduct.id, 500L, 600L)),
                requestId = "broken-edit-replacement"
            )
        }.exceptionOrNull()

        assertNotNull("Cancellation must reject a movement whose before/delta/after values disagree.", cancellationError)
        assertNotNull("Editing must reject a movement whose before/delta/after values disagree.", editError)
        assertEquals(false, database.operationDao().getById(WORKSPACE, "broken-cancel-sale")?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, "broken-edit-sale")?.isVoided)
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId IN ('broken-cancel-sale', 'broken-edit-sale') AND movementType IN ('SALE_REVERSAL', 'SALE_EDIT_REVERSAL')"
        ))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, cancelProduct.id))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, editProduct.id))
    }

    @Test
    fun saleHistoryObservationCreatedBeforeQuiescenceIsRejectedWhenCollectedAfterward() = runBlocking {
        seedWorkspace()
        val history = repository.observeSales(WORKSPACE)

        operationGate.awaitQuiescence()

        val historyResult = runCatching { history.first() }

        assertTrue(
            "A sale-history Flow created before quiescence must not start a database observation afterward.",
            historyResult.isFailure
        )
        assertTrue(
            historyResult.exceptionOrNull()?.message.orEmpty().contains("not accepting new consumers")
        )
        assertEquals(0, operationGate.snapshot().activeLeases)
    }

    @Test
    fun saleLineDetailsReadIsRejectedAfterSessionQuiescenceBegins() = runBlocking {
        seedWorkspace()
        val product = seedProduct("sale-details-quiescence")
        seedStock(product.id, 2_000L)
        val sale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 1_000L, 500L)),
            requestId = "sale-details-quiescence-request"
        )

        operationGate.awaitQuiescence()

        val detailsResult = runCatching {
            repository.getSaleLineDetails(WORKSPACE, sale.id)
        }

        assertTrue(
            "Sale detail reads must be rejected once the database session starts quiescing.",
            detailsResult.isFailure
        )
        assertTrue(
            detailsResult.exceptionOrNull()?.message.orEmpty().contains("not accepting new consumers")
        )
        assertEquals(0, operationGate.snapshot().activeLeases)
        assertEquals(false, database.operationDao().getById(WORKSPACE, sale.id)?.isVoided)
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun saleLineDetailsRejectCorruptedLineArithmetic() = runBlocking {
        seedWorkspace()
        val product = seedProduct("broken-detail-financial")
        seedStock(product.id, 2_000L)
        val sale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 1_000L, 500L)),
            requestId = "broken-detail-financial-request"
        )

        database.useWriterConnection { connection ->
            connection.usePrepared("UPDATE sale_lines SET lineTotalMinor = ? WHERE operationId = ?") { statement ->
                statement.bindLong(1, 499L)
                statement.bindText(2, sale.id)
                statement.step()
            }
        }

        val detailsError = runCatching {
            repository.getSaleLineDetails(WORKSPACE, sale.id)
        }.exceptionOrNull()

        assertNotNull(
            "Sale details must reject a line total that disagrees with quantity and unit price.",
            detailsError
        )
        assertEquals(false, database.operationDao().getById(WORKSPACE, sale.id)?.isVoided)
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun saleCorrectionsRejectCorruptedFinancialSnapshotsWithoutMutations() = runBlocking {
        seedWorkspace()
        val cancelProduct = seedProduct("broken-financial-cancel")
        val editProduct = seedProduct("broken-financial-edit")
        seedStock(cancelProduct.id, 4_000L)
        seedStock(editProduct.id, 4_000L)

        val cancellationSale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(cancelProduct.id, 1_000L, 500L)),
            requestId = "broken-financial-cancel-request"
        )
        val editSale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(editProduct.id, 1_000L, 500L)),
            requestId = "broken-financial-edit-request"
        )

        // Corrupt the operation total in one case, and the stored line total in the other.
        database.useWriterConnection { connection ->
            connection.usePrepared("UPDATE operations SET amountMinor = ? WHERE id = ?") { statement ->
                statement.bindLong(1, 499L)
                statement.bindText(2, cancellationSale.id)
                statement.step()
            }
            connection.usePrepared("UPDATE sale_lines SET lineTotalMinor = ? WHERE operationId = ?") { statement ->
                statement.bindLong(1, 499L)
                statement.bindText(2, editSale.id)
                statement.step()
            }
        }

        val cancellationError = runCatching {
            repository.cancelSale(WORKSPACE, cancellationSale.id)
        }.exceptionOrNull()
        val editError = runCatching {
            repository.updateSale(
                workspaceId = WORKSPACE,
                operationId = editSale.id,
                lines = listOf(SaleLineDraft(editProduct.id, 500L, 600L)),
                requestId = "broken-financial-edit-replacement"
            )
        }.exceptionOrNull()

        assertNotNull("Cancellation must reject a sale whose operation total disagrees with its lines.", cancellationError)
        assertNotNull("Editing must reject a sale whose stored line total disagrees with its quantity and price.", editError)
        assertEquals(false, database.operationDao().getById(WORKSPACE, cancellationSale.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, editSale.id)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE operationType = 'SALE' AND isVoided = 0"
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId IN (?, ?) AND movementType IN ('SALE_REVERSAL', 'SALE_EDIT_REVERSAL')",
            bind = {
                it.bindText(1, cancellationSale.id)
                it.bindText(2, editSale.id)
            }
        ))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, cancelProduct.id))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, editProduct.id))
    }

    @Test
    fun cancellationRejectsMismatchedStockLedgerWithoutVoidingSale() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancel-corrupt")
        seedStock(product.id, 4_000L)
        val sale = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_500L, 700L)))
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = "corrupt-sale-movement",
                    workspaceId = WORKSPACE,
                    productId = product.id,
                    quantityDeltaMilli = -100L,
                    quantityBeforeMilli = 2_500L,
                    quantityAfterMilli = 2_400L,
                    movementType = "SALE",
                    sourceOperationId = sale.id,
                    sourceLineId = "missing-sale-line",
                    reversalOfMovementId = null,
                    idempotencyKey = "corrupt-sale-movement-key",
                    occurredAt = SALE_TIME,
                    createdAt = FIXED_TIME,
                    note = "Corrupt test movement"
                )
            )
        )

        val error = runCatching { repository.cancelSale(WORKSPACE, sale.id) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
            bind = { it.bindText(1, sale.id) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE id = ? AND isVoided = 1",
            bind = { it.bindText(1, sale.id) }
        ))
    }


    @Test
    fun editingSaleReversesOriginalAndPostsReplacementAtomically() = runBlocking {
        seedWorkspace()
        val product = seedProduct("edit-sale")
        seedStock(product.id, 10_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 2_000L, 500L)),
            SALE_TIME,
            "Original client",
            "Original note",
            "original-request"
        )

        val replacement = repository.updateSale(
            workspaceId = WORKSPACE,
            operationId = original.id,
            lines = listOf(SaleLineDraft(product.id, 3_000L, 700L)),
            occurredAt = SALE_TIME + 1_000L,
            customerName = "Updated client",
            note = "Corrected quantity",
            requestId = "edit-request-1"
        )

        assertTrue(replacement.id != original.id)
        assertEquals(OperationType.SALE.name, replacement.operationType)
        assertEquals(2_100L, replacement.amountMinor)
        assertTrue(replacement.note.orEmpty().contains(original.id))
        assertEquals(7_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE id = ? AND isVoided = 1",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, replacement.id) }
        ))
        assertEquals("Updated client", database.operationDao()
            .getSaleRequestByOperation(WORKSPACE, replacement.id)?.customerName)
        assertEquals(1, repository.observeSales(WORKSPACE).first().count { it.isVoided })
    }

    @Test
    fun cancellingEarlierSaleAfterLaterSaleRestoresOnlyItsOwnQuantity() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancel-earlier-sale")
        seedStock(product.id, 5_000L)

        val earlierSale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 3_000L, 100L)),
            SALE_TIME,
            requestId = "earlier-sale"
        )
        val laterSale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 2_000L, 100L)),
            SALE_TIME + 1_000L,
            requestId = "later-sale"
        )

        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        repository.cancelSale(WORKSPACE, earlierSale.id)

        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(false, database.operationDao().getById(WORKSPACE, laterSale.id)?.isVoided)
        val reversal = database.stockMovementDao().getBySourceOperation(WORKSPACE, earlierSale.id)
            .single { it.movementType == "SALE_REVERSAL" }
        assertEquals(3_000L, reversal.quantityDeltaMilli)
        assertEquals(0L, reversal.quantityBeforeMilli)
        assertEquals(3_000L, reversal.quantityAfterMilli)
        assertEquals(earlierSale.id, database.stockMovementDao()
            .getByReversalOfMovement(WORKSPACE,
                database.stockMovementDao().getBySourceOperation(WORKSPACE, earlierSale.id)
                    .single { it.movementType == "SALE" }.id
            )?.sourceOperationId)
    }

    @Test
    fun editingSaleCanReplaceProductWithoutLeakingOrDuplicatingStock() = runBlocking {
        seedWorkspace()
        val originalProduct = seedProduct("edit-old-product")
        val replacementProduct = seedProduct("edit-new-product")
        seedStock(originalProduct.id, 4_000L)
        seedStock(replacementProduct.id, 2_500L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(originalProduct.id, 1_500L, 500L)),
            SALE_TIME,
            requestId = "edit-product-original"
        )

        val replacement = repository.updateSale(
            workspaceId = WORKSPACE,
            operationId = original.id,
            lines = listOf(SaleLineDraft(replacementProduct.id, 2_000L, 700L)),
            occurredAt = SALE_TIME + 2_000L,
            requestId = "edit-product-replacement"
        )

        assertTrue(replacement.id != original.id)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, originalProduct.id))
        assertEquals(500L, database.stockMovementDao().getBalance(WORKSPACE, replacementProduct.id))
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(1, database.stockMovementDao().getBySourceOperation(WORKSPACE, original.id)
            .count { it.movementType == "SALE_EDIT_REVERSAL" })
        assertEquals(1, database.stockMovementDao().getBySourceOperation(WORKSPACE, replacement.id)
            .count { it.movementType == "SALE" })
    }

    @Test
    fun saleEditRejectsMismatchedOriginalStockLedgerWithoutWritingChanges() = runBlocking {
        seedWorkspace()
        val product = seedProduct("edit-sale-corrupt-ledger")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 1_500L, 500L)),
            SALE_TIME,
            requestId = "edit-corrupt-original"
        )
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = "edit-corrupt-extra-movement",
                    workspaceId = WORKSPACE,
                    productId = product.id,
                    quantityDeltaMilli = -100L,
                    quantityBeforeMilli = 3_500L,
                    quantityAfterMilli = 3_400L,
                    movementType = "SALE",
                    sourceOperationId = original.id,
                    sourceLineId = "unknown-sale-line",
                    reversalOfMovementId = null,
                    idempotencyKey = "edit-corrupt-extra-key",
                    occurredAt = SALE_TIME,
                    createdAt = FIXED_TIME,
                    note = "Corrupt test movement"
                )
            )
        )

        val error = runCatching {
            repository.updateSale(
                workspaceId = WORKSPACE,
                operationId = original.id,
                lines = listOf(SaleLineDraft(product.id, 1_000L, 700L)),
                requestId = "edit-corrupt-replacement"
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ?",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
    }

    @Test
    fun failedSaleEditLeavesOriginalSaleAndStockUntouched() = runBlocking {
        seedWorkspace()
        val product = seedProduct("edit-sale-insufficient")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 2_000L, 500L)),
            SALE_TIME,
            requestId = "original-insufficient"
        )

        val error = runCatching {
            repository.updateSale(
                workspaceId = WORKSPACE,
                operationId = original.id,
                lines = listOf(SaleLineDraft(product.id, 6_000L, 500L)),
                requestId = "edit-insufficient"
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE id = ? AND isVoided = 1",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
    }

    @Test
    fun saleEditRequestCannotBeReplayedAgainstADifferentOriginalSale() = runBlocking {
        seedWorkspace()
        val product = seedProduct("edit-sale-target-binding")
        seedStock(product.id, 10_000L)
        val firstOriginal = repository.recordSale(
            WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 300L)),
            SALE_TIME, requestId = "target-first-sale"
        )
        val secondOriginal = repository.recordSale(
            WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 350L)),
            SALE_TIME + 1, requestId = "target-second-sale"
        )
        val requestId = "edit-request-target-bound"
        val replacementLines = listOf(SaleLineDraft(product.id, 1_500L, 450L))
        val firstReplacement = repository.updateSale(
            WORKSPACE, firstOriginal.id, replacementLines,
            SALE_TIME + 2, "Client", "Targeted edit", requestId
        )

        val replayAgainstAnotherSale = runCatching {
            repository.updateSale(
                WORKSPACE, secondOriginal.id, replacementLines,
                SALE_TIME + 2, "Client", "Targeted edit", requestId
            )
        }.exceptionOrNull()

        assertNotNull(replayAgainstAnotherSale)
        assertTrue(replayAgainstAnotherSale!!.message.orEmpty().contains("different sale data"))
        assertEquals(false, database.operationDao().getById(WORKSPACE, secondOriginal.id)?.isVoided)
        assertEquals(true, database.operationDao().getById(WORKSPACE, firstOriginal.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, firstReplacement.id)?.isVoided)
        assertEquals(7_500L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(3, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
    }

    @Test
    fun cancelledSaleEditRequestCannotBeReplayedAsActiveSale() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancelled-edit-replay")
        seedStock(product.id, 6_000L)
        val original = repository.recordSale(
            WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)),
            SALE_TIME, requestId = "original-before-cancelled-edit"
        )
        val editRequest = "cancelled-edit-request"
        val replacementLines = listOf(SaleLineDraft(product.id, 1_500L, 300L))
        val replacement = repository.updateSale(
            WORKSPACE, original.id, replacementLines,
            SALE_TIME + 1, requestId = editRequest
        )
        repository.cancelSale(WORKSPACE, replacement.id)

        val replayError = runCatching {
            repository.updateSale(
                WORKSPACE, original.id, replacementLines,
                SALE_TIME + 1, requestId = editRequest
            )
        }.exceptionOrNull()

        assertNotNull(replayError)
        assertTrue(replayError!!.message.orEmpty().contains("already cancelled"))
        assertEquals(true, database.operationDao().getById(WORKSPACE, replacement.id)?.isVoided)
        assertEquals(6_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
    }

    @Test
    fun saleEditRequestReplayIsIdempotentAndRejectsPayloadMismatch() = runBlocking {
        seedWorkspace()
        val product = seedProduct("edit-sale-replay")
        seedStock(product.id, 8_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 1_000L, 300L)),
            SALE_TIME,
            requestId = "original-edit-replay"
        )
        val requestId = "sale-edit-replay"
        val lines = listOf(SaleLineDraft(product.id, 1_500L, 400L))
        val first = repository.updateSale(WORKSPACE, original.id, lines, SALE_TIME, "Client", "Edit", requestId)
        val replay = repository.updateSale(WORKSPACE, original.id, lines, SALE_TIME, "Client", "Edit", requestId)

        assertEquals(first.id, replay.id)
        assertEquals(6_500L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        val mismatch = runCatching {
            repository.updateSale(
                WORKSPACE, original.id,
                listOf(SaleLineDraft(product.id, 2_000L, 400L)),
                SALE_TIME, "Client", "Edit", requestId
            )
        }.exceptionOrNull()
        assertNotNull(mismatch)
        assertTrue(mismatch!!.message.orEmpty().contains("different sale data"))
        assertEquals(6_500L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun saleEditRejectsZeroAndNegativeDatesWithoutMutatingOriginalOrStock() = runBlocking {
        seedWorkspace()
        val product = seedProduct("sale-edit-invalid-date")
        seedStock(product.id, 4_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 1_000L, 500L)),
            SALE_TIME,
            requestId = "sale-edit-invalid-date-original"
        )
        val originalBalance = database.stockMovementDao().getBalance(WORKSPACE, product.id)
        val originalSaleCount = database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        )

        listOf(0L, -1L).forEachIndexed { index, invalidDate ->
            val error = runCatching {
                repository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = listOf(SaleLineDraft(product.id, 1_500L, 600L)),
                    occurredAt = invalidDate,
                    requestId = "sale-edit-invalid-date-$index"
                )
            }.exceptionOrNull()
            assertNotNull("Sale edit date $invalidDate must be rejected.", error)
            assertTrue(error!!.message.orEmpty().contains("Sale date is invalid"))
            assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
            assertEquals(originalBalance, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(originalSaleCount, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
        }
    }

    @Test
    fun concurrentIdenticalSaleRequestsFromSeparateRepositoriesCreateOnlyOneSale() = runBlocking {
        seedWorkspace()
        val firstProduct = seedProduct("concurrent-idempotent-sale-a")
        val secondProduct = seedProduct("concurrent-idempotent-sale-b")
        seedStock(firstProduct.id, 5_000L)
        seedStock(secondProduct.id, 2_500L)
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val lines = listOf(
            SaleLineDraft(firstProduct.id, 1_500L, 200L),
            SaleLineDraft(secondProduct.id, 500L, 300L)
        )
        val requestId = "shared-concurrent-sale-request"
        val start = CompletableDeferred<Unit>()

        val firstAttempt = async(Dispatchers.Default) {
            start.await()
            repository.recordSale(
                WORKSPACE, lines, SALE_TIME, "Concurrent Client", "Same request", requestId
            )
        }
        val secondAttempt = async(Dispatchers.Default) {
            start.await()
            secondRepository.recordSale(
                WORKSPACE, lines, SALE_TIME, "Concurrent Client", "Same request", requestId
            )
        }
        start.complete(Unit)

        val results = listOf(firstAttempt.await(), secondAttempt.await())
        assertEquals(results[0].id, results[1].id)
        assertEquals(OperationType.SALE.name, results[0].operationType)
        assertEquals(false, results[0].isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM sale_requests WHERE workspaceId = ? AND requestId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, requestId) }
        ))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM sale_lines WHERE workspaceId = ? AND operationId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, results[0].id) }
        ))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, results[0].id) }
        ))
        assertEquals(3_500L, database.stockMovementDao().getBalance(WORKSPACE, firstProduct.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, secondProduct.id))
        assertEquals(450L, results[0].amountMinor)
        assertEquals(0, database.readInt(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE workspaceId = ? AND productId IN (?, ?)
              AND quantityAfterMilli != quantityBeforeMilli + quantityDeltaMilli
            """.trimIndent(),
            bind = {
                it.bindText(1, WORKSPACE)
                it.bindText(2, firstProduct.id)
                it.bindText(3, secondProduct.id)
            }
        ))
    }

    @Test
    fun concurrentSaleEditAndCancellationFromSeparateRepositoriesPreserveStockAndAudit() = runBlocking {
        seedWorkspace()
        val product = seedProduct("sale-edit-cancel-race")
        seedStock(product.id, 10_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            requestId = "sale-edit-cancel-race-original"
        )
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()

        val editAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                repository.updateSale(
                    WORKSPACE,
                    original.id,
                    listOf(SaleLineDraft(product.id, 3_000L, 300L)),
                    SALE_TIME,
                    "Concurrent edit client",
                    "Concurrent edit",
                    "sale-edit-cancel-race-edit"
                )
            }
        }
        val cancellationAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { secondRepository.cancelSale(WORKSPACE, original.id) }
        }
        start.complete(Unit)

        val editResult = editAttempt.await()
        val cancellationResult = cancellationAttempt.await()
        assertTrue("Cancellation must observe a valid serialized state.", cancellationResult.isSuccess)
        assertTrue("The original operation must remain in the audit history.",
            database.operationDao().getById(WORKSPACE, original.id)?.isVoided == true)

        if (editResult.isSuccess) {
            val replacement = editResult.getOrThrow()
            assertTrue(replacement.id != original.id)
            assertEquals(false, replacement.isVoided)
            assertEquals(7_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            val replacementMovement = database.stockMovementDao()
                .getBySourceOperation(WORKSPACE, replacement.id).single()
            assertEquals(-3_000L, replacementMovement.quantityDeltaMilli)
            assertEquals(10_000L, replacementMovement.quantityBeforeMilli)
            assertEquals(7_000L, replacementMovement.quantityAfterMilli)
        } else {
            assertTrue(
                "Edit may fail only because cancellation won the transaction race.",
                editResult.exceptionOrNull()?.message.orEmpty().contains("Only an active sale can be edited")
            )
            assertEquals(10_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
        }

        assertEquals(0, database.readInt(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE workspaceId = ? AND productId = ?
              AND quantityAfterMilli != quantityBeforeMilli + quantityDeltaMilli
            """.trimIndent(),
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
        assertEquals(
            if (editResult.isSuccess) 4 else 3,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
    }

    @Test
    fun concurrentSaleEditAndManualStockRemovalCannotConsumeTheSameUnitsTwice() = runBlocking {
        seedWorkspace()
        val product = seedProduct("sale-edit-adjustment-race")
        seedStock(product.id, 10_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            requestId = "sale-edit-adjustment-original"
        )
        val inventory = InventoryRepository(
            database = database,
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()

        val editAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                repository.updateSale(
                    WORKSPACE,
                    original.id,
                    listOf(SaleLineDraft(product.id, 3_000L, 300L)),
                    SALE_TIME,
                    "Concurrent edit client",
                    "Edit racing stock removal",
                    "sale-edit-adjustment-edit"
                )
            }
        }
        val adjustmentAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                inventory.adjustStock(
                    WORKSPACE,
                    product.id,
                    -8_000L,
                    "Concurrent physical stock removal",
                    "sale-edit-adjustment-removal"
                )
            }
        }
        start.complete(Unit)

        val editResult = editAttempt.await()
        val adjustmentResult = adjustmentAttempt.await()
        assertTrue(
            "Exactly one operation may consume the same available stock.",
            editResult.isSuccess != adjustmentResult.isSuccess
        )

        if (editResult.isSuccess) {
            val replacement = editResult.getOrThrow()
            assertTrue(replacement.id != original.id)
            assertTrue("The manual removal must fail after the edit consumes stock.",
                adjustmentResult.isFailure)
            assertEquals(7_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE movementType = 'ADJUSTMENT_OUT'",
            ))
        } else {
            assertTrue(
                "Sale edit may fail only when the manual removal commits first.",
                editResult.exceptionOrNull()?.message.orEmpty().contains("Insufficient stock")
            )
            assertTrue(adjustmentResult.isSuccess)
            assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE movementType = 'ADJUSTMENT_OUT'",
            ))
        }

        assertEquals(0, database.readInt(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE workspaceId = ? AND productId = ?
              AND quantityAfterMilli != quantityBeforeMilli + quantityDeltaMilli
            """.trimIndent(),
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
        assertEquals(
            if (editResult.isSuccess) 4 else 3,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
    }

    @Test
    fun concurrentSalesCannotOversellTheSameStock() = runBlocking {
        seedWorkspace()
        val product = seedProduct("concurrent-sale-stock")
        seedStock(product.id, 5_000L)
        val lines = listOf(SaleLineDraft(product.id, 3_000L, 250L))
        val start = CompletableDeferred<Unit>()

        val attempts = listOf("concurrent-sale-a", "concurrent-sale-b").map { requestId ->
            async(Dispatchers.Default) {
                start.await()
                runCatching {
                    repository.recordSale(
                        WORKSPACE, lines, SALE_TIME, "Concurrent client", null, requestId
                    )
                }
            }
        }
        start.complete(Unit)
        val results = attempts.map { it.await() }

        assertEquals("Exactly one sale may consume the available stock", 1, results.count { it.isSuccess })
        assertEquals("The losing sale must fail for insufficient stock", 1, results.count { it.isFailure })
        assertTrue(
            results.single { it.isFailure }.exceptionOrNull()?.message.orEmpty()
                .contains("Insufficient stock")
        )
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
    }

    @Test
    fun concurrentSaleCancellationAndManualRemovalPreserveSerializedStockLedger() = runBlocking {
        seedWorkspace()
        val product = seedProduct("sale-cancel-adjust-race")
        seedStock(product.id, 5_000L)
        val sale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 3_000L, 250L)),
            requestId = "sale-cancel-adjust-race-sale"
        )
        val inventoryRepository = InventoryRepository(
            database = database,
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao()
        )
        val start = CompletableDeferred<Unit>()

        val cancellation = async(Dispatchers.Default) {
            start.await()
            runCatching { repository.cancelSale(WORKSPACE, sale.id) }
        }
        val manualRemoval = async(Dispatchers.Default) {
            start.await()
            runCatching {
                inventoryRepository.adjustStock(
                    WORKSPACE,
                    product.id,
                    -3_000L,
                    "Concurrent physical stock removal",
                    "sale-cancel-adjust-race-adjustment"
                )
            }
        }
        start.complete(Unit)

        val cancellationResult = cancellation.await()
        val adjustmentResult = manualRemoval.await()

        assertTrue("Sale cancellation must complete.", cancellationResult.isSuccess)
        val saleReversal = database.stockMovementDao()
            .getBySourceOperation(WORKSPACE, sale.id)
            .single { it.movementType == "SALE_REVERSAL" }
        assertEquals(2_000L, saleReversal.quantityBeforeMilli)
        assertEquals(5_000L, saleReversal.quantityAfterMilli)
        if (adjustmentResult.isSuccess) {
            val adjustment = database.stockMovementDao().getByIdempotencyKey(
                WORKSPACE, "stock-adjustment:sale-cancel-adjust-race-adjustment"
            )
            assertNotNull(adjustment)
            assertEquals(5_000L, adjustment!!.quantityBeforeMilli)
            assertEquals(2_000L, adjustment.quantityAfterMilli)
        } else {
            assertTrue(
                adjustmentResult.exceptionOrNull()?.message.orEmpty()
                    .contains("negative")
            )
        }
        assertEquals(true, database.operationDao().getById(WORKSPACE, sale.id)?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
            bind = { it.bindText(1, sale.id) }
        ))
        assertEquals(
            if (adjustmentResult.isSuccess) 1 else 0,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ? AND movementType = 'ADJUSTMENT_OUT'",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
        assertEquals(
            if (adjustmentResult.isSuccess) 2_000L else 5_000L,
            database.stockMovementDao().getBalance(WORKSPACE, product.id)
        )
        assertEquals(0, database.readInt(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE workspaceId = ? AND productId = ?
              AND quantityAfterMilli != quantityBeforeMilli + quantityDeltaMilli
            """.trimIndent(),
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
        assertEquals(
            if (adjustmentResult.isSuccess) 4 else 3,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
    }

    @Test
    fun concurrentSaleCancellationAndNewSaleNeverDoubleConsumeStock() = runBlocking {
        seedWorkspace()
        val product = seedProduct("sale-cancel-new-sale-race")
        seedStock(product.id, 5_000L)
        val originalSale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 3_000L, 250L)),
            requestId = "sale-cancel-new-sale-original"
        )
        val start = CompletableDeferred<Unit>()

        val cancellation = async(Dispatchers.Default) {
            start.await()
            runCatching { repository.cancelSale(WORKSPACE, originalSale.id) }
        }
        val newSale = async(Dispatchers.Default) {
            start.await()
            runCatching {
                repository.recordSale(
                    WORKSPACE,
                    listOf(SaleLineDraft(product.id, 4_000L, 300L)),
                    requestId = "sale-cancel-new-sale-competing"
                )
            }
        }
        start.complete(Unit)

        val cancellationResult = cancellation.await()
        val newSaleResult = newSale.await()

        assertTrue("The original sale cancellation must complete.", cancellationResult.isSuccess)
        val originalMovements = database.stockMovementDao()
            .getBySourceOperation(WORKSPACE, originalSale.id)
        val originalIssue = originalMovements.single { it.movementType == "SALE" }
        val originalReversal = originalMovements.single { it.movementType == "SALE_REVERSAL" }
        assertEquals(-3_000L, originalIssue.quantityDeltaMilli)
        assertEquals(2_000L, originalIssue.quantityAfterMilli)
        assertEquals(2_000L, originalReversal.quantityBeforeMilli)
        assertEquals(5_000L, originalReversal.quantityAfterMilli)
        assertEquals(originalIssue.id, originalReversal.reversalOfMovementId)
        assertEquals(true, database.operationDao().getById(WORKSPACE, originalSale.id)?.isVoided)

        if (newSaleResult.isSuccess) {
            val replacement = newSaleResult.getOrThrow()
            val replacementMovement = database.stockMovementDao()
                .getBySourceOperation(WORKSPACE, replacement.id)
                .single()
            assertEquals("SALE", replacementMovement.movementType)
            assertEquals(-4_000L, replacementMovement.quantityDeltaMilli)
            assertEquals(5_000L, replacementMovement.quantityBeforeMilli)
            assertEquals(1_000L, replacementMovement.quantityAfterMilli)
            assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
        } else {
            assertTrue(
                "The competing sale may fail only while the original stock is still consumed.",
                newSaleResult.exceptionOrNull()?.message.orEmpty().contains("Insufficient stock")
            )
            assertEquals(5_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
        }
        assertEquals(0, database.readInt(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE workspaceId = ? AND productId = ?
              AND quantityAfterMilli != quantityBeforeMilli + quantityDeltaMilli
            """.trimIndent(),
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
        assertEquals(
            if (newSaleResult.isSuccess) 4 else 3,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
    }

    @Test
    fun concurrentCancellationFromSeparateRepositoriesPostsOnlyOneReversal() = runBlocking {
        seedWorkspace()
        val product = seedProduct("duplicate-sale-cancellation")
        seedStock(product.id, 5_000L)
        val sale = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 2_000L, 350L)),
            requestId = "duplicate-sale-cancellation-original"
        )
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()

        val firstCancellation = async(Dispatchers.Default) {
            start.await()
            runCatching { repository.cancelSale(WORKSPACE, sale.id) }
        }
        val secondCancellation = async(Dispatchers.Default) {
            start.await()
            runCatching { secondRepository.cancelSale(WORKSPACE, sale.id) }
        }
        start.complete(Unit)

        val results = listOf(firstCancellation.await(), secondCancellation.await())

        assertEquals("Both callers should observe the same successful cancellation.", 2, results.count { it.isSuccess })
        val cancelledOperations = results.map { it.getOrThrow() }
        assertTrue(cancelledOperations.all { it.id == sale.id && it.isVoided })
        assertEquals(true, database.operationDao().getById(WORKSPACE, sale.id)?.isVoided)

        val movements = database.stockMovementDao().getBySourceOperation(WORKSPACE, sale.id)
        val issue = movements.single { it.movementType == "SALE" }
        val reversal = movements.single { it.movementType == "SALE_REVERSAL" }
        assertEquals(-2_000L, issue.quantityDeltaMilli)
        assertEquals(3_000L, issue.quantityAfterMilli)
        assertEquals(3_000L, reversal.quantityBeforeMilli)
        assertEquals(5_000L, reversal.quantityAfterMilli)
        assertEquals(issue.id, reversal.reversalOfMovementId)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
            bind = { it.bindText(1, sale.id) }
        ))
        assertEquals(5_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(3, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
        assertEquals(0, database.readInt(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE workspaceId = ? AND productId = ?
              AND quantityAfterMilli != quantityBeforeMilli + quantityDeltaMilli
            """.trimIndent(),
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
    }


    @Test
    fun archivedWorkspaceRejectsSaleAndDraftWritesWithoutPartialMutations() = runBlocking {
        seedWorkspace()
        val product = seedProduct("archived-sale")
        seedStock(product.id, 3_000L)
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME)

        val draftError = runCatching {
            repository.saveSaleDraft(
                WORKSPACE, "archived-draft-request", "Client", "Draft",
                listOf(SaleDraftLineInput(product.id, "1", "100"))
            )
        }.exceptionOrNull()
        val saleError = runCatching {
            repository.recordSale(
                WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 100L)),
                requestId = "archived-sale-request"
            )
        }.exceptionOrNull()

        assertNotNull(draftError)
        assertNotNull(saleError)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_requests"))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun archivedWorkspaceRejectsSaleCorrectionWithoutVoidingOriginalOrChangingStock() = runBlocking {
        seedWorkspace()
        val product = seedProduct("archived-sale-edit")
        seedStock(product.id, 4_000L)
        val original = repository.recordSale(
            WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)),
            requestId = "sale-before-archive"
        )
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME)

        val error = runCatching {
            repository.updateSale(
                WORKSPACE, original.id,
                listOf(SaleLineDraft(product.id, 1_500L, 250L)),
                requestId = "sale-edit-after-archive"
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE'"))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun cancelSaleRejectsSaleMovementAlreadyLinkedAsAReversalWithoutMutations() = runBlocking {
        seedWorkspace()
        val product = seedProduct("corrupt-sale-reversal-link")
        seedStock(product.id, 4_000L)
        val operationId = "corrupt-sale-operation"
        val lineId = "corrupt-sale-line"
        val openingMovementId = "opening-" + WORKSPACE + "-" + product.id
        database.operationDao().insert(
            OperationEntity(
                id = operationId,
                workspaceId = WORKSPACE,
                operationType = OperationType.SALE.name,
                amountMinor = 200L,
                occurredAt = SALE_TIME,
                createdAt = FIXED_TIME,
                note = null
            )
        )
        database.operationDao().insertSaleLines(
            listOf(
                SaleLineEntity(
                    id = lineId,
                    workspaceId = WORKSPACE,
                    operationId = operationId,
                    productId = product.id,
                    quantityMilli = 1_000L,
                    unitPriceMinor = 200L,
                    lineTotalMinor = 200L
                )
            )
        )
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = "corrupt-sale-movement",
                    workspaceId = WORKSPACE,
                    productId = product.id,
                    quantityDeltaMilli = -1_000L,
                    quantityBeforeMilli = 4_000L,
                    quantityAfterMilli = 3_000L,
                    movementType = "SALE",
                    sourceOperationId = operationId,
                    sourceLineId = lineId,
                    reversalOfMovementId = openingMovementId,
                    idempotencyKey = "corrupt-sale-movement-key",
                    occurredAt = SALE_TIME,
                    createdAt = FIXED_TIME,
                    note = "Corrupted sale ledger fixture"
                )
            )
        )

        val error = runCatching {
            repository.cancelSale(WORKSPACE, operationId)
        }.exceptionOrNull()

        assertNotNull("Cancellation must reject a SALE movement already linked as a reversal", error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, operationId)?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, operationId) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
            bind = { it.bindText(1, operationId) }
        ))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun archivedWorkspaceRejectsSaleCancellationWithoutVoidingOrChangingStock() = runBlocking {
        seedWorkspace()
        val product = seedProduct("archived-sale-cancel")
        seedStock(product.id, 4_000L)
        val original = repository.recordSale(
            WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)),
            requestId = "sale-before-cancel-archive"
        )
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME)

        val error = runCatching {
            repository.cancelSale(WORKSPACE, original.id)
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE_REVERSAL'"))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }


    @Test
    fun saleDraftRejectsBlankWorkspaceWithoutWriting() = runBlocking {
        val error = runCatching {
            repository.saveSaleDraft("", "request", "", "", emptyList())
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsBlankRequestIdWithoutWriting() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.saveSaleDraft(WORKSPACE, "  ", "Client", "Note", emptyList())
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsRequestIdBeyondPolicyLimitWithoutWriting() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.saveSaleDraft(WORKSPACE, "r".repeat(121), "Client", "Note", emptyList())
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsCustomerNameBeyondPolicyLimitWithoutWriting() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.saveSaleDraft(WORKSPACE, "request", "c".repeat(121), "", emptyList())
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsNoteBeyondPolicyLimitWithoutWriting() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.saveSaleDraft(WORKSPACE, "request", "", "n".repeat(2_001), emptyList())
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsMoreThanTwoHundredLinesWithoutWriting() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.saveSaleDraft(
                WORKSPACE,
                "request",
                "",
                "",
                List(201) { index -> SaleDraftLineInput("product-$index", "1", "1") }
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsBlankProductIdentifierWithoutWriting() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.saveSaleDraft(
                WORKSPACE,
                "request",
                "",
                "",
                listOf(SaleDraftLineInput(" ", "1", "1"))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsQuantityTextBeyondPolicyLimitWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("draft-long-quantity")
        val error = runCatching {
            repository.saveSaleDraft(
                WORKSPACE,
                "request",
                "",
                "",
                listOf(SaleDraftLineInput(product.id, "1".repeat(25), "1"))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsUnitPriceTextBeyondPolicyLimitWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("draft-long-price")
        val error = runCatching {
            repository.saveSaleDraft(
                WORKSPACE,
                "request",
                "",
                "",
                listOf(SaleDraftLineInput(product.id, "1", "1".repeat(25)))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun saleDraftRejectsArchivedWorkspaceWithoutWriting() = runBlocking {
        database.workspaceDao().insert(
            WorkspaceEntity(WORKSPACE, "Archived workspace", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME, true)
        )
        val error = runCatching {
            repository.saveSaleDraft(WORKSPACE, "request", "Client", "Note", emptyList())
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
    }

    @Test
    fun cancelSaleRejectsMissingOperationWithoutWritingReversal() = runBlocking {
        seedWorkspace()
        val error = runCatching { repository.cancelSale(WORKSPACE, "missing-sale") }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE_REVERSAL'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId = ?", bind = { it.bindText(1, WORKSPACE) }))
    }

    @Test
    fun cancelSaleRejectsOperationFromAnotherWorkspaceWithoutMutation() = runBlocking {
        seedWorkspace()
        seedWorkspace("other")
        val product = seedProduct("foreign-cancel-sale", "other")
        seedStock(product.id, 2_000L, "other")
        val foreignSale = repository.recordSale("other", listOf(SaleLineDraft(product.id, 500L, 100L)))
        val error = runCatching { repository.cancelSale(WORKSPACE, foreignSale.id) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById("other", foreignSale.id)?.isVoided)
        assertEquals(1_500L, database.stockMovementDao().getBalance("other", product.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'", bind = { it.bindText(1, foreignSale.id) }))
    }

    @Test
    fun cancelSaleRejectsNonSaleOperationWithoutMutation() = runBlocking {
        seedWorkspace()
        val expense = OperationEntity(
            id = "not-a-sale", workspaceId = WORKSPACE, operationType = OperationType.EXPENSE.name,
            amountMinor = 500L, occurredAt = SALE_TIME, createdAt = FIXED_TIME, note = "Expense"
        )
        database.operationDao().insert(expense)
        val error = runCatching { repository.cancelSale(WORKSPACE, expense.id) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, expense.id)?.isVoided)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE_REVERSAL'"))
    }

    @Test
    fun updateSaleRejectsOriginalSaleFromAnotherWorkspaceWithoutMutation() = runBlocking {
        seedWorkspace()
        seedWorkspace("other")
        val foreignProduct = seedProduct("foreign-original", "other")
        seedStock(foreignProduct.id, 3_000L, "other")
        val original = repository.recordSale("other", listOf(SaleLineDraft(foreignProduct.id, 1_000L, 200L)))
        val localProduct = seedProduct("local-replacement")
        seedStock(localProduct.id, 2_000L)
        val error = runCatching {
            repository.updateSale(WORKSPACE, original.id, listOf(SaleLineDraft(localProduct.id, 500L, 300L)), requestId = "foreign-original-edit")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById("other", original.id)?.isVoided)
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, localProduct.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance("other", foreignProduct.id))
    }

    @Test
    fun updateSaleRejectsNonSaleOriginalWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("non-sale-edit")
        seedStock(product.id, 2_000L)
        val expense = OperationEntity(
            id = "expense-for-edit", workspaceId = WORKSPACE, operationType = OperationType.EXPENSE.name,
            amountMinor = 500L, occurredAt = SALE_TIME, createdAt = FIXED_TIME, note = "Expense"
        )
        database.operationDao().insert(expense)
        val error = runCatching {
            repository.updateSale(WORKSPACE, expense.id, listOf(SaleLineDraft(product.id, 500L, 200L)), requestId = "non-sale-edit-request")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, expense.id)?.isVoided)
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsArchivedReplacementProductWithoutVoidingOriginal() = runBlocking {
        seedWorkspace()
        val originalProduct = seedProduct("active-original-for-archived-replacement")
        val archivedReplacement = seedProduct("archived-replacement")
        seedStock(originalProduct.id, 4_000L)
        seedStock(archivedReplacement.id, 3_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(originalProduct.id, 1_000L, 200L)))
        database.productDao().setArchived(WORKSPACE, archivedReplacement.id, true, FIXED_TIME)
        val error = runCatching {
            repository.updateSale(WORKSPACE, original.id, listOf(SaleLineDraft(archivedReplacement.id, 500L, 300L)), requestId = "archived-replacement-edit")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, originalProduct.id))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, archivedReplacement.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE_EDIT_REVERSAL'"))
    }

    @Test
    fun updateSaleRejectsForeignWorkspaceReplacementProductWithoutVoidingOriginal() = runBlocking {
        seedWorkspace()
        seedWorkspace("other")
        val originalProduct = seedProduct("original-for-foreign-replacement")
        val foreignProduct = seedProduct("foreign-replacement", "other")
        seedStock(originalProduct.id, 4_000L)
        seedStock(foreignProduct.id, 3_000L, "other")
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(originalProduct.id, 1_000L, 200L)))
        val error = runCatching {
            repository.updateSale(WORKSPACE, original.id, listOf(SaleLineDraft(foreignProduct.id, 500L, 300L)), requestId = "foreign-replacement-edit")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, originalProduct.id))
        assertEquals(3_000L, database.stockMovementDao().getBalance("other", foreignProduct.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'", bind = { it.bindText(1, "other") }))
    }

    @Test
    fun updateSaleRejectsDuplicateReplacementProductsWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        val product = seedProduct("duplicate-replacement")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val error = runCatching {
            repository.updateSale(WORKSPACE, original.id, listOf(SaleLineDraft(product.id, 500L, 200L), SaleLineDraft(product.id, 250L, 300L)), requestId = "duplicate-replacement-edit")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'", bind = { it.bindText(1, WORKSPACE) }))
    }

    @Test
    fun updateSaleRejectsEmptyReplacementLinesWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        val product = seedProduct("empty-replacement")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val error = runCatching {
            repository.updateSale(WORKSPACE, original.id, emptyList(), requestId = "empty-replacement-edit")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun updateSaleRejectsUnknownOriginalWithoutMutatingStockOrHistory() = runBlocking {
        seedWorkspace()
        val product = seedProduct("unknown-original")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.updateSale(WORKSPACE, "unknown-sale-reference", listOf(SaleLineDraft(product.id, 500L, 200L)), requestId = "unknown-original-edit")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType IN ('SALE', 'SALE_EDIT_REVERSAL')"))
    }


    @Test
    fun recordSaleRejectsBlankWorkspaceWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("blank-workspace-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(" ", listOf(SaleLineDraft(product.id, 500L, 200L)))
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsBlankRequestIdWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("blank-request-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 500L, 200L)), requestId = " ")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsOversizedRequestIdWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("oversized-request-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 500L, 200L)), requestId = "r".repeat(121))
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsEmptyLinesWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("empty-lines-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(WORKSPACE, emptyList())
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsBlankProductIdWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("blank-product-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(" ", 500L, 200L)))
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsZeroQuantityWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("zero-quantity-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 0L, 200L)))
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsNegativeUnitPriceWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("negative-price-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 500L, -1L)))
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsDuplicateProductsWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        val product = seedProduct("duplicate-product-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(
                WORKSPACE,
                listOf(SaleLineDraft(product.id, 500L, 200L), SaleLineDraft(product.id, 250L, 300L))
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsOversizedCustomerNameWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("oversized-customer-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(
                WORKSPACE,
                listOf(SaleLineDraft(product.id, 500L, 200L)),
                customerName = "c".repeat(121)
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun recordSaleRejectsOversizedNoteWithoutWriting() = runBlocking {
        seedWorkspace()
        val product = seedProduct("oversized-note-sale")
        seedStock(product.id, 2_000L)
        val error = runCatching {
            repository.recordSale(
                WORKSPACE,
                listOf(SaleLineDraft(product.id, 500L, 200L)),
                note = "n".repeat(2_001)
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    // Invalid edit inputs must leave the original sale and stock ledger untouched.
    @Test
    fun updateSaleRejectsBlankRequestIdWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsBlankRequestIdWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 500L, 200L)), requestId = " "
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsOversizedRequestIdWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsOversizedRequestIdWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 500L, 200L)), requestId = "r".repeat(121)
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsBlankProductIdWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsBlankProductIdWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(" ", 500L, 200L))
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsZeroQuantityWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsZeroQuantityWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 0L, 200L))
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsNegativeQuantityWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsNegativeQuantityWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, -1L, 200L))
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsNegativeUnitPriceWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsNegativeUnitPriceWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 500L, -1L))
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsOversizedCustomerNameWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsOversizedCustomerNameWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 500L, 200L)), customerName = "c".repeat(121)
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsOversizedNoteWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsOversizedNoteWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 500L, 200L)), note = "n".repeat(2_001)
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsDuplicateProductsWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsDuplicateProductsWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 500L, 200L), SaleLineDraft(product.id, 250L, 300L))
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    @Test
    fun updateSaleRejectsEmptyLinesWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("updateSaleRejectsEmptyLinesWithoutMutation")
        seedStock(product.id, 5_000L)
        val original = repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 1_000L, 200L)))
        val movementCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val saleCount = database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'")
        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                emptyList()
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(movementCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(saleCount, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
    }

    private suspend fun seedWorkspace(id: String = WORKSPACE) {
        database.workspaceDao().insert(
            WorkspaceEntity(id, "Workspace " + id, "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun seedProduct(id: String, workspaceId: String = WORKSPACE): ProductEntity =
        ProductEntity(id, workspaceId, "Product " + id, null, "piece", null, null, FIXED_TIME, FIXED_TIME)
            .also { database.productDao().insertProduct(it) }

    private suspend fun seedStock(productId: String, quantity: Long, workspaceId: String = WORKSPACE) {
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = "opening-" + workspaceId + "-" + productId,
                    workspaceId = workspaceId,
                    productId = productId,
                    quantityDeltaMilli = quantity,
                    quantityBeforeMilli = 0L,
                    quantityAfterMilli = quantity,
                    movementType = "ADJUSTMENT_IN",
                    sourceOperationId = null,
                    sourceLineId = null,
                    reversalOfMovementId = null,
                    idempotencyKey = "opening-" + workspaceId + "-" + productId,
                    occurredAt = FIXED_TIME,
                    createdAt = FIXED_TIME,
                    note = "Opening stock"
                )
            )
        )
    }

    private companion object {
        const val WORKSPACE = "sale-workspace"
        const val FIXED_TIME = 1_800_000_000_000L
        const val SALE_TIME = 1_799_000_000_000L
    }
}
