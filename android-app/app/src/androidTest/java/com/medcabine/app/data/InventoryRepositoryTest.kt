package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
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
class InventoryRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = InventoryRepository(
        database = database,
        productDao = database.productDao(),
        stockMovementDao = database.stockMovementDao()
    ) { FIXED_TIME }

    private val purchases = OperationRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao()
    ) { FIXED_TIME }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun balanceProjectionIncludesZeroStockAndIsWorkspaceScoped() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val inStock = seedProduct("in-stock", "Produit A", WORKSPACE)
        val zeroStock = seedProduct("zero-stock", "Produit B", WORKSPACE)
        val foreign = seedProduct("foreign", "Produit étranger", OTHER_WORKSPACE)
        purchases.recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(inStock.id, 1_250L, 100L)))
        purchases.recordPurchase(OTHER_WORKSPACE, listOf(PurchaseLineDraft(foreign.id, 9_000L, 100L)))

        val rows = repository.observeBalances(WORKSPACE).first()
        assertEquals(2, rows.size)
        assertEquals(1_250L, rows.single { it.productId == inStock.id }.quantityMilli)
        assertEquals(0L, rows.single { it.productId == zeroStock.id }.quantityMilli)
        assertTrue(rows.none { it.productId == foreign.id })
    }

    @Test
    fun adjustmentAddsAndRemovesStockWithBeforeAfterAuditAndIdempotentReplay() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("adjust-product", "Produit réglage", WORKSPACE)
        purchases.recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(product.id, 2_500L, 100L)))

        val addition = repository.adjustStock(
            WORKSPACE, product.id, 500L, "Stock initial oublié", requestId = "adjust-add-1"
        )
        assertEquals("ADJUSTMENT_IN", addition.movementType)
        assertEquals(2_500L, addition.quantityBeforeMilli)
        assertEquals(3_000L, addition.quantityAfterMilli)
        assertEquals("Stock initial oublié", addition.note)

        val replay = repository.adjustStock(
            WORKSPACE, product.id, 500L, "Stock initial oublié", requestId = "adjust-add-1"
        )
        assertEquals(addition.id, replay.id)

        val removal = repository.adjustStock(
            WORKSPACE, product.id, -750L, "Casse constatée", requestId = "adjust-remove-1"
        )
        assertEquals("ADJUSTMENT_OUT", removal.movementType)
        assertEquals(3_000L, removal.quantityBeforeMilli)
        assertEquals(2_250L, removal.quantityAfterMilli)
        assertEquals(2_250L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(3, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
        ))
    }

    @Test
    fun concurrentIdenticalAdjustmentRequestsCreateOnlyOneAuditedMovement() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("adjust-idempotency-race", "Adjustment race", WORKSPACE)
        purchases.recordPurchase(
            WORKSPACE,
            listOf(PurchaseLineDraft(product.id, 1_000L, 0L))
        )
        val secondRepository = InventoryRepository(
            database = database,
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao()
        ) { FIXED_TIME }

        val start = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) {
            start.await()
            repository.adjustStock(
                WORKSPACE, product.id, -250L, "Count correction", "shared-adjustment-request"
            )
        }
        val second = async(Dispatchers.Default) {
            start.await()
            secondRepository.adjustStock(
                WORKSPACE, product.id, -250L, "Count correction", "shared-adjustment-request"
            )
        }
        start.complete(Unit)

        val firstMovement = first.await()
        val secondMovement = second.await()

        assertEquals(firstMovement.id, secondMovement.id)
        assertEquals(750L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(
            1,
            database.readInt(
                """
                SELECT COUNT(*) FROM stock_movements
                WHERE workspaceId = ? AND productId = ?
                  AND idempotencyKey = 'stock-adjustment:shared-adjustment-request'
                """.trimIndent(),
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
    }


    @Test
    fun archivedWorkspaceRejectsManualStockAdjustmentWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("archived-adjustment", "Archived adjustment", WORKSPACE)
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME)

        val error = runCatching {
            repository.adjustStock(
                WORKSPACE, product.id, 500L,
                "Attempted archived adjustment", "archived-adjustment-request"
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(
            0,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun negativeBalanceOverflowForeignWorkspaceAndChangedReplayAreRejectedWithoutWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val local = seedProduct("guard-local", "Local", WORKSPACE)
        val foreign = seedProduct("guard-foreign", "Foreign", OTHER_WORKSPACE)

        val negative = runCatching {
            repository.adjustStock(WORKSPACE, local.id, -1L, "Correction", "negative-request")
        }.exceptionOrNull()
        assertNotNull(negative)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))

        purchases.recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(local.id, 1_000L, 0L)))
        repository.adjustStock(WORKSPACE, local.id, 100L, "Reason", "same-request")
        val changedReplay = runCatching {
            repository.adjustStock(WORKSPACE, local.id, 200L, "Reason", "same-request")
        }.exceptionOrNull()
        assertNotNull(changedReplay)

        val foreignError = runCatching {
            repository.adjustStock(WORKSPACE, foreign.id, 100L, "Wrong workspace", "foreign-request")
        }.exceptionOrNull()
        assertNotNull(foreignError)

        val overflowProduct = seedProduct("overflow-adjust", "Overflow", WORKSPACE)
        purchases.recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(overflowProduct.id, Long.MAX_VALUE, 0L)))
        val beforeCount = database.readInt("SELECT COUNT(*) FROM stock_movements")
        val overflow = runCatching {
            repository.adjustStock(WORKSPACE, overflowProduct.id, 1L, "Overflow test", "overflow-request")
        }.exceptionOrNull()
        assertNotNull(overflow)
        assertEquals(beforeCount, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(Long.MAX_VALUE, database.stockMovementDao().getBalance(WORKSPACE, overflowProduct.id))
    }

    @Test
    fun concurrentSaleAndManualStockRemovalCannotConsumeTheSameUnitsTwice() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("sale-adjust-race", "Shared stock", WORKSPACE)
        purchases.recordPurchase(
            WORKSPACE,
            listOf(PurchaseLineDraft(product.id, 5_000L, 0L))
        )
        val sales = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao()
        )

        val start = CompletableDeferred<Unit>()
        val saleAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                sales.recordSale(
                    workspaceId = WORKSPACE,
                    lines = listOf(SaleLineDraft(product.id, 3_000L, 100L)),
                    requestId = "sale-adjust-race-request"
                )
            }
        }
        val adjustmentAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                repository.adjustStock(
                    workspaceId = WORKSPACE,
                    productId = product.id,
                    quantityDeltaMilli = -3_000L,
                    reason = "Concurrent stock removal",
                    requestId = "sale-adjust-race-adjustment"
                )
            }
        }
        start.complete(Unit)

        val saleResult = saleAttempt.await()
        val adjustmentResult = adjustmentAttempt.await()

        assertTrue(
            "Exactly one competing stock-consuming operation must succeed.",
            saleResult.isSuccess != adjustmentResult.isSuccess
        )
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(
            1,
            database.readInt(
                """
                SELECT COUNT(*) FROM stock_movements
                WHERE workspaceId = ? AND productId = ?
                  AND movementType IN ('SALE', 'ADJUSTMENT_OUT')
                """.trimIndent(),
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }
            )
        )
        assertEquals(
            if (saleResult.isSuccess) 1 else 0,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(
            if (adjustmentResult.isSuccess) 1 else 0,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND movementType = 'ADJUSTMENT_OUT'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
    }


    @Test
    fun balanceObservationRejectsBlankWorkspace() {
        assertTrue(runCatching { repository.observeBalances(" ") }.isFailure)
    }

    @Test
    fun balanceObservationRejectsQueryLongerThanPolicyLimit() {
        assertTrue(runCatching { repository.observeBalances(WORKSPACE, "x".repeat(101)) }.isFailure)
    }

    @Test
    fun movementHistoryRejectsBlankWorkspace() {
        assertTrue(runCatching { repository.observeMovements(" ", "product") }.isFailure)
    }

    @Test
    fun movementHistoryRejectsBlankProduct() {
        assertTrue(runCatching { repository.observeMovements(WORKSPACE, " ") }.isFailure)
    }

    @Test
    fun movementHistoryRejectsZeroLimit() {
        assertTrue(runCatching { repository.observeMovements(WORKSPACE, "product", 0) }.isFailure)
    }

    @Test
    fun movementHistoryRejectsLimitAboveOneHundred() {
        assertTrue(runCatching { repository.observeMovements(WORKSPACE, "product", 101) }.isFailure)
    }

    @Test
    fun archivedProductsAreExcludedFromStockBalances() = runBlocking {
        seedWorkspace(WORKSPACE)
        val active = seedProduct("active-balance", "Active balance", WORKSPACE)
        val archived = seedProduct("archived-balance", "Archived balance", WORKSPACE)
        repository.adjustStock(WORKSPACE, active.id, 500L, "Initial count", "active-count")
        repository.adjustStock(WORKSPACE, archived.id, 700L, "Initial count", "archived-count")
        database.productDao().setArchived(WORKSPACE, archived.id, true, FIXED_TIME)

        val rows = repository.observeBalances(WORKSPACE).first()

        assertEquals(listOf(active.id), rows.map { it.productId })
        assertEquals(500L, rows.single().quantityMilli)
    }

    @Test
    fun balanceSearchMatchesProductNameWithoutCaseSensitivity() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("name-search", "Vaccin Respiratoire", WORKSPACE)

        val rows = repository.observeBalances(WORKSPACE, "RESPIRATOIRE").first()

        assertEquals(listOf(product.id), rows.map { it.productId })
    }

    @Test
    fun balanceSearchTrimsWhitespaceAroundQuery() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("trim-search", "Antibiotique", WORKSPACE)

        val rows = repository.observeBalances(WORKSPACE, "  bioti  ").first()

        assertEquals(listOf(product.id), rows.map { it.productId })
    }

    @Test
    fun movementHistoryHonorsRequestedLimit() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("history-limit", "History limit", WORKSPACE)
        insertMovement(product.id, "move-1", 100L, 0L, 100L, FIXED_TIME + 1)
        insertMovement(product.id, "move-2", 200L, 100L, 300L, FIXED_TIME + 2)
        insertMovement(product.id, "move-3", 300L, 300L, 600L, FIXED_TIME + 3)

        val rows = repository.observeMovements(WORKSPACE, product.id, limit = 2).first()

        assertEquals(2, rows.size)
        assertEquals(listOf("move-3", "move-2"), rows.map { it.id })
    }

    @Test
    fun movementHistoryOrdersNewestOccurrenceFirst() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("history-order", "History order", WORKSPACE)
        insertMovement(product.id, "older", 100L, 0L, 100L, FIXED_TIME + 1)
        insertMovement(product.id, "newer", 200L, 100L, 300L, FIXED_TIME + 2)

        val rows = repository.observeMovements(WORKSPACE, product.id).first()

        assertEquals(listOf("newer", "older"), rows.map { it.id })
    }

    @Test
    fun adjustmentRejectsBlankWorkspaceWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("blank-workspace", "Blank workspace", WORKSPACE)

        val result = runCatching {
            repository.adjustStock(" ", product.id, 100L, "Correction", "blank-workspace-request")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsBlankProductWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)

        val result = runCatching {
            repository.adjustStock(WORKSPACE, " ", 100L, "Correction", "blank-product-request")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsZeroQuantityWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("zero-adjustment", "Zero adjustment", WORKSPACE)

        val result = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 0L, "Correction", "zero-adjustment-request")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsBlankReasonWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("blank-reason", "Blank reason", WORKSPACE)

        val result = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "   ", "blank-reason-request")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsReasonBeyondTwoThousandCharacters() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("long-reason", "Long reason", WORKSPACE)

        val result = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "r".repeat(2_001), "long-reason-request")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsBlankRequestIdWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("blank-request", "Blank request", WORKSPACE)

        val result = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "Correction", " ")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsRequestIdBeyondOneHundredTwentyCharacters() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("long-request", "Long request", WORKSPACE)

        val result = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "Correction", "r".repeat(121))
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsUnknownWorkspaceWithoutLedgerWrites() = runBlocking {
        val result = runCatching {
            repository.adjustStock("missing-workspace", "missing-product", 100L, "Correction", "missing-workspace-request")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun adjustmentRejectsArchivedProductWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("archived-product-adjust", "Archived product", WORKSPACE)
        database.productDao().setArchived(WORKSPACE, product.id, true, FIXED_TIME)

        val result = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "Correction", "archived-product-request")
        }

        assertTrue(result.isFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    private suspend fun insertMovement(
        productId: String,
        id: String,
        delta: Long,
        before: Long,
        after: Long,
        occurredAt: Long
    ) {
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = id,
                    workspaceId = WORKSPACE,
                    productId = productId,
                    quantityDeltaMilli = delta,
                    quantityBeforeMilli = before,
                    quantityAfterMilli = after,
                    movementType = if (delta > 0L) "ADJUSTMENT_IN" else "ADJUSTMENT_OUT",
                    sourceOperationId = null,
                    sourceLineId = null,
                    reversalOfMovementId = null,
                    idempotencyKey = "test:$id",
                    occurredAt = occurredAt,
                    createdAt = occurredAt,
                    note = "Test movement"
                )
            )
        )
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = "Workspace $id",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
        )
    }

    private suspend fun seedProduct(id: String, name: String, workspaceId: String): ProductEntity =
        ProductEntity(
            id = id,
            workspaceId = workspaceId,
            name = name,
            internalCode = null,
            unit = "unité",
            latestPurchasePriceMinor = null,
            latestPurchaseAt = null,
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        ).also { database.productDao().insertProduct(it) }

    private companion object {
        const val WORKSPACE = "inventory-workspace"
        const val OTHER_WORKSPACE = "inventory-other-workspace"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
