package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class InventoryAdjustmentBoundaryBatchTest {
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
    fun closeDatabase() = database.close()

    @Test
    fun adjustmentRejectsBlankRequestIdWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "Count", "  ")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsRequestIdLongerThanOneHundredTwentyCharactersWithoutWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "Count", "r".repeat(121))
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsUnknownWorkspaceWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)

        val error = runCatching {
            repository.adjustStock("missing-workspace", product.id, 100L, "Count", "missing-workspace")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsProductFromAnotherWorkspaceWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val foreign = seedProduct("foreign-product", OTHER_WORKSPACE)
        
        val error = runCatching {
            repository.adjustStock(WORKSPACE, foreign.id, 100L, "Count", "foreign-product")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsArchivedProductWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)
        database.productDao().setArchived(WORKSPACE, product.id, true, FIXED_TIME)

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 100L, "Count", "archived-product")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsRemovalGreaterThanAvailableStockWithoutPartialWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)
        repository.adjustStock(WORKSPACE, product.id, 500L, "Opening count", "opening-stock")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, -501L, "Correction", "over-removal")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(500L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, movementCount())
    }

    @Test
    fun adjustmentCanRemoveExactlyAllAvailableStockAndRecordsZeroEndingBalance() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)
        repository.adjustStock(WORKSPACE, product.id, 750L, "Opening count", "exact-opening")

        val removal = repository.adjustStock(
            WORKSPACE, product.id, -750L, "Physical count correction", "exact-depletion"
        )

        assertEquals("ADJUSTMENT_OUT", removal.movementType)
        assertEquals(-750L, removal.quantityDeltaMilli)
        assertEquals(750L, removal.quantityBeforeMilli)
        assertEquals(0L, removal.quantityAfterMilli)
        assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, movementCount())
    }

    @Test
    fun identicalAdjustmentReplayReturnsOriginalMovementWithoutChangingBalance() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)

        val first = repository.adjustStock(WORKSPACE, product.id, 1_250L, " Counted stock ", "replay-same")
        val replay = repository.adjustStock(WORKSPACE, product.id, 1_250L, "Counted stock", "replay-same")

        assertEquals(first.id, replay.id)
        assertEquals(1, movementCount())
        assertEquals(1_250L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals("Counted stock", replay.note)
    }

    @Test
    fun reusedAdjustmentRequestIdWithDifferentPayloadIsRejectedWithoutMutation() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)
        repository.adjustStock(WORKSPACE, product.id, 1_000L, "Count A", "replay-mismatch")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 2_000L, "Count B", "replay-mismatch")
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("different data"))
        assertEquals(1, movementCount())
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun positiveAdjustmentOverflowIsRejectedWithoutAddingLedgerMovement() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct(PRODUCT, WORKSPACE)
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = WORKSPACE,
                    productId = product.id,
                    quantityDeltaMilli = Long.MAX_VALUE,
                    quantityBeforeMilli = 0L,
                    quantityAfterMilli = Long.MAX_VALUE,
                    movementType = "OPENING",
                    sourceOperationId = null,
                    sourceLineId = null,
                    reversalOfMovementId = null,
                    idempotencyKey = "overflow-opening",
                    occurredAt = FIXED_TIME,
                    createdAt = FIXED_TIME,
                    note = "Boundary fixture"
                )
            )
        )

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 1L, "Overflow", "overflow-request")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(Long.MAX_VALUE, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, movementCount())
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(id, "Workspace $id", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun seedProduct(id: String, workspaceId: String): ProductEntity {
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
        const val WORKSPACE = "inventory-adjustment-workspace"
        const val OTHER_WORKSPACE = "inventory-adjustment-other"
        const val PRODUCT = "inventory-adjustment-product"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
