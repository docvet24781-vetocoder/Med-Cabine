package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SaleRepositoryConcurrencyTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val firstRepository = SaleRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao(),
        stockMovementDao = database.stockMovementDao(),
        operationGate = DatabaseOperationGate(1L)
    ) { FIXED_TIME }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun concurrentSaleEditAndNewSaleCannotOversubscribeReplacementStock() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 10_000L)

        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            occurredAt = SALE_TIME,
            requestId = "edit-new-sale-original"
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
                firstRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = listOf(SaleLineDraft(product.id, 3_000L, 300L)),
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "Edited sale",
                    note = "Concurrent new sale",
                    requestId = "edit-new-sale-edit"
                )
            }
        }
        val newSaleAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.recordSale(
                    workspaceId = WORKSPACE,
                    lines = listOf(SaleLineDraft(product.id, 7_500L, 200L)),
                    occurredAt = SALE_TIME + 2_000L,
                    customerName = "Competing customer",
                    note = "Competing sale",
                    requestId = "edit-new-sale-competing"
                )
            }
        }
        start.complete(Unit)

        val editResult = editAttempt.await()
        val newSaleResult = newSaleAttempt.await()

        assertTrue(
            "Only one request can reserve the stock required by the replacement sale.",
            editResult.isSuccess != newSaleResult.isSuccess
        )

        if (editResult.isSuccess) {
            val replacement = editResult.getOrThrow()
            assertTrue(replacement.id != original.id)
            assertTrue("The competing sale must fail after the edit reserves stock.", newSaleResult.isFailure)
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
            assertTrue(
                newSaleResult.exceptionOrNull()?.message.orEmpty().contains("Insufficient stock")
            )
        } else {
            assertTrue(
                "The edit may fail only when the competing sale consumes stock first.",
                editResult.exceptionOrNull()?.message.orEmpty().contains("Insufficient stock")
            )
            val competingSale = newSaleResult.getOrThrow()
            assertNotNull(database.operationDao().getById(WORKSPACE, competingSale.id))
            assertEquals(500L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
            assertEquals(2, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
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
    fun concurrentIdenticalSaleEditRequestsFromSeparateRepositoriesCreateOnlyOneReplacement() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 10_000L)
        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            occurredAt = SALE_TIME,
            requestId = "duplicate-edit-original"
        )
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()
        val requestId = "duplicate-edit-request"
        val replacementLines = listOf(SaleLineDraft(product.id, 3_000L, 400L))

        val firstEdit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                firstRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = replacementLines,
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "Same customer",
                    note = "Same edit payload",
                    requestId = requestId
                )
            }
        }
        val secondEdit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = replacementLines,
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "Same customer",
                    note = "Same edit payload",
                    requestId = requestId
                )
            }
        }
        start.complete(Unit)

        val results = listOf(firstEdit.await(), secondEdit.await())
        assertEquals("Both callers should receive the idempotent successful result.", 2, results.count { it.isSuccess })
        val replacements = results.map { it.getOrThrow() }
        assertEquals(replacements.first().id, replacements.last().id)
        val replacementId = replacements.first().id
        assertTrue(replacementId != original.id)

        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, replacementId)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM sale_requests WHERE workspaceId = ? AND requestId = ? AND operationId = ?",
            bind = {
                it.bindText(1, WORKSPACE)
                it.bindText(2, requestId)
                it.bindText(3, replacementId)
            }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, replacementId) }
        ))
        assertEquals(7_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(4, database.readInt(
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
    fun concurrentSaleEditRequestsWithSameIdAndDifferentPayloadAcceptOnlyOnePayload() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 10_000L)
        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            occurredAt = SALE_TIME,
            requestId = "conflicting-edit-original"
        )
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()
        val requestId = "conflicting-edit-request"
        val firstPayload = listOf(SaleLineDraft(product.id, 3_000L, 300L))
        val secondPayload = listOf(SaleLineDraft(product.id, 4_000L, 400L))

        val firstEdit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                firstRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = firstPayload,
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "First payload",
                    note = "Conflicting concurrent edit",
                    requestId = requestId
                )
            }
        }
        val secondEdit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = secondPayload,
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "Second payload",
                    note = "Conflicting concurrent edit",
                    requestId = requestId
                )
            }
        }
        start.complete(Unit)

        val results = listOf(firstEdit.await(), secondEdit.await())
        assertEquals("Exactly one payload may claim a shared edit request ID.", 1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.isFailure })
        assertTrue(
            results.single { it.isFailure }.exceptionOrNull()?.message.orEmpty()
                .contains("already used with different sale data")
        )

        val winningOperation = results.single { it.isSuccess }.getOrThrow()
        val winningLines = database.operationDao().getSaleLines(WORKSPACE, winningOperation.id)
        assertEquals(1, winningLines.size)
        val winningQuantity = winningLines.single().quantityMilli
        assertTrue(winningQuantity == 3_000L || winningQuantity == 4_000L)
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, winningOperation.id)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM sale_requests WHERE workspaceId = ? AND requestId = ? AND operationId = ?",
            bind = {
                it.bindText(1, WORKSPACE)
                it.bindText(2, requestId)
                it.bindText(3, winningOperation.id)
            }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, winningOperation.id) }
        ))
        assertEquals(10_000L - winningQuantity, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(4, database.readInt(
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
    fun concurrentSaleEditRequestsWithDifferentIdsFromSeparateRepositoriesOnlyOneCanReplaceOriginal() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 10_000L)
        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            occurredAt = SALE_TIME,
            requestId = "different-edit-ids-original"
        )
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()

        val firstEdit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                firstRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = listOf(SaleLineDraft(product.id, 3_000L, 300L)),
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "First concurrent edit",
                    note = "Distinct request identifier",
                    requestId = "different-edit-request-one"
                )
            }
        }
        val secondEdit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = listOf(SaleLineDraft(product.id, 4_000L, 400L)),
                    occurredAt = SALE_TIME + 2_000L,
                    customerName = "Second concurrent edit",
                    note = "Distinct request identifier",
                    requestId = "different-edit-request-two"
                )
            }
        }
        start.complete(Unit)

        val results = listOf(firstEdit.await(), secondEdit.await())
        assertEquals("Only one edit may replace the same original sale.", 1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.isFailure })
        val winningOperation = results.single { it.isSuccess }.getOrThrow()
        val failureMessage = results.single { it.isFailure }.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "The losing edit must observe that the original sale is no longer active: $failureMessage",
            failureMessage.contains("Only an active sale can be edited.")
        )

        val winningLines = database.operationDao().getSaleLines(WORKSPACE, winningOperation.id)
        assertEquals(1, winningLines.size)
        val winningQuantity = winningLines.single().quantityMilli
        assertTrue(winningQuantity == 3_000L || winningQuantity == 4_000L)
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, winningOperation.id)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM sale_requests WHERE workspaceId = ? AND operationId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, winningOperation.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, winningOperation.id) }
        ))
        assertEquals(10_000L - winningQuantity, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(4, database.readInt(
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
    fun concurrentSaleCancellationAndEditNeverCreateDuplicateStockReversals() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 10_000L)
        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            occurredAt = SALE_TIME,
            requestId = "cancel-edit-race-original"
        )
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()

        val cancellation = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.cancelSale(WORKSPACE, original.id)
            }
        }
        val edit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                firstRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = listOf(SaleLineDraft(product.id, 3_000L, 350L)),
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "Concurrent edit",
                    note = "Racing with cancellation",
                    requestId = "cancel-edit-race-edit"
                )
            }
        }
        start.complete(Unit)

        val cancellationResult = cancellation.await()
        val editResult = edit.await()
        assertTrue(
            "Cancellation must complete or observe an already-voided original sale: " +
                cancellationResult.exceptionOrNull()?.message.orEmpty(),
            cancellationResult.isSuccess
        )
        assertTrue("The original sale must be voided after either serialized outcome.",
            database.operationDao().getById(WORKSPACE, original.id)?.isVoided == true)

        val originalReversals = database.readInt(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE sourceOperationId = ? AND movementType IN ('SALE_REVERSAL', 'SALE_EDIT_REVERSAL')
            """.trimIndent(),
            bind = { it.bindText(1, original.id) }
        )
        assertEquals("Exactly one transaction may reverse the original sale.", 1, originalReversals)

        if (editResult.isSuccess) {
            val replacement = editResult.getOrThrow()
            assertTrue(replacement.id != original.id)
            assertEquals(false, database.operationDao().getById(WORKSPACE, replacement.id)?.isVoided)
            assertEquals(7_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(2, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
                bind = { it.bindText(1, replacement.id) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
        } else {
            assertTrue(
                "The edit may fail only because cancellation voided the original first.",
                editResult.exceptionOrNull()?.message.orEmpty().contains("Only an active sale can be edited.")
            )
            assertEquals(10_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
                bind = { it.bindText(1, WORKSPACE) }
            ))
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
    }

    @Test
    fun concurrentCancellationRequestsFromSeparateRepositoriesCreateOnlyOneReversal() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 10_000L)
        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            occurredAt = SALE_TIME,
            requestId = "duplicate-cancel-original"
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
            firstRepository.cancelSale(WORKSPACE, original.id)
        }
        val secondCancellation = async(Dispatchers.Default) {
            start.await()
            secondRepository.cancelSale(WORKSPACE, original.id)
        }
        start.complete(Unit)

        val results = listOf(firstCancellation.await(), secondCancellation.await())
        assertTrue("Both cancellation callers should receive the voided sale.", results.all { it.isVoided })
        assertTrue(results.all { it.id == original.id })
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(10_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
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
    fun concurrentSaleCancellationAndEditCommitOnlyOneTerminalTransition() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 10_000L)
        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 2_000L, 250L)),
            occurredAt = SALE_TIME,
            requestId = "cancel-edit-race-original"
        )
        val secondRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME }
        val start = CompletableDeferred<Unit>()

        val cancellation = async(Dispatchers.Default) {
            start.await()
            firstRepository.cancelSale(WORKSPACE, original.id)
        }
        val edit = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.updateSale(
                    workspaceId = WORKSPACE,
                    operationId = original.id,
                    lines = listOf(SaleLineDraft(product.id, 3_000L, 300L)),
                    occurredAt = SALE_TIME + 1_000L,
                    customerName = "Racing edit",
                    note = "Cancellation race",
                    requestId = "cancel-edit-race-edit"
                )
            }
        }
        start.complete(Unit)

        val cancelledOriginal = cancellation.await()
        val editResult = edit.await()
        assertTrue("Cancellation always returns the terminal original sale.", cancelledOriginal.isVoided)
        assertEquals(original.id, cancelledOriginal.id)
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)

        if (editResult.isSuccess) {
            val replacement = editResult.getOrThrow()
            assertTrue(replacement.id != original.id)
            assertEquals(false, replacement.isVoided)
            assertEquals(7_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
                bind = { it.bindText(1, replacement.id) }
            ))
            assertEquals(4, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            ))
        } else {
            assertTrue(
                "An edit that loses to cancellation must observe the inactive sale.",
                editResult.exceptionOrNull()?.message.orEmpty().contains("Only an active sale can be edited.")
            )
            assertEquals(10_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_EDIT_REVERSAL'",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(0, database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            ))
            assertEquals(3, database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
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
    }

    @Test
    fun repeatedCancellationAfterRepositoryRecreationDoesNotPostAnotherReversal() = runBlocking {
        seedWorkspace()
        val product = seedProduct()
        seedStock(product.id, 8_000L)
        val original = firstRepository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(SaleLineDraft(product.id, 1_500L, 275L)),
            occurredAt = SALE_TIME,
            requestId = "restart-cancel-original"
        )

        val firstResult = firstRepository.cancelSale(WORKSPACE, original.id)
        assertTrue(firstResult.isVoided)
        assertEquals(8_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))

        val recreatedRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = DatabaseOperationGate(1L)
        ) { FIXED_TIME + 10_000L }

        val replayedResult = recreatedRepository.cancelSale(WORKSPACE, original.id)

        assertEquals(original.id, replayedResult.id)
        assertTrue(replayedResult.isVoided)
        assertEquals(firstResult, replayedResult)
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(8_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE_REVERSAL'",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'",
            bind = { it.bindText(1, original.id) }
        ))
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

    private suspend fun seedWorkspace() {
        database.workspaceDao().insert(
            WorkspaceEntity(WORKSPACE, "Concurrency workspace", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun seedProduct(): ProductEntity =
        ProductEntity(PRODUCT, WORKSPACE, "Concurrency product", null, "piece", null, null, FIXED_TIME, FIXED_TIME)
            .also { database.productDao().insertProduct(it) }

    private suspend fun seedStock(productId: String, quantity: Long) {
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = "opening-$productId",
                    workspaceId = WORKSPACE,
                    productId = productId,
                    quantityDeltaMilli = quantity,
                    quantityBeforeMilli = 0L,
                    quantityAfterMilli = quantity,
                    movementType = "ADJUSTMENT_IN",
                    sourceOperationId = null,
                    sourceLineId = null,
                    reversalOfMovementId = null,
                    idempotencyKey = "opening-$productId",
                    occurredAt = FIXED_TIME,
                    createdAt = FIXED_TIME,
                    note = "Opening stock"
                )
            )
        )
    }

    private companion object {
        const val WORKSPACE = "sale-concurrency-workspace"
        const val PRODUCT = "sale-concurrency-product"
        const val FIXED_TIME = 1_800_000_000_000L
        const val SALE_TIME = 1_799_000_000_000L
    }
}
