package com.medcabine.app.data

import android.content.Context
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Disk-backed durability journeys. Every scenario closes Room and opens a new
 * instance against the same SQLite file before checking the persisted business state.
 */
@RunWith(AndroidJUnit4::class)
class StockLedgerDurabilityBatchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "stock-durability-${UUID.randomUUID()}.db"
    private var database: MedCabineDatabase? = null

    @Before
    fun openDatabase() {
        database = newDatabase()
    }

    @After
    fun cleanup() {
        database?.close()
        database = null
        context.deleteDatabase(databaseName)
    }

    private fun newDatabase() = Room.databaseBuilder(
        context,
        MedCabineDatabase::class.java,
        databaseName
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private fun reopenDatabase(): MedCabineDatabase {
        database?.close()
        database = newDatabase()
        return requireNotNull(database)
    }

    private fun db() = requireNotNull(database)

    private suspend fun seedWorkspace(id: String = WORKSPACE) {
        db().workspaceDao().insert(
            WorkspaceEntity(id, "Workspace $id", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun seedProduct(id: String, workspaceId: String = WORKSPACE) {
        db().productDao().insertProduct(
            ProductEntity(id, workspaceId, "Product $id", null, "piece", null, null, FIXED_TIME, FIXED_TIME)
        )
    }

    private fun operations() = OperationRepository(db(), db().operationDao(), db().productDao()) { FIXED_TIME }
    private fun sales() = SaleRepository(db(), db().operationDao(), db().productDao(), db().stockMovementDao()) { FIXED_TIME }
    private fun inventory() = InventoryRepository(db(), db().productDao(), db().stockMovementDao()) { FIXED_TIME }

    @Test
    fun purchaseReceiptAndBalanceSurviveClosingAndReopeningRoom() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        operations().recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 7_500L, 120L)), requestId = "durable-purchase")
        val reopened = reopenDatabase()
        assertEquals(7_500L, reopened.stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertEquals(1, reopened.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType='PURCHASE'"))
    }

    @Test
    fun saleAndPurchaseAuditRowsAndRemainingBalanceSurviveReopen() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        operations().recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 10_000L, 100L)), requestId = "durable-buy-sale")
        val sale = sales().recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 3_250L, 240L)), requestId = "durable-sale")
        val reopened = reopenDatabase()
        assertEquals(6_750L, reopened.stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertEquals(1, reopened.readInt("SELECT COUNT(*) FROM operations WHERE id=?", bind = { it.bindText(1, sale.id) }))
        assertEquals(1, reopened.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId=? AND movementType='SALE'", bind = { it.bindText(1, sale.id) }))
    }

    @Test
    fun saleRequestReplayAfterReopenDoesNotConsumeStockTwice() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        operations().recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 5_000L, 100L)), requestId = "durable-replay-buy")
        val lines = listOf(SaleLineDraft(PRODUCT, 1_250L, 300L))
        val first = sales().recordSale(WORKSPACE, lines, requestId = "durable-sale-replay")
        reopenDatabase()
        val replay = sales().recordSale(WORKSPACE, lines, requestId = "durable-sale-replay")
        assertEquals(first.id, replay.id)
        assertEquals(3_750L, db().stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertEquals(1, db().readInt("SELECT COUNT(*) FROM operations WHERE operationType='SALE'"))
    }

    @Test
    fun saleCancellationAfterReopenRestoresStockAndKeepsReversalAudit() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        operations().recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 9_000L, 100L)), requestId = "durable-cancel-buy")
        val sale = sales().recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 2_500L, 400L)), requestId = "durable-cancel-sale")
        reopenDatabase()
        val cancelled = sales().cancelSale(WORKSPACE, sale.id)
        assertNotNull(cancelled)
        assertEquals(9_000L, db().stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertEquals(1, db().readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId=? AND movementType='SALE_REVERSAL'", bind = { it.bindText(1, sale.id) }))
    }

    @Test
    fun manualStockAdjustmentSurvivesReopenWithItsReasonAndBalance() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        inventory().adjustStock(WORKSPACE, PRODUCT, 2_750L, "Physical count", "durable-adjustment")
        reopenDatabase()
        assertEquals(2_750L, db().stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertEquals(1, db().readInt("SELECT COUNT(*) FROM stock_movements WHERE idempotencyKey='stock-adjustment:durable-adjustment' AND movementType='ADJUSTMENT_IN' AND note='Physical count'"))
    }

    @Test
    fun saleDraftSurvivesDatabaseReopenWithoutLosingUserInput() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        sales().saveSaleDraft(WORKSPACE, "durable-draft", "Client One", "Call before delivery",
            listOf(SaleDraftLineInput(PRODUCT, "2.750", "18.40")))
        reopenDatabase()
        val draft = sales().loadSaleDraft(WORKSPACE)
        assertNotNull(draft)
        assertEquals("durable-draft", draft!!.requestId)
        assertEquals("Client One", draft.customerName)
        assertEquals("Call before delivery", draft.note)
        assertEquals("2.750", draft.lines.single().quantity)
        assertEquals("18.40", draft.lines.single().unitPrice)
    }

    @Test
    fun twoWorkspaceBalancesRemainSeparatedAfterReopen() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER)
        seedProduct(PRODUCT, WORKSPACE)
        seedProduct(OTHER_PRODUCT, OTHER)
        operations().recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 4_000L, 100L)), requestId = "durable-shop-buy")
        operations().recordPurchase(OTHER, listOf(PurchaseLineDraft(OTHER_PRODUCT, 9_000L, 100L)), requestId = "durable-personal-buy")
        reopenDatabase()
        assertEquals(4_000L, db().stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertEquals(9_000L, db().stockMovementDao().getBalance(OTHER, OTHER_PRODUCT))
    }

    @Test
    fun purchaseRequestReplayAfterReopenDoesNotDuplicateReceipt() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        val lines = listOf(PurchaseLineDraft(PRODUCT, 6_000L, 125L))
        val first = operations().recordPurchase(WORKSPACE, lines, requestId = "durable-purchase-replay")
        reopenDatabase()
        val replay = operations().recordPurchase(WORKSPACE, lines, requestId = "durable-purchase-replay")
        assertEquals(first.id, replay.id)
        assertEquals(6_000L, db().stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertEquals(1, db().readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType='PURCHASE'"))
    }

    @Test
    fun purchaseAndSaleLineDetailsRemainConsistentAfterReopen() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        val purchase = operations().recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 8_000L, 175L)), requestId = "durable-detail-buy")
        val sale = sales().recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 1_500L, 260L)), requestId = "durable-detail-sale")
        reopenDatabase()
        assertEquals(purchase.amountMinor, operations().getPurchaseLineDetails(WORKSPACE, purchase.id).sumOf { it.lineTotalMinor })
        assertEquals(sale.amountMinor, sales().getSaleLineDetails(WORKSPACE, sale.id).sumOf { it.lineTotalMinor })
        assertEquals(6_500L, db().stockMovementDao().getBalance(WORKSPACE, PRODUCT))
    }

    @Test
    fun archivedWorkspaceAndItsHistoricalStockRemainReadableAfterReopen() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        operations().recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 3_300L, 90L)), requestId = "durable-archive-buy")
        db().workspaceDao().archive(WORKSPACE, FIXED_TIME + 1L)
        reopenDatabase()
        assertEquals(3_300L, db().stockMovementDao().getBalance(WORKSPACE, PRODUCT))
        assertNotNull(db().workspaceDao().getById(WORKSPACE))
        assertEquals(true, db().workspaceDao().getById(WORKSPACE)?.isArchived)
    }

    @Test
    fun emptySaleDraftRemainsAbsentAfterReopen() = runBlocking {
        seedWorkspace()
        seedProduct(PRODUCT)
        sales().saveSaleDraft(WORKSPACE, "empty-draft", "", "", emptyList())
        reopenDatabase()
        assertNull(sales().loadSaleDraft(WORKSPACE))
    }

    private companion object {
        const val WORKSPACE = "durable-workspace"
        const val OTHER = "durable-other-workspace"
        const val PRODUCT = "durable-product"
        const val OTHER_PRODUCT = "durable-other-product"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
