package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InventoryAdjustmentPersistenceContractTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = InventoryRepository(
        database, database.productDao(), database.stockMovementDao()
    ) { FIXED_TIME }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun adjustmentRejectsUnknownWorkspaceWithoutLedgerWrites() = runBlocking {
        val error = runCatching {
            repository.adjustStock("missing-workspace", "product", 10L, "Count", "missing-workspace")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsArchivedWorkspaceWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME)
        seedProduct("archived-workspace-product")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, "archived-workspace-product", 10L, "Count", "archived-workspace")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsUnknownProductWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val error = runCatching {
            repository.adjustStock(WORKSPACE, "missing-product", 10L, "Count", "missing-product")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentRejectsArchivedProductWithoutLedgerWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("archived-product")
        database.productDao().setArchived(WORKSPACE, product.id, true, FIXED_TIME)

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 10L, "Count", "archived-product")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun adjustmentAcceptsReasonAtExactTwoThousandCharacterLimit() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("maximum-reason")
        val reason = "r".repeat(2_000)

        val movement = repository.adjustStock(WORKSPACE, product.id, 10L, reason, "maximum-reason")

        assertEquals(reason, movement.note)
        assertEquals(1, movementCount())
    }

    @Test
    fun adjustmentAcceptsRequestIdAtExactOneHundredTwentyCharacterLimit() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("maximum-request-id")

        val movement = repository.adjustStock(
            WORKSPACE, product.id, 10L, "Count", "x".repeat(120)
        )

        assertNotNull(movement.id)
        assertEquals(10L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, movementCount())
    }

    @Test
    fun adjustmentRejectsRequestIdLongerThanOneHundredTwentyCharactersWithoutWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("oversized-request-id")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 10L, "Count", "x".repeat(121))
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, movementCount())
    }

    @Test
    fun identicalAdjustmentReplayReturnsOriginalMovementWithoutDuplicateLedgerWrite() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("exact-replay")

        val first = repository.adjustStock(WORKSPACE, product.id, 125L, "Physical count", "exact-replay")
        val replay = repository.adjustStock(WORKSPACE, product.id, 125L, "  Physical count  ", "exact-replay")

        assertEquals(first.id, replay.id)
        assertEquals(125L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, movementCount())
    }

    @Test
    fun reusedRequestIdWithDifferentQuantityIsRejectedWithoutMutation() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("changed-quantity")
        val original = repository.adjustStock(WORKSPACE, product.id, 125L, "Physical count", "changed-quantity")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 126L, "Physical count", "changed-quantity")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(125L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, movementCount())
        assertEquals(original.id, database.stockMovementDao()
            .getByIdempotencyKey(WORKSPACE, "stock-adjustment:changed-quantity")?.id)
    }

    @Test
    fun reusedRequestIdWithDifferentReasonIsRejectedWithoutMutation() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("changed-reason")
        repository.adjustStock(WORKSPACE, product.id, 125L, "Physical count", "changed-reason")

        val error = runCatching {
            repository.adjustStock(WORKSPACE, product.id, 125L, "Damaged stock", "changed-reason")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(125L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(1, movementCount())
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(id, "Workspace $id", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun seedProduct(id: String): ProductEntity {
        val product = ProductEntity(
            id = id,
            workspaceId = WORKSPACE,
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
        const val WORKSPACE = "inventory-persistence-workspace"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
