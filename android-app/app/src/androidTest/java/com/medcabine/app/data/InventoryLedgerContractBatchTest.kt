package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InventoryLedgerContractBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private var clockTime = FIXED_TIME
    private val repository = InventoryRepository(
        database, database.productDao(), database.stockMovementDao()
    ) { clockTime }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun negativeAdjustmentRecordsOutgoingMovementAndExactBeforeAfterBalances() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("negative-delta")
        repository.adjustStock(WORKSPACE, product.id, 900L, "Opening count", "negative-open")

        val movement = repository.adjustStock(WORKSPACE, product.id, -350L, "Used stock", "negative-use")

        assertEquals("ADJUSTMENT_OUT", movement.movementType)
        assertEquals(-350L, movement.quantityDeltaMilli)
        assertEquals(900L, movement.quantityBeforeMilli)
        assertEquals(550L, movement.quantityAfterMilli)
        assertEquals(550L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun adjustmentTrimsReasonBeforePersistingMovement() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("trim-reason")

        val movement = repository.adjustStock(WORKSPACE, product.id, 10L, "  Physical count  ", "trim-reason")

        assertEquals("Physical count", movement.note)
    }

    @Test
    fun adjustmentUsesInjectedClockForOccurredAndCreatedTimestamps() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("fixed-clock")

        val movement = repository.adjustStock(WORKSPACE, product.id, 10L, "Count", "fixed-clock")

        assertEquals(FIXED_TIME, movement.occurredAt)
        assertEquals(FIXED_TIME, movement.createdAt)
    }

    @Test
    fun sameRequestIdCanBeUsedIndependentlyInDifferentWorkspaces() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val firstProduct = seedProduct("same-request-a", WORKSPACE)
        val secondProduct = seedProduct("same-request-b", OTHER_WORKSPACE)

        val first = repository.adjustStock(WORKSPACE, firstProduct.id, 100L, "Count", "shared-request")
        val second = repository.adjustStock(OTHER_WORKSPACE, secondProduct.id, 200L, "Count", "shared-request")

        assertTrue(first.id != second.id)
        assertEquals(100L, database.stockMovementDao().getBalance(WORKSPACE, firstProduct.id))
        assertEquals(200L, database.stockMovementDao().getBalance(OTHER_WORKSPACE, secondProduct.id))
    }

    @Test
    fun sameRequestIdCannotBeReusedForAnotherProductInSameWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE)
        val firstProduct = seedProduct("request-product-a")
        val secondProduct = seedProduct("request-product-b")
        repository.adjustStock(WORKSPACE, firstProduct.id, 100L, "Count", "shared-request")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, secondProduct.id, 100L, "Count", "shared-request")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(100L, database.stockMovementDao().getBalance(WORKSPACE, firstProduct.id))
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, secondProduct.id))
        assertEquals(1, movementCount())
    }

    @Test
    fun balanceSearchAcceptsMaximumOneHundredCharacterQuery() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedProduct("query-limit")

        val rows = repository.observeBalances(WORKSPACE, "x".repeat(100)).first()

        assertTrue(rows.isEmpty())
    }

    @Test
    fun blankBalanceSearchReturnsAllActiveProducts() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedProduct("all-a")
        seedProduct("all-b")

        val rows = repository.observeBalances(WORKSPACE, "   ").first()

        assertEquals(setOf("all-a", "all-b"), rows.map { it.productId }.toSet())
    }

    @Test
    fun movementHistoryAcceptsMinimumLimitAndReturnsOneNewestMovement() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("limit-one")
        repository.adjustStock(WORKSPACE, product.id, 10L, "First", "limit-one-a")
        // Give the second movement a strictly later timestamp so this test verifies
        // the repository's newest-first ordering rather than relying on a tie-breaker.
        clockTime = FIXED_TIME + 1L
        repository.adjustStock(WORKSPACE, product.id, 10L, "Second", "limit-one-b")

        val rows = repository.observeMovements(WORKSPACE, product.id, limit = 1).first()

        assertEquals(1, rows.size)
        assertEquals("Second", rows.single().note)
    }

    @Test
    fun movementHistoryAcceptsMaximumLimitOfOneHundred() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("limit-hundred")
        repository.adjustStock(WORKSPACE, product.id, 1L, "Only movement", "limit-hundred")

        val rows = repository.observeMovements(WORKSPACE, product.id, limit = 100).first()

        assertEquals(1, rows.size)
        assertEquals("Only movement", rows.single().note)
    }

    @Test
    fun minimumLongRemovalFromZeroStockIsRejectedWithoutLedgerWrite() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("minimum-long")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, Long.MIN_VALUE, "Invalid removal", "minimum-long")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(0, movementCount())
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(id, "Workspace $id", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun seedProduct(id: String, workspaceId: String = WORKSPACE): ProductEntity {
        val product = ProductEntity(
            id = id,
            workspaceId = workspaceId,
            name = "Product $id",
            internalCode = null,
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
        const val WORKSPACE = "inventory-contract-workspace"
        const val OTHER_WORKSPACE = "inventory-contract-other"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
