package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationRepositoryTest {
    private data class PurchaseLineRow(val productId: String, val quantityMilli: Long, val unitPriceMinor: Long, val lineTotalMinor: Long)
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = OperationRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao()
    ) { FIXED_RECORDED_AT }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun recordsMultiLinePurchaseSupplierAndImmutablePriceHistoryAtomically() = runBlocking {
        seedWorkspace()
        val first = seedProduct("product-1", "Produit A")
        val second = seedProduct("product-2", "Produit B")

        val purchase = repository.recordPurchase(
            workspaceId = WORKSPACE_ID,
            lines = listOf(
                PurchaseLineDraft(first.id, quantityMilli = 1_500L, unitPriceMinor = 1_250L),
                PurchaseLineDraft(second.id, quantityMilli = 2_000L, unitPriceMinor = 500L)
            ),
            occurredAt = PURCHASE_DATE,
            supplierName = "  Fournisseur Alpha  ",
            note = "  Facture 2026-001  "
        )

        assertEquals(OperationType.PURCHASE.name, purchase.operationType)
        assertEquals(2_875L, purchase.amountMinor)
        assertEquals(PURCHASE_DATE, purchase.occurredAt)
        assertEquals(FIXED_RECORDED_AT, purchase.createdAt)
        assertEquals("Fournisseur Alpha", purchase.supplierName)
        assertEquals("Facture 2026-001", purchase.note)

        val lines = database.readRows(
            "SELECT productId, quantityMilli, unitPriceMinor, lineTotalMinor FROM purchase_lines WHERE operationId = ? ORDER BY productId",
            bind = { it.bindText(1, purchase.id) }
        ) { statement ->
            PurchaseLineRow(
                productId = statement.getText(0),
                quantityMilli = statement.getLong(1),
                unitPriceMinor = statement.getLong(2),
                lineTotalMinor = statement.getLong(3)
            )
        }
        assertEquals(2, lines.size)
        assertEquals(PurchaseLineRow(first.id, 1_500L, 1_250L, 1_875L), lines[0])
        assertEquals(PurchaseLineRow(second.id, 2_000L, 500L, 1_000L), lines[1])

        val firstUpdated = database.productDao().getProduct(WORKSPACE_ID, first.id)
        val secondUpdated = database.productDao().getProduct(WORKSPACE_ID, second.id)
        assertEquals(1_250L, firstUpdated?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE, firstUpdated?.latestPurchaseAt)
        assertEquals(500L, secondUpdated?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE, secondUpdated?.latestPurchaseAt)

        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE purchaseOperationId = ?",
            bind = { it.bindText(1, purchase.id) }
        ))

        assertEquals(1_500L, database.stockMovementDao().getBalance(WORKSPACE_ID, first.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, second.id))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, purchase.id) }
        ))
    }

    @Test
    fun rejectsDuplicateForeignWorkspaceAndArchivedProductsWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val active = seedProduct("active-product", "Produit actif")
        val foreign = seedProduct("foreign-product", "Produit étranger", "other-workspace")
        val archived = seedProduct("archived-product", "Produit archivé")
        database.productDao().setArchived(WORKSPACE_ID, archived.id, true, FIXED_RECORDED_AT)

        val duplicateError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(
                    PurchaseLineDraft(active.id, 1_000L, 100L),
                    PurchaseLineDraft(active.id, 2_000L, 200L)
                )
            )
        }.exceptionOrNull()
        assertNotNull(duplicateError)

        val foreignError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(PurchaseLineDraft(foreign.id, 1_000L, 100L))
            )
        }.exceptionOrNull()
        assertNotNull(foreignError)

        val archivedError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(PurchaseLineDraft(archived.id, 1_000L, 100L))
            )
        }.exceptionOrNull()
        assertNotNull(archivedError)

        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ?", bind = { it.bindText(1, WORKSPACE_ID) }))
        assertEquals(null, database.productDao().getProduct(WORKSPACE_ID, active.id)?.latestPurchasePriceMinor)
    }

    @Test
    fun overflowInPurchaseTotalRollsBackAllWrites() = runBlocking {
        seedWorkspace()
        val product = seedProduct("overflow-product", "Produit overflow")

        val error = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(
                    PurchaseLineDraft(product.id, Long.MAX_VALUE, Long.MAX_VALUE)
                )
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
    }

    @Test
    fun purchaseHistoryAndTotalsRemainWorkspaceScoped() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val product = seedProduct("local-product", "Produit local")
        val foreign = seedProduct("foreign-product", "Produit autre", "other-workspace")

        repository.recordPurchase(WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)))
        repository.recordPurchase("other-workspace", listOf(PurchaseLineDraft(foreign.id, 1_000L, 9_000L)))

        val localPurchases = repository.observeOperations(WORKSPACE_ID).first()
        assertEquals(1, localPurchases.size)
        assertEquals(1_000L, localPurchases.single().amountMinor)
        assertEquals(
            1_000L,
            repository.observeTotal(
                WORKSPACE_ID,
                OperationType.PURCHASE,
                FIXED_RECORDED_AT - 1_000L,
                FIXED_RECORDED_AT + 1_000L
            ).first()
        )
    }


    @Test
    fun concurrentIdenticalPurchaseRequestsCreateOnlyOnePurchaseAndStockReceipt() = runBlocking {
        seedWorkspace()
        val product = seedProduct("concurrent-purchase-product", "Concurrent purchase")
        val secondRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao()
        ) { FIXED_RECORDED_AT }
        val lines = listOf(PurchaseLineDraft(product.id, 2_500L, 1_200L))
        val requestId = "concurrent-purchase-shared-request"
        val start = CompletableDeferred<Unit>()

        val first = async(Dispatchers.Default) {
            start.await()
            repository.recordPurchase(
                WORKSPACE_ID, lines, PURCHASE_DATE, "Invoice concurrent", "Supplier",
                requestId
            )
        }
        val second = async(Dispatchers.Default) {
            start.await()
            secondRepository.recordPurchase(
                WORKSPACE_ID, lines, PURCHASE_DATE, "Invoice concurrent", "Supplier",
                requestId
            )
        }
        start.complete(Unit)

        val firstPurchase = first.await()
        val secondPurchase = second.await()

        assertEquals(firstPurchase.id, secondPurchase.id)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM purchase_requests WHERE workspaceId = ? AND requestId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, requestId) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
        ))
        assertEquals(2_500L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE purchaseOperationId = ?",
            bind = { it.bindText(1, firstPurchase.id) }
        ))
    }

    @Test
    fun replayingSamePurchaseRequestReturnsOriginalOperationAndPostsStockOnlyOnce() = runBlocking {
        seedWorkspace()
        val product = seedProduct("idempotent-product", "Produit idempotent")
        val requestId = "purchase-request-replay-1"
        val lines = listOf(PurchaseLineDraft(product.id, 2_500L, 1_200L))
        val first = repository.recordPurchase(
            workspaceId = WORKSPACE_ID, lines = lines, occurredAt = PURCHASE_DATE,
            note = "Invoice 42", supplierName = "Supplier", requestId = requestId
        )
        val replay = repository.recordPurchase(
            workspaceId = WORKSPACE_ID, lines = lines, occurredAt = PURCHASE_DATE,
            note = "Invoice 42", supplierName = "Supplier", requestId = requestId
        )
        assertEquals(first.id, replay.id)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'", bind = { it.bindText(1, WORKSPACE_ID) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM purchase_lines WHERE operationId = ?", bind = { it.bindText(1, first.id) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ?", bind = { it.bindText(1, first.id) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM price_history WHERE purchaseOperationId = ?", bind = { it.bindText(1, first.id) }))
        assertEquals(2_500L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
    }

    @Test
    fun reusingPurchaseRequestIdWithDifferentPayloadIsRejectedWithoutAdditionalWrites() = runBlocking {
        seedWorkspace()
        val product = seedProduct("idempotent-mismatch-product", "Produit mismatch")
        val requestId = "purchase-request-mismatch"
        val first = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 1_000L, 500L)), requestId = requestId
        )
        val error = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 2_000L, 500L)), requestId = requestId
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("different purchase data"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PURCHASE'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ?", bind = { it.bindText(1, first.id) }))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
    }

    @Test
    fun samePurchaseRequestIdIsIsolatedBetweenWorkspaces() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val local = seedProduct("same-request-local", "Local")
        val foreign = seedProduct("same-request-foreign", "Foreign", "other-workspace")
        val requestId = "workspace-scoped-request"
        val first = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(local.id, 1_000L, 100L)), requestId = requestId
        )
        val second = repository.recordPurchase(
            "other-workspace", listOf(PurchaseLineDraft(foreign.id, 3_000L, 200L)), requestId = requestId
        )
        assertTrue(first.id != second.id)
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, local.id))
        assertEquals(3_000L, database.stockMovementDao().getBalance("other-workspace", foreign.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM purchase_requests WHERE requestId = ?", bind = { it.bindText(1, requestId) }))
    }

    @Test
    fun replayingCancelledPurchaseRequestCannotRecreateStockOrReactivatePurchase() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancelled-request-replay", "Cancelled request replay")
        val requestId = "cancelled-purchase-request-replay"
        val draft = listOf(PurchaseLineDraft(product.id, 2_500L, 175L))
        val original = repository.recordPurchase(
            WORKSPACE_ID,
            draft,
            occurredAt = PURCHASE_DATE,
            requestId = requestId
        )

        repository.voidPurchase(WORKSPACE_ID, original.id)

        val replayError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                draft,
                occurredAt = PURCHASE_DATE,
                requestId = requestId
            )
        }.exceptionOrNull()

        assertNotNull(replayError)
        assertTrue(replayError!!.message.orEmpty().contains("already cancelled"))
        assertEquals(true, database.operationDao().getById(WORKSPACE_ID, original.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND purchaseOperationId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, original.id) }
        ))
    }

    @Test
    fun concurrentCancellationRequestsFromSeparateRepositoriesCreateSingleReversal() = runBlocking {
        seedWorkspace()
        val product = seedProduct("concurrent-cancel-product", "Concurrent cancellation")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 4_200L, 325L)),
            occurredAt = PURCHASE_DATE,
            requestId = "concurrent-cancel-request"
        )
        // Separate gates ensure this race is serialized by Room's writer transaction,
        // not accidentally by one repository instance's in-process operation gate.
        val secondRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(2L)
        ) { FIXED_RECORDED_AT }
        val start = CompletableDeferred<Unit>()

        val firstAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { repository.voidPurchase(WORKSPACE_ID, purchase.id) }
        }
        val secondAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { secondRepository.voidPurchase(WORKSPACE_ID, purchase.id) }
        }
        start.complete(Unit)

        val firstResult = firstAttempt.await()
        val secondResult = secondAttempt.await()

        assertTrue(
            "Exactly one concurrent cancellation may commit.",
            firstResult.isSuccess.xor(secondResult.isSuccess)
        )
        val rejectedAttempt = if (firstResult.isFailure) firstResult else secondResult
        assertTrue(
            "The losing request must observe the already-cancelled purchase.",
            rejectedAttempt.exceptionOrNull()?.message.orEmpty().contains("Only an active purchase")
        )
        assertEquals(true, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND id = ? AND operationType = 'PURCHASE' AND isVoided = 1",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND purchaseOperationId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
    }

    @Test
    fun repeatingPurchaseCancellationCannotCreateDuplicateReversalsOrChangeAuditState() = runBlocking {
        seedWorkspace()
        val product = seedProduct("repeat-cancel-product", "Repeat cancellation")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 3_500L, 275L)),
            occurredAt = PURCHASE_DATE,
            requestId = "repeat-cancel-request"
        )

        val firstCancellation = repository.voidPurchase(WORKSPACE_ID, purchase.id)
        assertTrue(firstCancellation.isVoided)

        val repeatedCancellationError = runCatching {
            repository.voidPurchase(WORKSPACE_ID, purchase.id)
        }.exceptionOrNull()

        assertNotNull(repeatedCancellationError)
        assertTrue(repeatedCancellationError!!.message.orEmpty().contains("Only an active purchase"))
        assertEquals(true, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(null, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchasePriceMinor)
        assertEquals(null, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchaseAt)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND id = ? AND operationType = 'PURCHASE' AND isVoided = 1",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND purchaseOperationId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, purchase.id) }
        ))
    }

    @Test
    fun purchaseCancellationPostsExactStockReversalAndKeepsAuditRows() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancel-purchase-product", "Cancel product")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 2_500L, 400L)),
            occurredAt = PURCHASE_DATE, requestId = "cancel-purchase-request"
        )

        val cancelled = repository.voidPurchase(WORKSPACE_ID, purchase.id)

        assertTrue(cancelled.isVoided)
        assertEquals(true, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE id = ? AND isVoided = 1",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(0L, repository.observeTotal(
            WORKSPACE_ID, OperationType.PURCHASE, 0L, Long.MAX_VALUE
        ).first())
        assertNotNull(runCatching { repository.voidPurchase(WORKSPACE_ID, purchase.id) }.exceptionOrNull())
        val replayError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 2_500L, 400L)),
                occurredAt = PURCHASE_DATE, requestId = "cancel-purchase-request"
            )
        }.exceptionOrNull()
        assertNotNull(replayError)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
    }

    @Test
    fun cancellingMultiLinePurchaseRestoresEveryProductBalanceAndAuditsExactReversals() = runBlocking {
        seedWorkspace()
        val firstProduct = seedProduct("multi-line-success-first", "First product")
        val secondProduct = seedProduct("multi-line-success-second", "Second product")
        repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(firstProduct.id, 5_000L, 100L)),
            occurredAt = PURCHASE_DATE - 2L, requestId = "multi-line-success-baseline-first"
        )
        repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(secondProduct.id, 7_000L, 200L)),
            occurredAt = PURCHASE_DATE - 1L, requestId = "multi-line-success-baseline-second"
        )
        val purchase = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(
                PurchaseLineDraft(firstProduct.id, 1_000L, 150L),
                PurchaseLineDraft(secondProduct.id, 2_000L, 250L)
            ),
            occurredAt = PURCHASE_DATE,
            requestId = "multi-line-success-target"
        )
        val purchaseLines = database.operationDao().getPurchaseLines(WORKSPACE_ID, purchase.id)
        val receipts = database.stockMovementDao().getBySourceOperation(WORKSPACE_ID, purchase.id)
        assertEquals(2, purchaseLines.size)
        assertEquals(2, receipts.size)
        assertEquals(6_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, firstProduct.id))
        assertEquals(9_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, secondProduct.id))

        repository.voidPurchase(WORKSPACE_ID, purchase.id)

        assertEquals(5_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, firstProduct.id))
        assertEquals(7_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, secondProduct.id))
        val reversals = database.stockMovementDao().getBySourceOperation(WORKSPACE_ID, purchase.id)
            .filter { it.movementType == "PURCHASE_REVERSAL" }
        assertEquals(2, reversals.size)
        purchaseLines.forEach { line ->
            val receipt = receipts.single { it.sourceLineId == line.id }
            val reversal = reversals.single { it.reversalOfMovementId == receipt.id }
            assertEquals(line.id, reversal.sourceLineId)
            assertEquals(line.productId, reversal.productId)
            assertEquals(-line.quantityMilli, reversal.quantityDeltaMilli)
            assertEquals(receipt.quantityAfterMilli, reversal.quantityBeforeMilli)
            assertEquals(receipt.quantityBeforeMilli, reversal.quantityAfterMilli)
        }
        assertEquals(100L, database.productDao().getProduct(WORKSPACE_ID, firstProduct.id)?.latestPurchasePriceMinor)
        assertEquals(200L, database.productDao().getProduct(WORKSPACE_ID, secondProduct.id)?.latestPurchasePriceMinor)
        assertEquals(true, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
    }

    @Test
    fun cancellingPurchaseRefreshesLatestPriceFromRemainingActivePurchases() = runBlocking {
        seedWorkspace()
        val product = seedProduct("purchase-price-rollback", "Purchase price rollback")
        val earlier = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 1_000L, 100L)),
            occurredAt = PURCHASE_DATE,
            requestId = "price-earlier-purchase"
        )
        val later = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 2_000L, 250L)),
            occurredAt = PURCHASE_DATE + 1_000L,
            requestId = "price-later-purchase"
        )

        val latestBeforeCancellation = database.productDao().getProduct(WORKSPACE_ID, product.id)
        assertEquals(250L, latestBeforeCancellation?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE + 1_000L, latestBeforeCancellation?.latestPurchaseAt)

        repository.voidPurchase(WORKSPACE_ID, later.id)

        val latestAfterCancellingNewest = database.productDao().getProduct(WORKSPACE_ID, product.id)
        assertEquals(100L, latestAfterCancellingNewest?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE, latestAfterCancellingNewest?.latestPurchaseAt)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND productId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
        ))

        repository.voidPurchase(WORKSPACE_ID, earlier.id)

        val latestAfterCancellingAll = database.productDao().getProduct(WORKSPACE_ID, product.id)
        assertEquals(null, latestAfterCancellingAll?.latestPurchasePriceMinor)
        assertEquals(null, latestAfterCancellingAll?.latestPurchaseAt)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
    }

    @Test
    fun concurrentPurchaseCancellationAndManualRemovalCannotConsumeTheSameStockTwice() = runBlocking {
        seedWorkspace()
        val product = seedProduct("purchase-cancel-adjust-race", "Purchase cancel race")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 5_000L, 100L)),
            requestId = "purchase-cancel-adjust-race-request"
        )
        val inventoryRepository = InventoryRepository(
            database = database,
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao()
        )
        val start = CompletableDeferred<Unit>()

        val cancellation = async(Dispatchers.Default) {
            start.await()
            runCatching { repository.voidPurchase(WORKSPACE_ID, purchase.id) }
        }
        val manualRemoval = async(Dispatchers.Default) {
            start.await()
            runCatching {
                inventoryRepository.adjustStock(
                    WORKSPACE_ID,
                    product.id,
                    -5_000L,
                    "Concurrent physical stock removal",
                    "purchase-cancel-adjust-race-adjustment"
                )
            }
        }
        start.complete(Unit)

        val cancellationResult = cancellation.await()
        val adjustmentResult = manualRemoval.await()

        assertTrue(
            "Exactly one competing stock-consuming operation must succeed.",
            cancellationResult.isSuccess.xor(adjustmentResult.isSuccess)
        )
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(
            cancellationResult.isSuccess,
            database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided
        )
        assertEquals(
            if (cancellationResult.isSuccess) 1 else 0,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ? AND movementType = 'PURCHASE_REVERSAL'",
                bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
            )
        )
        assertEquals(
            if (adjustmentResult.isSuccess) 1 else 0,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ? AND movementType = 'ADJUSTMENT_OUT'",
                bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
            )
        )
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, purchase.id) }
        ))
    }

    @Test
    fun purchaseCancellationIsBlockedWhenActivePaymentExists() = runBlocking {
        seedWorkspace()
        val product = seedProduct("paid-cancel-product", "Paid product")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 2_000L, 500L))
        )
        val payment = repository.recordPayment(WORKSPACE_ID, purchase.id, 500L)

        val error = runCatching { repository.voidPurchase(WORKSPACE_ID, purchase.id) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, payment.id)?.isVoided)
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, purchase.id) }
        ))
    }

    @Test
    fun purchaseCancellationIsBlockedAcrossMultipleActivePartialPaymentsWithoutMutation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("multi-payment-cancel-product", "Multi payment cancel")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 2_000L, 500L))
        )
        val firstPayment = repository.recordPayment(WORKSPACE_ID, purchase.id, 200L)
        val secondPayment = repository.recordPayment(WORKSPACE_ID, purchase.id, 300L)

        val error = runCatching {
            repository.voidPurchase(WORKSPACE_ID, purchase.id)
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, firstPayment.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, secondPayment.id)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE purchaseOperationId = ?",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(500L, database.readLong(
            "SELECT COALESCE(SUM(amountMinor), 0) FROM payment_allocations WHERE purchaseOperationId = ?",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, purchase.id) }
        ))
    }

    @Test
    fun purchaseCancellationIsBlockedByZeroValueActivePaymentAllocation() = runBlocking {
        seedWorkspace()
        val product = seedProduct("zero-allocation-product", "Zero allocation")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 1_000L, 500L))
        )
        val payment = OperationEntity(
            id = "zero-allocation-payment", workspaceId = WORKSPACE_ID,
            operationType = OperationType.PAYMENT.name, amountMinor = 500L,
            occurredAt = PURCHASE_DATE + 1, createdAt = FIXED_RECORDED_AT, note = null
        )
        database.operationDao().insert(payment)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(
                id = "zero-allocation-link", workspaceId = WORKSPACE_ID,
                paymentOperationId = payment.id, purchaseOperationId = purchase.id,
                amountMinor = 0L
            )
        )

        val error = runCatching {
            repository.voidPurchase(WORKSPACE_ID, purchase.id)
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, payment.id)?.isVoided)
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, purchase.id) }
        ))
    }

    @Test
    fun purchaseCancellationRollsBackWhenStockHasAlreadyBeenConsumed() = runBlocking {
        seedWorkspace()
        val product = seedProduct("consumed-cancel-product", "Consumed product")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 2_000L, 300L))
        )
        database.stockMovementDao().insertAll(listOf(
            StockMovementEntity(
                id = "consumed-before-cancel", workspaceId = WORKSPACE_ID, productId = product.id,
                quantityDeltaMilli = -1_500L, quantityBeforeMilli = 2_000L, quantityAfterMilli = 500L,
                movementType = "SALE", sourceOperationId = null, sourceLineId = null,
                reversalOfMovementId = null, idempotencyKey = "consumed-before-cancel",
                occurredAt = PURCHASE_DATE + 1, createdAt = FIXED_RECORDED_AT, note = "Previously consumed"
            )
        ))

        val error = runCatching { repository.voidPurchase(WORKSPACE_ID, purchase.id) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(500L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, purchase.id) }
        ))
    }

    @Test
    fun cancellingOlderPurchaseKeepsNewestActivePriceAndCorrectStockBalance() = runBlocking {
        seedWorkspace()
        val product = seedProduct("purchase-cancel-older", "Cancel older purchase")
        val older = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 1_000L, 120L)),
            occurredAt = PURCHASE_DATE,
            requestId = "cancel-older-purchase"
        )
        val newer = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 3_000L, 340L)),
            occurredAt = PURCHASE_DATE + 2_000L,
            requestId = "keep-newer-purchase"
        )

        repository.voidPurchase(WORKSPACE_ID, older.id)

        val cached = database.productDao().getProduct(WORKSPACE_ID, product.id)
        assertEquals(340L, cached?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE + 2_000L, cached?.latestPurchaseAt)
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND productId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, older.id) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, newer.id) }
        ))
        assertTrue(!database.operationDao().getById(WORKSPACE_ID, newer.id)!!.isVoided)
        assertTrue(database.operationDao().getById(WORKSPACE_ID, older.id)!!.isVoided)
    }

    @Test
    fun cancellingMiddleAndNewestOfMultiplePurchasesKeepsStockAndPriceHistoryConsistent() = runBlocking {
        seedWorkspace()
        val product = seedProduct("multi-purchase-consistency", "Multi purchase consistency")
        val first = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 1_000L, 100L)),
            occurredAt = PURCHASE_DATE,
            requestId = "multi-purchase-first"
        )
        val middle = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 2_000L, 200L)),
            occurredAt = PURCHASE_DATE + 1_000L,
            requestId = "multi-purchase-middle"
        )
        val newest = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(PurchaseLineDraft(product.id, 3_000L, 300L)),
            occurredAt = PURCHASE_DATE + 2_000L,
            requestId = "multi-purchase-newest"
        )

        assertEquals(6_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(300L, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchasePriceMinor)
        assertEquals(3, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND productId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
        ))

        repository.voidPurchase(WORKSPACE_ID, middle.id)

        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(300L, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE + 2_000L, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchaseAt)
        assertTrue(database.operationDao().getById(WORKSPACE_ID, middle.id)!!.isVoided)
        assertTrue(!database.operationDao().getById(WORKSPACE_ID, first.id)!!.isVoided)
        assertTrue(!database.operationDao().getById(WORKSPACE_ID, newest.id)!!.isVoided)

        repository.voidPurchase(WORKSPACE_ID, newest.id)

        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(100L, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchaseAt)
        assertTrue(database.operationDao().getById(WORKSPACE_ID, newest.id)!!.isVoided)

        repository.voidPurchase(WORKSPACE_ID, first.id)

        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
        assertEquals(null, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchasePriceMinor)
        assertEquals(null, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchaseAt)
        assertEquals(3, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND productId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
        ))
        assertEquals(3, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
        ))
        assertEquals(3, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE' AND isVoided = 1",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
    }

    @Test
    fun cancellingMultiLinePurchaseRollsBackEveryReversalWhenOneProductStockWasConsumed() = runBlocking {
        seedWorkspace()
        val firstProduct = seedProduct("multi-line-cancel-first", "First product")
        val secondProduct = seedProduct("multi-line-cancel-second", "Second product")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID,
            listOf(
                PurchaseLineDraft(firstProduct.id, 1_000L, 125L),
                PurchaseLineDraft(secondProduct.id, 2_000L, 250L)
            ),
            occurredAt = PURCHASE_DATE,
            requestId = "multi-line-cancel-atomicity"
        )
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = "consume-second-product-before-cancel",
                    workspaceId = WORKSPACE_ID,
                    productId = secondProduct.id,
                    quantityDeltaMilli = -1_500L,
                    quantityBeforeMilli = 2_000L,
                    quantityAfterMilli = 500L,
                    movementType = "SALE",
                    sourceOperationId = null,
                    sourceLineId = null,
                    reversalOfMovementId = null,
                    idempotencyKey = "consume-second-product-before-cancel",
                    occurredAt = PURCHASE_DATE + 1L,
                    createdAt = FIXED_RECORDED_AT,
                    note = "Previously consumed stock"
                )
            )
        )

        val error = runCatching {
            repository.voidPurchase(WORKSPACE_ID, purchase.id)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("Insufficient current stock"))
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, firstProduct.id))
        assertEquals(500L, database.stockMovementDao().getBalance(WORKSPACE_ID, secondProduct.id))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE purchaseOperationId = ?",
            bind = { it.bindText(1, purchase.id) }
        ))
        assertEquals(125L, database.productDao().getProduct(WORKSPACE_ID, firstProduct.id)?.latestPurchasePriceMinor)
        assertEquals(250L, database.productDao().getProduct(WORKSPACE_ID, secondProduct.id)?.latestPurchasePriceMinor)
    }


    @Test
    fun archivedWorkspaceRejectsPurchaseAndFinancialCorrectionsWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        val product = seedProduct("archived-financial-product", "Archived financial product")
        val purchase = repository.recordPurchase(
            WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)),
            requestId = "archived-financial-purchase"
        )
        val payment = repository.recordPayment(WORKSPACE_ID, purchase.id, 500L, note = "Partial payment")
        val expense = repository.recordExpense(WORKSPACE_ID, 300L, note = "Expense")
        val income = repository.recordIncome(WORKSPACE_ID, 400L, note = "Income")
        database.workspaceDao().archive(WORKSPACE_ID, FIXED_RECORDED_AT)

        val cancelPurchase = runCatching { repository.voidPurchase(WORKSPACE_ID, purchase.id) }.exceptionOrNull()
        val correctPayment = runCatching {
            repository.updatePayment(WORKSPACE_ID, payment.id, 600L, PURCHASE_DATE, "Corrected")
        }.exceptionOrNull()
        val correctExpense = runCatching {
            repository.updateSimpleOperation(WORKSPACE_ID, expense.id, 350L, PURCHASE_DATE, "Corrected")
        }.exceptionOrNull()
        val cancelIncome = runCatching { repository.voidSimpleOperation(WORKSPACE_ID, income.id) }.exceptionOrNull()
        val cancelPayment = runCatching { repository.voidLinkedOperation(WORKSPACE_ID, payment.id) }.exceptionOrNull()

        assertNotNull(cancelPurchase)
        assertNotNull(correctPayment)
        assertNotNull(correctExpense)
        assertNotNull(cancelIncome)
        assertNotNull(cancelPayment)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, purchase.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, payment.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, expense.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, income.id)?.isVoided)
        assertEquals(4, database.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId = ?", bind = { it.bindText(1, WORKSPACE_ID) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?", bind = { it.bindText(1, payment.id) }))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, product.id))
    }

    @Test
    fun transferCancellationRejectsWhenEitherLinkedWorkspaceIsArchived() = runBlocking {
        seedWorkspace()
        seedWorkspace("archived-transfer-source")
        val transfer = repository.recordTransfer(
            sourceWorkspaceId = "archived-transfer-source",
            destinationWorkspaceId = WORKSPACE_ID,
            amountMinor = 700L,
            occurredAt = PURCHASE_DATE,
            note = "Cross-workspace transfer"
        )
        database.workspaceDao().archive(WORKSPACE_ID, FIXED_RECORDED_AT)

        val error = runCatching {
            repository.voidLinkedOperation("archived-transfer-source", transfer.sourceOperationId)
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById("archived-transfer-source", transfer.sourceOperationId)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE_ID, transfer.destinationOperationId)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id = ?", bind = { it.bindText(1, transfer.id) }))
    }

    private suspend fun seedWorkspace(id: String = WORKSPACE_ID) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = "Workspace $id",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = FIXED_RECORDED_AT,
                updatedAt = FIXED_RECORDED_AT
            )
        )
    }

    private suspend fun seedProduct(
        id: String,
        name: String,
        workspaceId: String = WORKSPACE_ID
    ): ProductEntity = ProductEntity(
        id = id,
        workspaceId = workspaceId,
        name = name,
        internalCode = null,
        unit = "unité",
        latestPurchasePriceMinor = null,
        latestPurchaseAt = null,
        createdAt = FIXED_RECORDED_AT,
        updatedAt = FIXED_RECORDED_AT
    ).also { database.productDao().insertProduct(it) }

    private companion object {
        const val WORKSPACE_ID = "purchase-workspace"
        const val PURCHASE_DATE = 1_799_000_000_000L
        const val FIXED_RECORDED_AT = 1_800_000_000_000L
    }
}
