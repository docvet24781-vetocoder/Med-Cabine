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
