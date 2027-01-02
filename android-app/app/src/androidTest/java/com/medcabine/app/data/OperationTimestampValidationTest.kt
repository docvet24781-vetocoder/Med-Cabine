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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationTimestampValidationTest {
    private lateinit var database: MedCabineDatabase
    private lateinit var operations: OperationRepository
    private lateinit var sales: SaleRepository

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        database.workspaceDao().insert(workspace(SOURCE))
        database.workspaceDao().insert(workspace(DESTINATION))
        database.productDao().insertProduct(product())
        database.stockMovementDao().insertAll(listOf(
            StockMovementEntity(
                id = "opening-stock", workspaceId = SOURCE, productId = PRODUCT,
                quantityDeltaMilli = 5_000L, quantityBeforeMilli = 0L, quantityAfterMilli = 5_000L,
                movementType = "ADJUSTMENT_IN", sourceOperationId = null, sourceLineId = null,
                reversalOfMovementId = null, idempotencyKey = "opening-stock",
                occurredAt = VALID_DATE, createdAt = VALID_DATE, note = "Opening stock"
            )
        ))
        operations = OperationRepository(database, database.operationDao(), database.productDao()) { VALID_DATE }
        sales = SaleRepository(
            database, database.operationDao(), database.productDao(),
            database.stockMovementDao()
        ) { VALID_DATE }
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun purchaseRejectsZeroAndNegativeDatesWithoutAnyWrites() = runBlocking {
        for (date in INVALID_DATES) {
            assertTrue(runCatching {
                operations.recordPurchase(
                    SOURCE, listOf(PurchaseLineDraft(PRODUCT, 1_000L, 250L)), occurredAt = date
                )
            }.isFailure)
        }
        assertEquals(0, operationCount())
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM price_history"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun saleRejectsZeroAndNegativeDatesWithoutChangingStockOrWritingRows() = runBlocking {
        for (date in INVALID_DATES) {
            assertTrue(runCatching {
                sales.recordSale(
                    SOURCE, listOf(SaleLineDraft(PRODUCT, 1_000L, 500L)), occurredAt = date
                )
            }.isFailure)
        }
        assertEquals(0, operationCount())
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(5_000L, database.stockMovementDao().getBalance(SOURCE, PRODUCT))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun transferRejectsZeroAndNegativeDatesWithoutWritingEitherSide() = runBlocking {
        for (date in INVALID_DATES) {
            assertTrue(runCatching {
                operations.recordTransfer(SOURCE, DESTINATION, 500L, occurredAt = date)
            }.isFailure)
        }
        assertEquals(0, operationCount(SOURCE))
        assertEquals(0, operationCount(DESTINATION))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM transfers"))
    }

    @Test
    fun expenseAndIncomeRejectZeroAndNegativeDatesWithoutPersisting() = runBlocking {
        for (date in INVALID_DATES) {
            assertTrue(runCatching { operations.recordExpense(SOURCE, 100L, occurredAt = date) }.isFailure)
            assertTrue(runCatching { operations.recordIncome(SOURCE, 100L, occurredAt = date) }.isFailure)
        }
        assertEquals(0, operationCount())
    }

    private suspend fun operationCount(workspaceId: String = SOURCE): Int =
        database.operationDao().observePage(workspaceId, 50, 0).let { flow ->
            kotlinx.coroutines.flow.first(flow).size
        }

    private fun workspace(id: String) = WorkspaceEntity(
        id, id, "wallet", "green", "DZD", VALID_DATE, VALID_DATE
    )

    private fun product() = ProductEntity(
        PRODUCT, SOURCE, "Test product", null, "piece", null, null, VALID_DATE, VALID_DATE
    )

    private companion object {
        const val SOURCE = "timestamp-source"
        const val DESTINATION = "timestamp-destination"
        const val PRODUCT = "timestamp-product"
        const val VALID_DATE = 1_800_000_000_000L
        val INVALID_DATES = listOf(0L, -1L)
    }
}
