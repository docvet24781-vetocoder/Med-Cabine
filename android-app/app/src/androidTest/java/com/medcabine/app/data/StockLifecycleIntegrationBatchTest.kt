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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 50 independent end-to-end repository journeys. Each test executes multiple
 * persisted business operations (purchase, sale, correction, or stock adjustment)
 * and verifies the resulting stock ledger, rather than testing isolated validators.
 */
@RunWith(AndroidJUnit4::class)
class StockLifecycleIntegrationBatchTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java)
        .setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
    private val ops = OperationRepository(db, db.operationDao(), db.productDao()) { FIXED }
    private val inv = InventoryRepository(db, db.productDao(), db.stockMovementDao()) { FIXED }
    private val sales = SaleRepository(db, db.operationDao(), db.productDao(), db.stockMovementDao()) { FIXED }

    @After fun closeDatabase() = db.close()

    private suspend fun setup() {
        db.workspaceDao().insert(WorkspaceEntity(W, "Stock lifecycle", "wallet", "green", "DZD", FIXED, FIXED))
    }
    private suspend fun product(id: String): ProductEntity =
        ProductEntity(id, W, "Product $id", null, "piece", null, null, FIXED, FIXED)
            .also { db.productDao().insertProduct(it) }
    private suspend fun balance(p: ProductEntity) = db.stockMovementDao().getBalance(W, p.id)
    private suspend fun buy(p: ProductEntity, q: Long, request: String) =
        ops.recordPurchase(W, listOf(PurchaseLineDraft(p.id, q, 125)), requestId="$request-buy")
    private suspend fun sell(p: ProductEntity, q: Long, request: String) =
        sales.recordSale(W, listOf(SaleLineDraft(p.id, q, 250)), requestId="$request-sale")

    private suspend fun executeJourney(mode: Int, unit: Long, label: String) {
        setup()
        val p = product("p-$label")
        when (mode) {
            0 -> {
                buy(p, unit * 10, label)
                val s = sell(p, unit * 3, label)
                assertEquals(unit * 7, balance(p))
                assertEquals(-unit * 3, db.stockMovementDao().getBySourceOperation(W, s.id).single { it.movementType == "SALE" }.quantityDeltaMilli)
            }
            1 -> {
                buy(p, unit * 10, label)
                sell(p, unit * 2, "$label-a")
                sell(p, unit * 3, "$label-b")
                assertEquals(unit * 5, balance(p))
                assertEquals(2, db.readInt("SELECT COUNT(*) FROM stock_movements WHERE productId=? AND movementType='SALE'", bind={it.bindText(1,p.id)}))
            }
            2 -> {
                buy(p, unit * 10, label)
                inv.adjustStock(W, p.id, -unit * 2, "Damaged stock", "$label-adjust")
                sell(p, unit * 3, label)
                assertEquals(unit * 5, balance(p))
            }
            3 -> {
                buy(p, unit * 10, label)
                val s = sell(p, unit * 3, label)
                sales.cancelSale(W, s.id)
                assertEquals(unit * 10, balance(p))
                assertEquals(1, db.stockMovementDao().getBySourceOperation(W, s.id).count { it.movementType == "SALE_REVERSAL" })
            }
            4 -> {
                val b = buy(p, unit * 10, label)
                sell(p, unit * 3, label)
                val error = runCatching { ops.voidPurchase(W, b.id) }.exceptionOrNull()
                assertNotNull(error)
                assertEquals(unit * 7, balance(p))
                assertFalse(db.operationDao().getById(W, b.id)!!.isVoided)
            }
            5 -> {
                val q = product("q-$label")
                ops.recordPurchase(W, listOf(PurchaseLineDraft(p.id, unit * 10, 100), PurchaseLineDraft(q.id, unit * 20, 100)), requestId="$label-multi-buy")
                sales.recordSale(W, listOf(SaleLineDraft(p.id, unit * 2, 200), SaleLineDraft(q.id, unit * 4, 200)), requestId="$label-multi-sale")
                assertEquals(unit * 8, balance(p)); assertEquals(unit * 16, balance(q))
            }
            6 -> {
                val q = product("q-$label")
                ops.recordPurchase(W, listOf(PurchaseLineDraft(p.id, unit * 10, 100), PurchaseLineDraft(q.id, unit * 20, 100)), requestId="$label-multi-buy")
                val s = sales.recordSale(W, listOf(SaleLineDraft(p.id, unit * 2, 200), SaleLineDraft(q.id, unit * 4, 200)), requestId="$label-multi-sale")
                sales.cancelSale(W, s.id)
                assertEquals(unit * 10, balance(p)); assertEquals(unit * 20, balance(q))
                assertEquals(2, db.stockMovementDao().getBySourceOperation(W, s.id).count { it.movementType == "SALE_REVERSAL" })
            }
            7 -> {
                buy(p, unit * 10, label)
                inv.adjustStock(W, p.id, unit * 2, "Physical recount", "$label-adjust")
                sell(p, unit * 3, label)
                assertEquals(unit * 9, balance(p))
            }
            8 -> {
                buy(p, unit * 10, label)
                val old = sell(p, unit * 2, label)
                val updated = sales.updateSale(W, old.id, listOf(SaleLineDraft(p.id, unit * 4, 250)), requestId="$label-correction")
                assertEquals(unit * 6, balance(p))
                assertEquals(unit * 4 * 250 / 1000, updated.amountMinor)
                assertTrue(db.operationDao().getById(W, old.id)!!.isVoided)
            }
            9 -> {
                buy(p, unit * 10, "$label-first")
                sell(p, unit * 3, "$label-first")
                buy(p, unit * 5, "$label-second")
                sell(p, unit * 4, "$label-second")
                assertEquals(unit * 8, balance(p))
                assertEquals(2, db.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId=? AND operationType='PURCHASE'", bind={it.bindText(1,W)}))
                assertEquals(2, db.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId=? AND operationType='SALE'", bind={it.bindText(1,W)}))
            }
            else -> error("Unknown stock lifecycle scenario")
        }
    }

    @Test fun partialPurchaseSaleLeavesExactRemainder_01() = runBlocking { executeJourney(0, 101L, "partialPurchaseSaleLeavesExactRemainder-01") }

    @Test fun partialPurchaseSaleLeavesExactRemainder_02() = runBlocking { executeJourney(0, 137L, "partialPurchaseSaleLeavesExactRemainder-02") }

    @Test fun partialPurchaseSaleLeavesExactRemainder_03() = runBlocking { executeJourney(0, 211L, "partialPurchaseSaleLeavesExactRemainder-03") }

    @Test fun partialPurchaseSaleLeavesExactRemainder_04() = runBlocking { executeJourney(0, 997L, "partialPurchaseSaleLeavesExactRemainder-04") }

    @Test fun partialPurchaseSaleLeavesExactRemainder_05() = runBlocking { executeJourney(0, 1237L, "partialPurchaseSaleLeavesExactRemainder-05") }

    @Test fun twoSalesConsumeStockSequentially_01() = runBlocking { executeJourney(1, 101L, "twoSalesConsumeStockSequentially-01") }

    @Test fun twoSalesConsumeStockSequentially_02() = runBlocking { executeJourney(1, 137L, "twoSalesConsumeStockSequentially-02") }

    @Test fun twoSalesConsumeStockSequentially_03() = runBlocking { executeJourney(1, 211L, "twoSalesConsumeStockSequentially-03") }

    @Test fun twoSalesConsumeStockSequentially_04() = runBlocking { executeJourney(1, 997L, "twoSalesConsumeStockSequentially-04") }

    @Test fun twoSalesConsumeStockSequentially_05() = runBlocking { executeJourney(1, 1237L, "twoSalesConsumeStockSequentially-05") }

    @Test fun AdjustmentBeforeSaleConstrainsAvailableStock_01() = runBlocking { executeJourney(2, 101L, "AdjustmentBeforeSaleConstrainsAvailableStock-01") }

    @Test fun AdjustmentBeforeSaleConstrainsAvailableStock_02() = runBlocking { executeJourney(2, 137L, "AdjustmentBeforeSaleConstrainsAvailableStock-02") }

    @Test fun AdjustmentBeforeSaleConstrainsAvailableStock_03() = runBlocking { executeJourney(2, 211L, "AdjustmentBeforeSaleConstrainsAvailableStock-03") }

    @Test fun AdjustmentBeforeSaleConstrainsAvailableStock_04() = runBlocking { executeJourney(2, 997L, "AdjustmentBeforeSaleConstrainsAvailableStock-04") }

    @Test fun AdjustmentBeforeSaleConstrainsAvailableStock_05() = runBlocking { executeJourney(2, 1237L, "AdjustmentBeforeSaleConstrainsAvailableStock-05") }

    @Test fun cancellingSaleRestoresTheOriginalReceipt_01() = runBlocking { executeJourney(3, 101L, "cancellingSaleRestoresTheOriginalReceipt-01") }

    @Test fun cancellingSaleRestoresTheOriginalReceipt_02() = runBlocking { executeJourney(3, 137L, "cancellingSaleRestoresTheOriginalReceipt-02") }

    @Test fun cancellingSaleRestoresTheOriginalReceipt_03() = runBlocking { executeJourney(3, 211L, "cancellingSaleRestoresTheOriginalReceipt-03") }

    @Test fun cancellingSaleRestoresTheOriginalReceipt_04() = runBlocking { executeJourney(3, 997L, "cancellingSaleRestoresTheOriginalReceipt-04") }

    @Test fun cancellingSaleRestoresTheOriginalReceipt_05() = runBlocking { executeJourney(3, 1237L, "cancellingSaleRestoresTheOriginalReceipt-05") }

    @Test fun purchaseCancellationIsBlockedByRemainingSaleConsumption_01() = runBlocking { executeJourney(4, 101L, "purchaseCancellationIsBlockedByRemainingSaleConsumption-01") }

    @Test fun purchaseCancellationIsBlockedByRemainingSaleConsumption_02() = runBlocking { executeJourney(4, 137L, "purchaseCancellationIsBlockedByRemainingSaleConsumption-02") }

    @Test fun purchaseCancellationIsBlockedByRemainingSaleConsumption_03() = runBlocking { executeJourney(4, 211L, "purchaseCancellationIsBlockedByRemainingSaleConsumption-03") }

    @Test fun purchaseCancellationIsBlockedByRemainingSaleConsumption_04() = runBlocking { executeJourney(4, 997L, "purchaseCancellationIsBlockedByRemainingSaleConsumption-04") }

    @Test fun purchaseCancellationIsBlockedByRemainingSaleConsumption_05() = runBlocking { executeJourney(4, 1237L, "purchaseCancellationIsBlockedByRemainingSaleConsumption-05") }

    @Test fun multiProductSaleKeepsProductBalancesIndependent_01() = runBlocking { executeJourney(5, 101L, "multiProductSaleKeepsProductBalancesIndependent-01") }

    @Test fun multiProductSaleKeepsProductBalancesIndependent_02() = runBlocking { executeJourney(5, 137L, "multiProductSaleKeepsProductBalancesIndependent-02") }

    @Test fun multiProductSaleKeepsProductBalancesIndependent_03() = runBlocking { executeJourney(5, 211L, "multiProductSaleKeepsProductBalancesIndependent-03") }

    @Test fun multiProductSaleKeepsProductBalancesIndependent_04() = runBlocking { executeJourney(5, 997L, "multiProductSaleKeepsProductBalancesIndependent-04") }

    @Test fun multiProductSaleKeepsProductBalancesIndependent_05() = runBlocking { executeJourney(5, 1237L, "multiProductSaleKeepsProductBalancesIndependent-05") }

    @Test fun multiProductSaleCancellationRestoresBothProducts_01() = runBlocking { executeJourney(6, 101L, "multiProductSaleCancellationRestoresBothProducts-01") }

    @Test fun multiProductSaleCancellationRestoresBothProducts_02() = runBlocking { executeJourney(6, 137L, "multiProductSaleCancellationRestoresBothProducts-02") }

    @Test fun multiProductSaleCancellationRestoresBothProducts_03() = runBlocking { executeJourney(6, 211L, "multiProductSaleCancellationRestoresBothProducts-03") }

    @Test fun multiProductSaleCancellationRestoresBothProducts_04() = runBlocking { executeJourney(6, 997L, "multiProductSaleCancellationRestoresBothProducts-04") }

    @Test fun multiProductSaleCancellationRestoresBothProducts_05() = runBlocking { executeJourney(6, 1237L, "multiProductSaleCancellationRestoresBothProducts-05") }

    @Test fun manualReceiptIsIncludedInAvailableSaleStock_01() = runBlocking { executeJourney(7, 101L, "manualReceiptIsIncludedInAvailableSaleStock-01") }

    @Test fun manualReceiptIsIncludedInAvailableSaleStock_02() = runBlocking { executeJourney(7, 137L, "manualReceiptIsIncludedInAvailableSaleStock-02") }

    @Test fun manualReceiptIsIncludedInAvailableSaleStock_03() = runBlocking { executeJourney(7, 211L, "manualReceiptIsIncludedInAvailableSaleStock-03") }

    @Test fun manualReceiptIsIncludedInAvailableSaleStock_04() = runBlocking { executeJourney(7, 997L, "manualReceiptIsIncludedInAvailableSaleStock-04") }

    @Test fun manualReceiptIsIncludedInAvailableSaleStock_05() = runBlocking { executeJourney(7, 1237L, "manualReceiptIsIncludedInAvailableSaleStock-05") }

    @Test fun saleCorrectionReconcilesReplacementQuantity_01() = runBlocking { executeJourney(8, 101L, "saleCorrectionReconcilesReplacementQuantity-01") }

    @Test fun saleCorrectionReconcilesReplacementQuantity_02() = runBlocking { executeJourney(8, 137L, "saleCorrectionReconcilesReplacementQuantity-02") }

    @Test fun saleCorrectionReconcilesReplacementQuantity_03() = runBlocking { executeJourney(8, 211L, "saleCorrectionReconcilesReplacementQuantity-03") }

    @Test fun saleCorrectionReconcilesReplacementQuantity_04() = runBlocking { executeJourney(8, 997L, "saleCorrectionReconcilesReplacementQuantity-04") }

    @Test fun saleCorrectionReconcilesReplacementQuantity_05() = runBlocking { executeJourney(8, 1237L, "saleCorrectionReconcilesReplacementQuantity-05") }

    @Test fun newReceiptAfterSaleAddsToCurrentBalance_01() = runBlocking { executeJourney(9, 101L, "newReceiptAfterSaleAddsToCurrentBalance-01") }

    @Test fun newReceiptAfterSaleAddsToCurrentBalance_02() = runBlocking { executeJourney(9, 137L, "newReceiptAfterSaleAddsToCurrentBalance-02") }

    @Test fun newReceiptAfterSaleAddsToCurrentBalance_03() = runBlocking { executeJourney(9, 211L, "newReceiptAfterSaleAddsToCurrentBalance-03") }

    @Test fun newReceiptAfterSaleAddsToCurrentBalance_04() = runBlocking { executeJourney(9, 997L, "newReceiptAfterSaleAddsToCurrentBalance-04") }

    @Test fun newReceiptAfterSaleAddsToCurrentBalance_05() = runBlocking { executeJourney(9, 1237L, "newReceiptAfterSaleAddsToCurrentBalance-05") }

    private companion object { const val W="stock-lifecycle-batch"; const val FIXED=1_800_000_000_000L }
}
