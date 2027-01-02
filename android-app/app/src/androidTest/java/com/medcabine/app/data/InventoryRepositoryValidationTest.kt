package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InventoryRepositoryValidationTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = InventoryRepository(
        database = database,
        productDao = database.productDao(),
        stockMovementDao = database.stockMovementDao()
    ) { FIXED_TIME }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun balanceObservationRejectsBlankWorkspaceId() = runBlocking {
        val error = runCatching { repository.observeBalances("  ") }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun balanceObservationRejectsSearchLongerThanOneHundredCharacters() = runBlocking {
        val error = runCatching { repository.observeBalances(WORKSPACE, "x".repeat(101)) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun balanceSearchTrimsQueryAndMatchesProductNameWithoutCaseSensitivity() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedProduct("name-hit", "Paracetamol 500", WORKSPACE)
        seedProduct("name-miss", "Vitamin C", WORKSPACE)

        val rows = repository.observeBalances(WORKSPACE, "  PARA  ").first()

        assertEquals(listOf("name-hit"), rows.map { it.productId })
    }

    @Test
    fun balanceSearchMatchesInternalProductCodeWithoutCaseSensitivity() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedProduct("code-hit", "Produit A", WORKSPACE, internalCode = "MED-AbC-42")
        seedProduct("code-miss", "Produit B", WORKSPACE, internalCode = "OTHER-9")

        val rows = repository.observeBalances(WORKSPACE, "abc-42").first()

        assertEquals(listOf("code-hit"), rows.map { it.productId })
    }

    @Test
    fun balanceProjectionExcludesArchivedProductsButKeepsActiveZeroStockProducts() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedProduct("active-zero", "Active", WORKSPACE)
        seedProduct("archived", "Archived", WORKSPACE)
        database.productDao().setArchived(WORKSPACE, "archived", true, FIXED_TIME)

        val rows = repository.observeBalances(WORKSPACE).first()

        assertEquals(listOf("active-zero"), rows.map { it.productId })
        assertEquals(0L, rows.single().quantityMilli)
    }

    @Test
    fun balanceProjectionUsesCaseInsensitiveNameOrderAndStableProductIdTieBreak() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedProduct("z-id", "Same", WORKSPACE)
        seedProduct("b-id", "alpha", WORKSPACE)
        seedProduct("a-id", "SAME", WORKSPACE)

        val ids = repository.observeBalances(WORKSPACE).first().map { it.productId }

        assertEquals(listOf("b-id", "a-id", "z-id"), ids)
    }

    @Test
    fun balanceFlowReflectsStockAdjustmentsWithoutDroppingOtherZeroStockRows() = runBlocking {
        seedWorkspace(WORKSPACE)
        val changed = seedProduct("changed", "Changed", WORKSPACE)
        seedProduct("untouched", "Untouched", WORKSPACE)
        val emissions = Channel<List<com.medcabine.app.data.local.StockBalanceRow>>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.IO) {
            repository.observeBalances(WORKSPACE).collect { emissions.send(it) }
        }
        try {
            val initial = withTimeout(10_000) { emissions.receive() }
            assertEquals(2, initial.size)
            assertEquals(0L, initial.single { it.productId == changed.id }.quantityMilli)

            repository.adjustStock(WORKSPACE, changed.id, 1_250L, "Counted stock", "balance-flow-1")
            val rows = withTimeout(10_000) { emissions.receive() }

            assertEquals(2, rows.size)
            assertEquals(1_250L, rows.single { it.productId == changed.id }.quantityMilli)
            assertEquals(0L, rows.single { it.productId == "untouched" }.quantityMilli)
        } finally {
            collector.cancelAndJoin()
            emissions.close()
        }
    }

    @Test
    fun balanceProjectionNeverIncludesMovementsFromAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val local = seedProduct("local-product", "Shared name", WORKSPACE)
        val foreign = seedProduct("foreign-product", "Shared name", OTHER_WORKSPACE)
        repository.adjustStock(WORKSPACE, local.id, 300L, "Local stock", "scope-local")
        repository.adjustStock(OTHER_WORKSPACE, foreign.id, 900L, "Foreign stock", "scope-foreign")

        val rows = repository.observeBalances(WORKSPACE).first()

        assertEquals(1, rows.size)
        assertEquals(local.id, rows.single().productId)
        assertEquals(300L, rows.single().quantityMilli)
    }

    @Test
    fun movementObservationRejectsBlankWorkspaceId() {
        val error = runCatching { repository.observeMovements(" ", "product") }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun movementObservationRejectsBlankProductId() {
        val error = runCatching { repository.observeMovements(WORKSPACE, "  ") }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun movementObservationRejectsZeroHistoryLimit() {
        val error = runCatching { repository.observeMovements(WORKSPACE, "product", 0) }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun movementObservationRejectsHistoryLimitAboveOneHundred() {
        val error = runCatching { repository.observeMovements(WORKSPACE, "product", 101) }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun movementHistoryIsScopedToWorkspaceAndProduct() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val local = seedProduct("history-local", "Local", WORKSPACE)
        val otherLocal = seedProduct("history-second", "Second", WORKSPACE)
        val foreign = seedProduct("history-foreign", "Foreign", OTHER_WORKSPACE)
        repository.adjustStock(WORKSPACE, local.id, 100L, "Local movement", "history-local")
        repository.adjustStock(WORKSPACE, otherLocal.id, 200L, "Other product movement", "history-second")
        repository.adjustStock(OTHER_WORKSPACE, foreign.id, 300L, "Foreign movement", "history-foreign")

        val rows = repository.observeMovements(WORKSPACE, local.id).first()

        assertEquals(1, rows.size)
        assertEquals(local.id, rows.single().productId)
        assertEquals("Local movement", rows.single().note)
    }

    @Test
    fun movementHistoryReturnsNewestFirstAndHonorsRequestedLimit() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("history-order", "History order", WORKSPACE)
        var clock = FIXED_TIME
        val timedRepository = InventoryRepository(
            database, database.productDao(), database.stockMovementDao()
        ) { ++clock }
        timedRepository.adjustStock(WORKSPACE, product.id, 100L, "first", "history-order-1")
        timedRepository.adjustStock(WORKSPACE, product.id, 100L, "second", "history-order-2")
        timedRepository.adjustStock(WORKSPACE, product.id, 100L, "third", "history-order-3")

        val rows = timedRepository.observeMovements(WORKSPACE, product.id, limit = 2).first()

        assertEquals(listOf("third", "second"), rows.map { it.note })
    }

    @Test
    fun movementHistoryFlowPublishesNewAdjustment() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("history-flow", "History flow", WORKSPACE)
        val emissions = Channel<List<StockMovementEntity>>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.IO) {
            repository.observeMovements(WORKSPACE, product.id).collect { emissions.send(it) }
        }
        try {
            val initial = withTimeout(10_000) { emissions.receive() }
            assertTrue(initial.isEmpty())

            repository.adjustStock(WORKSPACE, product.id, 450L, "New count", "history-flow-1")
            val rows = withTimeout(10_000) { emissions.receive() }

            assertEquals(1, rows.size)
            assertEquals(450L, rows.single().quantityDeltaMilli)
            assertEquals(450L, rows.single().quantityAfterMilli)
        } finally {
            collector.cancelAndJoin()
            emissions.close()
        }
    }

    @Test
    fun stockAdjustmentRejectsBlankWorkspaceWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("invalid-workspace", "Invalid workspace", WORKSPACE)

        val error = runCatching {
            repository.adjustStock(" ", product.id, 100L, "Reason", "invalid-workspace-request")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun stockAdjustmentRejectsBlankProductWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)

        val error = runCatching {
            repository.adjustStock(WORKSPACE, " ", 100L, "Reason", "invalid-product-request")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun stockAdjustmentRejectsZeroDeltaWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("zero-delta", "Zero delta", WORKSPACE)

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 0L, "Reason", "zero-delta-request")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun stockAdjustmentRejectsBlankReasonWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("blank-reason", "Blank reason", WORKSPACE)

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "  ", "blank-reason-request")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun stockAdjustmentRejectsReasonLongerThanTwoThousandCharactersWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("long-reason", "Long reason", WORKSPACE)

        val error = runCatching {
            repository.adjustStock(
                WORKSPACE, product.id, 100L, "r".repeat(2_001), "long-reason-request"
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id, "Workspace $id", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME
            )
        )
    }

    private suspend fun seedProduct(
        id: String,
        name: String,
        workspaceId: String,
        internalCode: String? = null
    ): ProductEntity {
        val product = ProductEntity(
            id = id,
            workspaceId = workspaceId,
            name = name,
            internalCode = internalCode,
            unit = "unit",
            latestPurchasePriceMinor = null,
            latestPurchaseAt = null,
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        )
        database.productDao().insertProduct(product)
        return product
    }

    private suspend fun movementCount(): Int =
        database.readInt("SELECT COUNT(*) FROM stock_movements")

    private companion object {
        const val WORKSPACE = "inventory-validation-workspace"
        const val OTHER_WORKSPACE = "inventory-validation-other"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
