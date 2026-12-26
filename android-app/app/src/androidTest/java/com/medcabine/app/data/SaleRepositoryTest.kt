package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.DatabaseOperationGate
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SaleRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = SaleRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao(),
        stockMovementDao = database.stockMovementDao()
    ) { FIXED_TIME }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun recordsMultiLineSaleAndDecreasesStockAtomically() = runBlocking {
        seedWorkspace()
        val first = seedProduct("sale-a")
        val second = seedProduct("sale-b")
        seedStock(first.id, 5_000L)
        seedStock(second.id, 2_500L)

        val sale = repository.recordSale(
            workspaceId = WORKSPACE,
            lines = listOf(
                SaleLineDraft(first.id, 1_500L, 2_000L),
                SaleLineDraft(second.id, 500L, 3_000L)
            ),
            occurredAt = SALE_TIME,
            customerName = "  Client Alpha ",
            note = " Ticket 18 "
        )

        assertEquals(OperationType.SALE.name, sale.operationType)
        assertEquals(4_500L, sale.amountMinor)
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM sale_lines WHERE operationId = ?", bind = { it.bindText(1, sale.id) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM sale_requests WHERE operationId = ?", bind = { it.bindText(1, sale.id) }))
        assertEquals(3_500L, database.stockMovementDao().getBalance(WORKSPACE, first.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, second.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'SALE'", bind = { it.bindText(1, sale.id) }))
        assertEquals("Client Alpha", database.operationDao().getSaleRequestByOperation(WORKSPACE, sale.id)?.customerName)
    }

    @Test
    fun archivedWorkspaceRejectsSaleAndDraftWritesWithoutPartialMutations() = runBlocking {
        seedWorkspace()
        val product = seedProduct("archived-sale")
        seedStock(product.id, 3_000L)
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME)

        val draftError = runCatching {
            repository.saveSaleDraft(
                WORKSPACE,
                "archived-draft-request",
                "Client",
                "Draft",
                listOf(SaleDraftLineInput(product.id, "1", "100"))
            )
        }.exceptionOrNull()
        val saleError = runCatching {
            repository.recordSale(
                WORKSPACE,
                listOf(SaleLineDraft(product.id, 1_000L, 100L)),
                requestId = "archived-sale-request"
            )
        }.exceptionOrNull()

        assertNotNull(draftError)
        assertNotNull(saleError)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_drafts"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_requests"))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun archivedWorkspaceRejectsSaleCorrectionWithoutVoidingOriginalOrChangingStock() = runBlocking {
        seedWorkspace()
        val product = seedProduct("archived-sale-edit")
        seedStock(product.id, 4_000L)
        val original = repository.recordSale(
            WORKSPACE,
            listOf(SaleLineDraft(product.id, 1_000L, 200L)),
            requestId = "sale-before-archive"
        )
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME)

        val error = runCatching {
            repository.updateSale(
                WORKSPACE,
                original.id,
                listOf(SaleLineDraft(product.id, 1_500L, 250L)),
                requestId = "sale-edit-after-archive"
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE'"))
        assertEquals(3_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun insufficientStockRejectsEntireSaleWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        val enough = seedProduct("enough")
        val short = seedProduct("short")
        seedStock(enough.id, 5_000L)
        seedStock(short.id, 500L)

        val error = runCatching {
            repository.recordSale(
                WORKSPACE,
                listOf(SaleLineDraft(enough.id, 1_000L, 100L), SaleLineDraft(short.id, 1_000L, 100L))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'SALE'", bind = { it.bindText(1, WORKSPACE) }))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE'"))
        assertEquals(5_000L, database.stockMovementDao().getBalance(WORKSPACE, enough.id))
        assertEquals(500L, database.stockMovementDao().getBalance(WORKSPACE, short.id))
    }

    @Test
    fun saleRequestReplayIsIdempotentAndPayloadMismatchIsRejected() = runBlocking {
        seedWorkspace()
        val product = seedProduct("replay")
        seedStock(product.id, 5_000L)
        val request = "sale-replay-1"
        val lines = listOf(SaleLineDraft(product.id, 1_000L, 500L))
        val first = repository.recordSale(WORKSPACE, lines, SALE_TIME, "Client", "Note", request)
        val replay = repository.recordSale(WORKSPACE, lines, SALE_TIME, "Client", "Note", request)
        assertEquals(first.id, replay.id)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'SALE'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'SALE'"))
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))

        val mismatch = runCatching {
            repository.recordSale(WORKSPACE, listOf(SaleLineDraft(product.id, 2_000L, 500L)), SALE_TIME, "Client", "Note", request)
        }.exceptionOrNull()
        assertNotNull(mismatch)
        assertTrue(mismatch!!.message.orEmpty().contains("different sale data"))
        assertEquals(4_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun cancelledSaleRequestCannotBeReplayedAsSuccessfulSale() = runBlocking {
        seedWorkspace()
        val product = seedProduct("cancelled-replay")
        seedStock(product.id, 3_000L)