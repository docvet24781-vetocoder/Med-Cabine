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
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 100 independently executed persisted stock-adjustment journeys.
 * Each case posts an opening adjustment and a separate stock issue, then
 * verifies both ledger snapshots and the materialized balance.
 */
@RunWith(AndroidJUnit4::class)
class StockAdjustmentBoundaryBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = InventoryRepository(
        database, database.productDao(), database.stockMovementDao()
    ) { FIXED_TIME }

    @After fun closeDatabase() = database.close()

    private suspend fun seed() {
        database.workspaceDao().insert(
            WorkspaceEntity(WORKSPACE, "Adjustment batch", "wallet", "green", "DZD", FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun product(id: String): ProductEntity =
        ProductEntity(id, WORKSPACE, "Product $id", null, "piece", null, null, FIXED_TIME, FIXED_TIME)
            .also { database.productDao().insertProduct(it) }

    @Test fun auditedAdjustmentBoundaryCase_001() = runBlocking {
        seed()
        val product = product("case-1")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 200L, "Opening count", "open-1")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(200L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -100L, "Verified issue", "issue-1")
        assertEquals(200L, removal.quantityBeforeMilli)
        assertEquals(100L, removal.quantityAfterMilli)
        assertEquals(100L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_002() = runBlocking {
        seed()
        val product = product("case-2")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 274L, "Opening count", "open-2")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(274L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -137L, "Verified issue", "issue-2")
        assertEquals(274L, removal.quantityBeforeMilli)
        assertEquals(137L, removal.quantityAfterMilli)
        assertEquals(137L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_003() = runBlocking {
        seed()
        val product = product("case-3")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 348L, "Opening count", "open-3")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(348L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -174L, "Verified issue", "issue-3")
        assertEquals(348L, removal.quantityBeforeMilli)
        assertEquals(174L, removal.quantityAfterMilli)
        assertEquals(174L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_004() = runBlocking {
        seed()
        val product = product("case-4")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 422L, "Opening count", "open-4")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(422L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -211L, "Verified issue", "issue-4")
        assertEquals(422L, removal.quantityBeforeMilli)
        assertEquals(211L, removal.quantityAfterMilli)
        assertEquals(211L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_005() = runBlocking {
        seed()
        val product = product("case-5")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 496L, "Opening count", "open-5")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(496L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -248L, "Verified issue", "issue-5")
        assertEquals(496L, removal.quantityBeforeMilli)
        assertEquals(248L, removal.quantityAfterMilli)
        assertEquals(248L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_006() = runBlocking {
        seed()
        val product = product("case-6")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 570L, "Opening count", "open-6")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(570L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -285L, "Verified issue", "issue-6")
        assertEquals(570L, removal.quantityBeforeMilli)
        assertEquals(285L, removal.quantityAfterMilli)
        assertEquals(285L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_007() = runBlocking {
        seed()
        val product = product("case-7")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 644L, "Opening count", "open-7")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(644L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -322L, "Verified issue", "issue-7")
        assertEquals(644L, removal.quantityBeforeMilli)
        assertEquals(322L, removal.quantityAfterMilli)
        assertEquals(322L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_008() = runBlocking {
        seed()
        val product = product("case-8")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 718L, "Opening count", "open-8")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(718L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -359L, "Verified issue", "issue-8")
        assertEquals(718L, removal.quantityBeforeMilli)
        assertEquals(359L, removal.quantityAfterMilli)
        assertEquals(359L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_009() = runBlocking {
        seed()
        val product = product("case-9")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 792L, "Opening count", "open-9")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(792L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -396L, "Verified issue", "issue-9")
        assertEquals(792L, removal.quantityBeforeMilli)
        assertEquals(396L, removal.quantityAfterMilli)
        assertEquals(396L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_010() = runBlocking {
        seed()
        val product = product("case-10")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 866L, "Opening count", "open-10")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(866L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -433L, "Verified issue", "issue-10")
        assertEquals(866L, removal.quantityBeforeMilli)
        assertEquals(433L, removal.quantityAfterMilli)
        assertEquals(433L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_011() = runBlocking {
        seed()
        val product = product("case-11")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 940L, "Opening count", "open-11")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(940L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -470L, "Verified issue", "issue-11")
        assertEquals(940L, removal.quantityBeforeMilli)
        assertEquals(470L, removal.quantityAfterMilli)
        assertEquals(470L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_012() = runBlocking {
        seed()
        val product = product("case-12")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1014L, "Opening count", "open-12")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1014L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -507L, "Verified issue", "issue-12")
        assertEquals(1014L, removal.quantityBeforeMilli)
        assertEquals(507L, removal.quantityAfterMilli)
        assertEquals(507L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_013() = runBlocking {
        seed()
        val product = product("case-13")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1088L, "Opening count", "open-13")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1088L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -544L, "Verified issue", "issue-13")
        assertEquals(1088L, removal.quantityBeforeMilli)
        assertEquals(544L, removal.quantityAfterMilli)
        assertEquals(544L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_014() = runBlocking {
        seed()
        val product = product("case-14")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1162L, "Opening count", "open-14")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1162L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -581L, "Verified issue", "issue-14")
        assertEquals(1162L, removal.quantityBeforeMilli)
        assertEquals(581L, removal.quantityAfterMilli)
        assertEquals(581L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_015() = runBlocking {
        seed()
        val product = product("case-15")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1236L, "Opening count", "open-15")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1236L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -618L, "Verified issue", "issue-15")
        assertEquals(1236L, removal.quantityBeforeMilli)
        assertEquals(618L, removal.quantityAfterMilli)
        assertEquals(618L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_016() = runBlocking {
        seed()
        val product = product("case-16")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1310L, "Opening count", "open-16")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1310L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -655L, "Verified issue", "issue-16")
        assertEquals(1310L, removal.quantityBeforeMilli)
        assertEquals(655L, removal.quantityAfterMilli)
        assertEquals(655L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_017() = runBlocking {
        seed()
        val product = product("case-17")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1384L, "Opening count", "open-17")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1384L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -692L, "Verified issue", "issue-17")
        assertEquals(1384L, removal.quantityBeforeMilli)
        assertEquals(692L, removal.quantityAfterMilli)
        assertEquals(692L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_018() = runBlocking {
        seed()
        val product = product("case-18")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1458L, "Opening count", "open-18")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1458L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -729L, "Verified issue", "issue-18")
        assertEquals(1458L, removal.quantityBeforeMilli)
        assertEquals(729L, removal.quantityAfterMilli)
        assertEquals(729L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_019() = runBlocking {
        seed()
        val product = product("case-19")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1532L, "Opening count", "open-19")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1532L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -766L, "Verified issue", "issue-19")
        assertEquals(1532L, removal.quantityBeforeMilli)
        assertEquals(766L, removal.quantityAfterMilli)
        assertEquals(766L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_020() = runBlocking {
        seed()
        val product = product("case-20")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1606L, "Opening count", "open-20")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1606L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -803L, "Verified issue", "issue-20")
        assertEquals(1606L, removal.quantityBeforeMilli)
        assertEquals(803L, removal.quantityAfterMilli)
        assertEquals(803L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_021() = runBlocking {
        seed()
        val product = product("case-21")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1680L, "Opening count", "open-21")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1680L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -840L, "Verified issue", "issue-21")
        assertEquals(1680L, removal.quantityBeforeMilli)
        assertEquals(840L, removal.quantityAfterMilli)
        assertEquals(840L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_022() = runBlocking {
        seed()
        val product = product("case-22")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1754L, "Opening count", "open-22")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1754L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -877L, "Verified issue", "issue-22")
        assertEquals(1754L, removal.quantityBeforeMilli)
        assertEquals(877L, removal.quantityAfterMilli)
        assertEquals(877L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_023() = runBlocking {
        seed()
        val product = product("case-23")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1828L, "Opening count", "open-23")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1828L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -914L, "Verified issue", "issue-23")
        assertEquals(1828L, removal.quantityBeforeMilli)
        assertEquals(914L, removal.quantityAfterMilli)
        assertEquals(914L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_024() = runBlocking {
        seed()
        val product = product("case-24")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1902L, "Opening count", "open-24")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1902L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -951L, "Verified issue", "issue-24")
        assertEquals(1902L, removal.quantityBeforeMilli)
        assertEquals(951L, removal.quantityAfterMilli)
        assertEquals(951L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_025() = runBlocking {
        seed()
        val product = product("case-25")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 1976L, "Opening count", "open-25")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(1976L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -988L, "Verified issue", "issue-25")
        assertEquals(1976L, removal.quantityBeforeMilli)
        assertEquals(988L, removal.quantityAfterMilli)
        assertEquals(988L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_026() = runBlocking {
        seed()
        val product = product("case-26")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2050L, "Opening count", "open-26")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2050L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1025L, "Verified issue", "issue-26")
        assertEquals(2050L, removal.quantityBeforeMilli)
        assertEquals(1025L, removal.quantityAfterMilli)
        assertEquals(1025L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_027() = runBlocking {
        seed()
        val product = product("case-27")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2124L, "Opening count", "open-27")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2124L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1062L, "Verified issue", "issue-27")
        assertEquals(2124L, removal.quantityBeforeMilli)
        assertEquals(1062L, removal.quantityAfterMilli)
        assertEquals(1062L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_028() = runBlocking {
        seed()
        val product = product("case-28")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2198L, "Opening count", "open-28")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2198L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1099L, "Verified issue", "issue-28")
        assertEquals(2198L, removal.quantityBeforeMilli)
        assertEquals(1099L, removal.quantityAfterMilli)
        assertEquals(1099L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_029() = runBlocking {
        seed()
        val product = product("case-29")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2272L, "Opening count", "open-29")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2272L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1136L, "Verified issue", "issue-29")
        assertEquals(2272L, removal.quantityBeforeMilli)
        assertEquals(1136L, removal.quantityAfterMilli)
        assertEquals(1136L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_030() = runBlocking {
        seed()
        val product = product("case-30")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2346L, "Opening count", "open-30")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2346L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1173L, "Verified issue", "issue-30")
        assertEquals(2346L, removal.quantityBeforeMilli)
        assertEquals(1173L, removal.quantityAfterMilli)
        assertEquals(1173L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_031() = runBlocking {
        seed()
        val product = product("case-31")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2420L, "Opening count", "open-31")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2420L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1210L, "Verified issue", "issue-31")
        assertEquals(2420L, removal.quantityBeforeMilli)
        assertEquals(1210L, removal.quantityAfterMilli)
        assertEquals(1210L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_032() = runBlocking {
        seed()
        val product = product("case-32")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2494L, "Opening count", "open-32")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2494L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1247L, "Verified issue", "issue-32")
        assertEquals(2494L, removal.quantityBeforeMilli)
        assertEquals(1247L, removal.quantityAfterMilli)
        assertEquals(1247L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_033() = runBlocking {
        seed()
        val product = product("case-33")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2568L, "Opening count", "open-33")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2568L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1284L, "Verified issue", "issue-33")
        assertEquals(2568L, removal.quantityBeforeMilli)
        assertEquals(1284L, removal.quantityAfterMilli)
        assertEquals(1284L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_034() = runBlocking {
        seed()
        val product = product("case-34")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2642L, "Opening count", "open-34")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2642L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1321L, "Verified issue", "issue-34")
        assertEquals(2642L, removal.quantityBeforeMilli)
        assertEquals(1321L, removal.quantityAfterMilli)
        assertEquals(1321L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_035() = runBlocking {
        seed()
        val product = product("case-35")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2716L, "Opening count", "open-35")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2716L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1358L, "Verified issue", "issue-35")
        assertEquals(2716L, removal.quantityBeforeMilli)
        assertEquals(1358L, removal.quantityAfterMilli)
        assertEquals(1358L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_036() = runBlocking {
        seed()
        val product = product("case-36")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2790L, "Opening count", "open-36")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2790L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1395L, "Verified issue", "issue-36")
        assertEquals(2790L, removal.quantityBeforeMilli)
        assertEquals(1395L, removal.quantityAfterMilli)
        assertEquals(1395L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_037() = runBlocking {
        seed()
        val product = product("case-37")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2864L, "Opening count", "open-37")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2864L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1432L, "Verified issue", "issue-37")
        assertEquals(2864L, removal.quantityBeforeMilli)
        assertEquals(1432L, removal.quantityAfterMilli)
        assertEquals(1432L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_038() = runBlocking {
        seed()
        val product = product("case-38")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 2938L, "Opening count", "open-38")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(2938L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1469L, "Verified issue", "issue-38")
        assertEquals(2938L, removal.quantityBeforeMilli)
        assertEquals(1469L, removal.quantityAfterMilli)
        assertEquals(1469L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_039() = runBlocking {
        seed()
        val product = product("case-39")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3012L, "Opening count", "open-39")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3012L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1506L, "Verified issue", "issue-39")
        assertEquals(3012L, removal.quantityBeforeMilli)
        assertEquals(1506L, removal.quantityAfterMilli)
        assertEquals(1506L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_040() = runBlocking {
        seed()
        val product = product("case-40")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3086L, "Opening count", "open-40")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3086L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1543L, "Verified issue", "issue-40")
        assertEquals(3086L, removal.quantityBeforeMilli)
        assertEquals(1543L, removal.quantityAfterMilli)
        assertEquals(1543L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_041() = runBlocking {
        seed()
        val product = product("case-41")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3160L, "Opening count", "open-41")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3160L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1580L, "Verified issue", "issue-41")
        assertEquals(3160L, removal.quantityBeforeMilli)
        assertEquals(1580L, removal.quantityAfterMilli)
        assertEquals(1580L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_042() = runBlocking {
        seed()
        val product = product("case-42")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3234L, "Opening count", "open-42")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3234L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1617L, "Verified issue", "issue-42")
        assertEquals(3234L, removal.quantityBeforeMilli)
        assertEquals(1617L, removal.quantityAfterMilli)
        assertEquals(1617L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_043() = runBlocking {
        seed()
        val product = product("case-43")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3308L, "Opening count", "open-43")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3308L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1654L, "Verified issue", "issue-43")
        assertEquals(3308L, removal.quantityBeforeMilli)
        assertEquals(1654L, removal.quantityAfterMilli)
        assertEquals(1654L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_044() = runBlocking {
        seed()
        val product = product("case-44")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3382L, "Opening count", "open-44")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3382L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1691L, "Verified issue", "issue-44")
        assertEquals(3382L, removal.quantityBeforeMilli)
        assertEquals(1691L, removal.quantityAfterMilli)
        assertEquals(1691L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_045() = runBlocking {
        seed()
        val product = product("case-45")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3456L, "Opening count", "open-45")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3456L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1728L, "Verified issue", "issue-45")
        assertEquals(3456L, removal.quantityBeforeMilli)
        assertEquals(1728L, removal.quantityAfterMilli)
        assertEquals(1728L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_046() = runBlocking {
        seed()
        val product = product("case-46")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3530L, "Opening count", "open-46")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3530L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1765L, "Verified issue", "issue-46")
        assertEquals(3530L, removal.quantityBeforeMilli)
        assertEquals(1765L, removal.quantityAfterMilli)
        assertEquals(1765L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_047() = runBlocking {
        seed()
        val product = product("case-47")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3604L, "Opening count", "open-47")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3604L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1802L, "Verified issue", "issue-47")
        assertEquals(3604L, removal.quantityBeforeMilli)
        assertEquals(1802L, removal.quantityAfterMilli)
        assertEquals(1802L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_048() = runBlocking {
        seed()
        val product = product("case-48")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3678L, "Opening count", "open-48")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3678L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1839L, "Verified issue", "issue-48")
        assertEquals(3678L, removal.quantityBeforeMilli)
        assertEquals(1839L, removal.quantityAfterMilli)
        assertEquals(1839L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_049() = runBlocking {
        seed()
        val product = product("case-49")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3752L, "Opening count", "open-49")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3752L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1876L, "Verified issue", "issue-49")
        assertEquals(3752L, removal.quantityBeforeMilli)
        assertEquals(1876L, removal.quantityAfterMilli)
        assertEquals(1876L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_050() = runBlocking {
        seed()
        val product = product("case-50")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3826L, "Opening count", "open-50")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3826L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1913L, "Verified issue", "issue-50")
        assertEquals(3826L, removal.quantityBeforeMilli)
        assertEquals(1913L, removal.quantityAfterMilli)
        assertEquals(1913L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_051() = runBlocking {
        seed()
        val product = product("case-51")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3900L, "Opening count", "open-51")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3900L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1950L, "Verified issue", "issue-51")
        assertEquals(3900L, removal.quantityBeforeMilli)
        assertEquals(1950L, removal.quantityAfterMilli)
        assertEquals(1950L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_052() = runBlocking {
        seed()
        val product = product("case-52")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 3974L, "Opening count", "open-52")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(3974L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -1987L, "Verified issue", "issue-52")
        assertEquals(3974L, removal.quantityBeforeMilli)
        assertEquals(1987L, removal.quantityAfterMilli)
        assertEquals(1987L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_053() = runBlocking {
        seed()
        val product = product("case-53")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4048L, "Opening count", "open-53")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4048L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2024L, "Verified issue", "issue-53")
        assertEquals(4048L, removal.quantityBeforeMilli)
        assertEquals(2024L, removal.quantityAfterMilli)
        assertEquals(2024L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_054() = runBlocking {
        seed()
        val product = product("case-54")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4122L, "Opening count", "open-54")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4122L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2061L, "Verified issue", "issue-54")
        assertEquals(4122L, removal.quantityBeforeMilli)
        assertEquals(2061L, removal.quantityAfterMilli)
        assertEquals(2061L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_055() = runBlocking {
        seed()
        val product = product("case-55")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4196L, "Opening count", "open-55")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4196L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2098L, "Verified issue", "issue-55")
        assertEquals(4196L, removal.quantityBeforeMilli)
        assertEquals(2098L, removal.quantityAfterMilli)
        assertEquals(2098L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_056() = runBlocking {
        seed()
        val product = product("case-56")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4270L, "Opening count", "open-56")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4270L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2135L, "Verified issue", "issue-56")
        assertEquals(4270L, removal.quantityBeforeMilli)
        assertEquals(2135L, removal.quantityAfterMilli)
        assertEquals(2135L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_057() = runBlocking {
        seed()
        val product = product("case-57")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4344L, "Opening count", "open-57")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4344L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2172L, "Verified issue", "issue-57")
        assertEquals(4344L, removal.quantityBeforeMilli)
        assertEquals(2172L, removal.quantityAfterMilli)
        assertEquals(2172L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_058() = runBlocking {
        seed()
        val product = product("case-58")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4418L, "Opening count", "open-58")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4418L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2209L, "Verified issue", "issue-58")
        assertEquals(4418L, removal.quantityBeforeMilli)
        assertEquals(2209L, removal.quantityAfterMilli)
        assertEquals(2209L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_059() = runBlocking {
        seed()
        val product = product("case-59")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4492L, "Opening count", "open-59")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4492L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2246L, "Verified issue", "issue-59")
        assertEquals(4492L, removal.quantityBeforeMilli)
        assertEquals(2246L, removal.quantityAfterMilli)
        assertEquals(2246L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_060() = runBlocking {
        seed()
        val product = product("case-60")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4566L, "Opening count", "open-60")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4566L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2283L, "Verified issue", "issue-60")
        assertEquals(4566L, removal.quantityBeforeMilli)
        assertEquals(2283L, removal.quantityAfterMilli)
        assertEquals(2283L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_061() = runBlocking {
        seed()
        val product = product("case-61")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4640L, "Opening count", "open-61")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4640L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2320L, "Verified issue", "issue-61")
        assertEquals(4640L, removal.quantityBeforeMilli)
        assertEquals(2320L, removal.quantityAfterMilli)
        assertEquals(2320L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_062() = runBlocking {
        seed()
        val product = product("case-62")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4714L, "Opening count", "open-62")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4714L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2357L, "Verified issue", "issue-62")
        assertEquals(4714L, removal.quantityBeforeMilli)
        assertEquals(2357L, removal.quantityAfterMilli)
        assertEquals(2357L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_063() = runBlocking {
        seed()
        val product = product("case-63")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4788L, "Opening count", "open-63")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4788L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2394L, "Verified issue", "issue-63")
        assertEquals(4788L, removal.quantityBeforeMilli)
        assertEquals(2394L, removal.quantityAfterMilli)
        assertEquals(2394L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_064() = runBlocking {
        seed()
        val product = product("case-64")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4862L, "Opening count", "open-64")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4862L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2431L, "Verified issue", "issue-64")
        assertEquals(4862L, removal.quantityBeforeMilli)
        assertEquals(2431L, removal.quantityAfterMilli)
        assertEquals(2431L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_065() = runBlocking {
        seed()
        val product = product("case-65")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 4936L, "Opening count", "open-65")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(4936L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2468L, "Verified issue", "issue-65")
        assertEquals(4936L, removal.quantityBeforeMilli)
        assertEquals(2468L, removal.quantityAfterMilli)
        assertEquals(2468L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_066() = runBlocking {
        seed()
        val product = product("case-66")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5010L, "Opening count", "open-66")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5010L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2505L, "Verified issue", "issue-66")
        assertEquals(5010L, removal.quantityBeforeMilli)
        assertEquals(2505L, removal.quantityAfterMilli)
        assertEquals(2505L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_067() = runBlocking {
        seed()
        val product = product("case-67")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5084L, "Opening count", "open-67")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5084L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2542L, "Verified issue", "issue-67")
        assertEquals(5084L, removal.quantityBeforeMilli)
        assertEquals(2542L, removal.quantityAfterMilli)
        assertEquals(2542L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_068() = runBlocking {
        seed()
        val product = product("case-68")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5158L, "Opening count", "open-68")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5158L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2579L, "Verified issue", "issue-68")
        assertEquals(5158L, removal.quantityBeforeMilli)
        assertEquals(2579L, removal.quantityAfterMilli)
        assertEquals(2579L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_069() = runBlocking {
        seed()
        val product = product("case-69")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5232L, "Opening count", "open-69")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5232L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2616L, "Verified issue", "issue-69")
        assertEquals(5232L, removal.quantityBeforeMilli)
        assertEquals(2616L, removal.quantityAfterMilli)
        assertEquals(2616L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_070() = runBlocking {
        seed()
        val product = product("case-70")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5306L, "Opening count", "open-70")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5306L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2653L, "Verified issue", "issue-70")
        assertEquals(5306L, removal.quantityBeforeMilli)
        assertEquals(2653L, removal.quantityAfterMilli)
        assertEquals(2653L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_071() = runBlocking {
        seed()
        val product = product("case-71")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5380L, "Opening count", "open-71")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5380L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2690L, "Verified issue", "issue-71")
        assertEquals(5380L, removal.quantityBeforeMilli)
        assertEquals(2690L, removal.quantityAfterMilli)
        assertEquals(2690L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_072() = runBlocking {
        seed()
        val product = product("case-72")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5454L, "Opening count", "open-72")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5454L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2727L, "Verified issue", "issue-72")
        assertEquals(5454L, removal.quantityBeforeMilli)
        assertEquals(2727L, removal.quantityAfterMilli)
        assertEquals(2727L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_073() = runBlocking {
        seed()
        val product = product("case-73")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5528L, "Opening count", "open-73")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5528L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2764L, "Verified issue", "issue-73")
        assertEquals(5528L, removal.quantityBeforeMilli)
        assertEquals(2764L, removal.quantityAfterMilli)
        assertEquals(2764L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_074() = runBlocking {
        seed()
        val product = product("case-74")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5602L, "Opening count", "open-74")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5602L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2801L, "Verified issue", "issue-74")
        assertEquals(5602L, removal.quantityBeforeMilli)
        assertEquals(2801L, removal.quantityAfterMilli)
        assertEquals(2801L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_075() = runBlocking {
        seed()
        val product = product("case-75")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5676L, "Opening count", "open-75")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5676L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2838L, "Verified issue", "issue-75")
        assertEquals(5676L, removal.quantityBeforeMilli)
        assertEquals(2838L, removal.quantityAfterMilli)
        assertEquals(2838L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_076() = runBlocking {
        seed()
        val product = product("case-76")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5750L, "Opening count", "open-76")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5750L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2875L, "Verified issue", "issue-76")
        assertEquals(5750L, removal.quantityBeforeMilli)
        assertEquals(2875L, removal.quantityAfterMilli)
        assertEquals(2875L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_077() = runBlocking {
        seed()
        val product = product("case-77")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5824L, "Opening count", "open-77")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5824L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2912L, "Verified issue", "issue-77")
        assertEquals(5824L, removal.quantityBeforeMilli)
        assertEquals(2912L, removal.quantityAfterMilli)
        assertEquals(2912L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_078() = runBlocking {
        seed()
        val product = product("case-78")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5898L, "Opening count", "open-78")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5898L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2949L, "Verified issue", "issue-78")
        assertEquals(5898L, removal.quantityBeforeMilli)
        assertEquals(2949L, removal.quantityAfterMilli)
        assertEquals(2949L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_079() = runBlocking {
        seed()
        val product = product("case-79")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 5972L, "Opening count", "open-79")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(5972L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -2986L, "Verified issue", "issue-79")
        assertEquals(5972L, removal.quantityBeforeMilli)
        assertEquals(2986L, removal.quantityAfterMilli)
        assertEquals(2986L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_080() = runBlocking {
        seed()
        val product = product("case-80")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6046L, "Opening count", "open-80")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6046L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3023L, "Verified issue", "issue-80")
        assertEquals(6046L, removal.quantityBeforeMilli)
        assertEquals(3023L, removal.quantityAfterMilli)
        assertEquals(3023L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_081() = runBlocking {
        seed()
        val product = product("case-81")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6120L, "Opening count", "open-81")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6120L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3060L, "Verified issue", "issue-81")
        assertEquals(6120L, removal.quantityBeforeMilli)
        assertEquals(3060L, removal.quantityAfterMilli)
        assertEquals(3060L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_082() = runBlocking {
        seed()
        val product = product("case-82")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6194L, "Opening count", "open-82")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6194L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3097L, "Verified issue", "issue-82")
        assertEquals(6194L, removal.quantityBeforeMilli)
        assertEquals(3097L, removal.quantityAfterMilli)
        assertEquals(3097L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_083() = runBlocking {
        seed()
        val product = product("case-83")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6268L, "Opening count", "open-83")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6268L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3134L, "Verified issue", "issue-83")
        assertEquals(6268L, removal.quantityBeforeMilli)
        assertEquals(3134L, removal.quantityAfterMilli)
        assertEquals(3134L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_084() = runBlocking {
        seed()
        val product = product("case-84")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6342L, "Opening count", "open-84")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6342L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3171L, "Verified issue", "issue-84")
        assertEquals(6342L, removal.quantityBeforeMilli)
        assertEquals(3171L, removal.quantityAfterMilli)
        assertEquals(3171L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_085() = runBlocking {
        seed()
        val product = product("case-85")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6416L, "Opening count", "open-85")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6416L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3208L, "Verified issue", "issue-85")
        assertEquals(6416L, removal.quantityBeforeMilli)
        assertEquals(3208L, removal.quantityAfterMilli)
        assertEquals(3208L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_086() = runBlocking {
        seed()
        val product = product("case-86")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6490L, "Opening count", "open-86")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6490L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3245L, "Verified issue", "issue-86")
        assertEquals(6490L, removal.quantityBeforeMilli)
        assertEquals(3245L, removal.quantityAfterMilli)
        assertEquals(3245L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_087() = runBlocking {
        seed()
        val product = product("case-87")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6564L, "Opening count", "open-87")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6564L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3282L, "Verified issue", "issue-87")
        assertEquals(6564L, removal.quantityBeforeMilli)
        assertEquals(3282L, removal.quantityAfterMilli)
        assertEquals(3282L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_088() = runBlocking {
        seed()
        val product = product("case-88")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6638L, "Opening count", "open-88")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6638L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3319L, "Verified issue", "issue-88")
        assertEquals(6638L, removal.quantityBeforeMilli)
        assertEquals(3319L, removal.quantityAfterMilli)
        assertEquals(3319L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_089() = runBlocking {
        seed()
        val product = product("case-89")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6712L, "Opening count", "open-89")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6712L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3356L, "Verified issue", "issue-89")
        assertEquals(6712L, removal.quantityBeforeMilli)
        assertEquals(3356L, removal.quantityAfterMilli)
        assertEquals(3356L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_090() = runBlocking {
        seed()
        val product = product("case-90")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6786L, "Opening count", "open-90")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6786L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3393L, "Verified issue", "issue-90")
        assertEquals(6786L, removal.quantityBeforeMilli)
        assertEquals(3393L, removal.quantityAfterMilli)
        assertEquals(3393L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_091() = runBlocking {
        seed()
        val product = product("case-91")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6860L, "Opening count", "open-91")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6860L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3430L, "Verified issue", "issue-91")
        assertEquals(6860L, removal.quantityBeforeMilli)
        assertEquals(3430L, removal.quantityAfterMilli)
        assertEquals(3430L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_092() = runBlocking {
        seed()
        val product = product("case-92")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 6934L, "Opening count", "open-92")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(6934L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3467L, "Verified issue", "issue-92")
        assertEquals(6934L, removal.quantityBeforeMilli)
        assertEquals(3467L, removal.quantityAfterMilli)
        assertEquals(3467L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_093() = runBlocking {
        seed()
        val product = product("case-93")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7008L, "Opening count", "open-93")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7008L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3504L, "Verified issue", "issue-93")
        assertEquals(7008L, removal.quantityBeforeMilli)
        assertEquals(3504L, removal.quantityAfterMilli)
        assertEquals(3504L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_094() = runBlocking {
        seed()
        val product = product("case-94")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7082L, "Opening count", "open-94")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7082L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3541L, "Verified issue", "issue-94")
        assertEquals(7082L, removal.quantityBeforeMilli)
        assertEquals(3541L, removal.quantityAfterMilli)
        assertEquals(3541L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_095() = runBlocking {
        seed()
        val product = product("case-95")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7156L, "Opening count", "open-95")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7156L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3578L, "Verified issue", "issue-95")
        assertEquals(7156L, removal.quantityBeforeMilli)
        assertEquals(3578L, removal.quantityAfterMilli)
        assertEquals(3578L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_096() = runBlocking {
        seed()
        val product = product("case-96")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7230L, "Opening count", "open-96")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7230L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3615L, "Verified issue", "issue-96")
        assertEquals(7230L, removal.quantityBeforeMilli)
        assertEquals(3615L, removal.quantityAfterMilli)
        assertEquals(3615L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_097() = runBlocking {
        seed()
        val product = product("case-97")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7304L, "Opening count", "open-97")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7304L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3652L, "Verified issue", "issue-97")
        assertEquals(7304L, removal.quantityBeforeMilli)
        assertEquals(3652L, removal.quantityAfterMilli)
        assertEquals(3652L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_098() = runBlocking {
        seed()
        val product = product("case-98")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7378L, "Opening count", "open-98")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7378L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3689L, "Verified issue", "issue-98")
        assertEquals(7378L, removal.quantityBeforeMilli)
        assertEquals(3689L, removal.quantityAfterMilli)
        assertEquals(3689L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_099() = runBlocking {
        seed()
        val product = product("case-99")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7452L, "Opening count", "open-99")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7452L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3726L, "Verified issue", "issue-99")
        assertEquals(7452L, removal.quantityBeforeMilli)
        assertEquals(3726L, removal.quantityAfterMilli)
        assertEquals(3726L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    @Test fun auditedAdjustmentBoundaryCase_100() = runBlocking {
        seed()
        val product = product("case-100")
        val receipt = repository.adjustStock(WORKSPACE, product.id, 7526L, "Opening count", "open-100")
        assertEquals(0L, receipt.quantityBeforeMilli)
        assertEquals(7526L, receipt.quantityAfterMilli)
        val removal = repository.adjustStock(WORKSPACE, product.id, -3763L, "Verified issue", "issue-100")
        assertEquals(7526L, removal.quantityBeforeMilli)
        assertEquals(3763L, removal.quantityAfterMilli)
        assertEquals(3763L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND productId = ?", bind = { it.bindText(1, WORKSPACE); it.bindText(2, product.id) }))
    }

    private companion object {
        const val WORKSPACE = "stock-adjustment-boundary-batch"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
