package com.medcabine.app.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SaleReadContractBoundaryBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = SaleRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao(),
        stockMovementDao = database.stockMovementDao()
    )

    @After
    fun closeDatabase() = database.close()

    @Test
    fun observeSalesRejectsBlankWorkspace() {
        assertNotNull(runCatching { repository.observeSales(" ") }.exceptionOrNull())
    }

    @Test
    fun observeSalesRejectsSearchBeyondOneHundredCharacters() {
        assertNotNull(runCatching { repository.observeSales(WORKSPACE, "x".repeat(101)) }.exceptionOrNull())
    }

    @Test
    fun observeSalesRejectsZeroLimit() {
        assertNotNull(runCatching { repository.observeSales(WORKSPACE, limit = 0) }.exceptionOrNull())
    }

    @Test
    fun observeSalesRejectsNegativeLimit() {
        assertNotNull(runCatching { repository.observeSales(WORKSPACE, limit = -1) }.exceptionOrNull())
    }

    @Test
    fun observeSalesRejectsLimitAboveTwoHundred() {
        assertNotNull(runCatching { repository.observeSales(WORKSPACE, limit = 201) }.exceptionOrNull())
    }

    @Test
    fun observeSaleLinesRejectsBlankWorkspace() {
        assertNotNull(runCatching { repository.observeSaleLines(" ", SALE_ID) }.exceptionOrNull())
    }

    @Test
    fun observeSaleLinesRejectsBlankSaleId() {
        assertNotNull(runCatching { repository.observeSaleLines(WORKSPACE, " ") }.exceptionOrNull())
    }

    @Test
    fun getSaleLineDetailsRejectsBlankWorkspace() = runBlocking {
        assertNotNull(runCatching { repository.getSaleLineDetails(" ", SALE_ID) }.exceptionOrNull())
    }

    @Test
    fun getSaleLineDetailsRejectsBlankSaleId() = runBlocking {
        assertNotNull(runCatching { repository.getSaleLineDetails(WORKSPACE, " ") }.exceptionOrNull())
    }

    @Test
    fun getSaleLineDetailsRejectsNonSaleOperation() = runBlocking {
        database.workspaceDao().insert(
            WorkspaceEntity(
                WORKSPACE, "Read contract workspace", "wallet", "green", "DZD",
                FIXED_TIME, FIXED_TIME, false
            )
        )
        database.operationDao().insert(
            OperationEntity(
                id = SALE_ID,
                workspaceId = WORKSPACE,
                operationType = "EXPENSE",
                amountMinor = 500L,
                occurredAt = FIXED_TIME,
                createdAt = FIXED_TIME,
                note = "Not a sale"
            )
        )

        val error = runCatching {
            repository.getSaleLineDetails(WORKSPACE, SALE_ID)
        }.exceptionOrNull()

        assertNotNull(error)
        assert(error!!.message.orEmpty().contains("only for sales"))
    }

    private companion object {
        const val WORKSPACE = "sale-read-contract-workspace"
        const val SALE_ID = "not-a-sale-operation"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
