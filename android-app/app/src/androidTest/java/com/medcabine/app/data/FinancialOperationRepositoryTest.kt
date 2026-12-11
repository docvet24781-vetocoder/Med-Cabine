package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FinancialOperationRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
    private val repository = OperationRepository(database, database.operationDao(), database.productDao()) { RECORDED_AT }
    @After fun closeDatabase() { database.close() }

    @Test fun recordsExpenseAndIncomeAsDistinctPositiveOperations() = runBlocking {
        seedWorkspace(SOURCE)
        val expense = repository.recordExpense(SOURCE, 2_500L, OCCURRED_AT, "Transport")
        val income = repository.recordIncome(SOURCE, 8_000L, OCCURRED_AT + 1, "Service")
        assertEquals(OperationType.EXPENSE.name, expense.operationType)
        assertEquals(OperationType.INCOME.name, income.operationType)
        assertEquals(2_500L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertEquals(8_000L, repository.observeTotal(SOURCE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test fun transferCreatesPairedEntriesAndIsNotExpenseOrIncome() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val transfer = repository.recordTransfer(SOURCE, DESTINATION, 4_250L, OCCURRED_AT, "Caisse")
        val source = database.operationDao().getById(SOURCE, transfer.sourceOperationId)
        val destination = database.operationDao().getById(DESTINATION, transfer.destinationOperationId)
        assertNotNull(source); assertNotNull(destination)
        assertEquals(OperationType.TRANSFER.name, source?.operationType)
        assertEquals(OperationType.TRANSFER.name, destination?.operationType)
        assertEquals(4_250L, source?.amountMinor); assertEquals(4_250L, destination?.amountMinor)
        assertEquals(1, database.openHelper.readableDatabase.query("SELECT id FROM workspace_transfers WHERE id = ?", arrayOf(transfer.id)).use { it.count })
        assertEquals(4_250L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(4_250L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertEquals(0L, repository.observeTotal(DESTINATION, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test fun rejectsSameWorkspaceDifferentCurrencyAndInvalidAmountsWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(OTHER, "EUR")
        assertNotNull(runCatching { repository.recordTransfer(SOURCE, SOURCE, 100L, OCCURRED_AT) }.exceptionOrNull())
        assertNotNull(runCatching { repository.recordTransfer(SOURCE, OTHER, 100L, OCCURRED_AT) }.exceptionOrNull())
        assertNotNull(runCatching { repository.recordExpense(SOURCE, 0L, OCCURRED_AT) }.exceptionOrNull())
        assertNotNull(runCatching { repository.recordIncome(SOURCE, -1L, OCCURRED_AT) }.exceptionOrNull())
        assertEquals(0, database.openHelper.readableDatabase.query("SELECT id FROM operations").use { it.count })
        assertEquals(0, database.openHelper.readableDatabase.query("SELECT id FROM workspace_transfers").use { it.count })
    }

    private suspend fun seedWorkspace(id: String, currency: String = "DZD") {
        database.workspaceDao().insert(WorkspaceEntity(id, id, "wallet", "green", currency, RECORDED_AT, RECORDED_AT))
    }
    private companion object {
        const val SOURCE = "financial-source"
        const val DESTINATION = "financial-destination"
        const val OTHER = "financial-other"
        const val OCCURRED_AT = 1_800_000_000_000L
        const val RECORDED_AT = 1_800_000_100_000L
    }
}
