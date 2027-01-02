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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Independent persisted journeys for financial entries and paired workspace transfers.
 * These tests assert database state and audit preservation, not transient UI messages.
 */
@RunWith(AndroidJUnit4::class)
class FinancialTransferLifecycleBatchTest {
    private lateinit var database: MedCabineDatabase
    private lateinit var repository: OperationRepository

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        seedWorkspace(SOURCE)
        seedWorkspace(DESTINATION)
        repository = OperationRepository(
            database, database.operationDao(), database.productDao()
        ) { FIXED_TIME }
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    private suspend fun seedWorkspace(
        id: String,
        currency: String = "DZD"
    ) {
        database.workspaceDao().insert(
            WorkspaceEntity(id, id, "wallet", "emerald", currency, FIXED_TIME, FIXED_TIME)
        )
    }

    @Test
    fun expenseRejectsNegativeAmountWithoutPersisting() = runBlocking {
        assertTrue(runCatching { repository.recordExpense(SOURCE, -1L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
    }

    @Test
    fun expenseRejectsZeroAmountWithoutPersisting() = runBlocking {
        assertTrue(runCatching { repository.recordExpense(SOURCE, 0L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
    }

    @Test
    fun incomeRejectsNegativeAmountWithoutPersisting() = runBlocking {
        assertTrue(runCatching { repository.recordIncome(SOURCE, -1L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
    }

    @Test
    fun incomeRejectsZeroAmountWithoutPersisting() = runBlocking {
        assertTrue(runCatching { repository.recordIncome(SOURCE, 0L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
    }

    @Test
    fun expenseTrimsNoteBeforePersisting() = runBlocking {
        val expense = repository.recordExpense(SOURCE, 125L, note = "  fuel  ")
        assertEquals("fuel", expense.note)
    }

    @Test
    fun incomeTrimsNoteBeforePersisting() = runBlocking {
        val income = repository.recordIncome(SOURCE, 250L, note = "  service  ")
        assertEquals("service", income.note)
    }

    @Test
    fun expenseAndIncomeTotalsRemainSeparate() = runBlocking {
        repository.recordExpense(SOURCE, 300L)
        repository.recordIncome(SOURCE, 900L)
        assertEquals(300L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertEquals(900L, repository.observeTotal(SOURCE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test
    fun totalsUseInclusiveStartAndExclusiveEndDates() = runBlocking {
        repository.recordIncome(SOURCE, 100L, START)
        repository.recordIncome(SOURCE, 200L, END - 1L)
        repository.recordIncome(SOURCE, 400L, END)
        assertEquals(300L, repository.observeTotal(SOURCE, OperationType.INCOME, START, END).first())
    }

    @Test
    fun correctingExpenseVoidsOriginalAndPersistsReplacementAmount() = runBlocking {
        val original = repository.recordExpense(SOURCE, 100L)
        val replacement = repository.updateSimpleOperation(SOURCE, original.id, 175L, FIXED_TIME + 10L, "corrected")
        assertTrue(database.operationDao().getById(SOURCE, original.id)!!.isVoided)
        assertFalse(database.operationDao().getById(SOURCE, replacement.id)!!.isVoided)
        assertEquals(175L, replacement.amountMinor)
        assertEquals(175L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
    }

    @Test
    fun correctingIncomeKeepsIncomeTypeAndReconcilesTotal() = runBlocking {
        val original = repository.recordIncome(SOURCE, 400L)
        val replacement = repository.updateSimpleOperation(SOURCE, original.id, 650L, FIXED_TIME + 11L, "corrected")
        assertEquals(OperationType.INCOME.name, replacement.operationType)
        assertTrue(database.operationDao().getById(SOURCE, original.id)!!.isVoided)
        assertEquals(650L, repository.observeTotal(SOURCE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test
    fun voidExpenseRemovesItFromActiveTotalButKeepsAuditRow() = runBlocking {
        val expense = repository.recordExpense(SOURCE, 275L)
        repository.voidSimpleOperation(SOURCE, expense.id)
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertNotNull(database.operationDao().getById(SOURCE, expense.id))
    }

    @Test
    fun voidIncomeRemovesItFromActiveTotalButKeepsAuditRow() = runBlocking {
        val income = repository.recordIncome(SOURCE, 525L)
        repository.voidSimpleOperation(SOURCE, income.id)
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
        assertNotNull(database.operationDao().getById(SOURCE, income.id))
    }

    @Test
    fun alreadyVoidedExpenseCannotBeVoidedAgain() = runBlocking {
        val expense = repository.recordExpense(SOURCE, 100L)
        repository.voidSimpleOperation(SOURCE, expense.id)
        assertTrue(runCatching { repository.voidSimpleOperation(SOURCE, expense.id) }.isFailure)
    }

    @Test
    fun archivedWorkspaceRejectsNewIncome() = runBlocking {
        database.workspaceDao().archive(SOURCE, FIXED_TIME + 1L)
        assertTrue(runCatching { repository.recordIncome(SOURCE, 100L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
    }

    @Test
    fun transferRejectsZeroAmountWithoutCreatingEitherSide() = runBlocking {
        assertTrue(runCatching { repository.recordTransfer(SOURCE, DESTINATION, 0L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
        assertEquals(0, database.operationDao().observePage(DESTINATION, 20, 0).first().size)
    }

    @Test
    fun transferRejectsNegativeAmountWithoutCreatingEitherSide() = runBlocking {
        assertTrue(runCatching { repository.recordTransfer(SOURCE, DESTINATION, -1L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
        assertEquals(0, database.operationDao().observePage(DESTINATION, 20, 0).first().size)
    }

    @Test
    fun transferRejectsMissingSourceWorkspace() = runBlocking {
        assertTrue(runCatching { repository.recordTransfer("missing", DESTINATION, 100L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(DESTINATION, 20, 0).first().size)
    }

    @Test
    fun transferRejectsMissingDestinationWorkspace() = runBlocking {
        assertTrue(runCatching { repository.recordTransfer(SOURCE, "missing", 100L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
    }

    @Test
    fun transferRejectsArchivedSourceWorkspace() = runBlocking {
        database.workspaceDao().archive(SOURCE, FIXED_TIME + 1L)
        assertTrue(runCatching { repository.recordTransfer(SOURCE, DESTINATION, 100L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(DESTINATION, 20, 0).first().size)
    }

    @Test
    fun transferRejectsArchivedDestinationWorkspace() = runBlocking {
        database.workspaceDao().archive(DESTINATION, FIXED_TIME + 1L)
        assertTrue(runCatching { repository.recordTransfer(SOURCE, DESTINATION, 100L) }.isFailure)
        assertEquals(0, database.operationDao().observePage(SOURCE, 20, 0).first().size)
    }

    @Test
    fun transferTrimsNoteAndPersistsEqualAmountsOnBothSides() = runBlocking {
        val transfer = repository.recordTransfer(SOURCE, DESTINATION, 725L, note = "  cash float  ")
        assertEquals("cash float", transfer.note)
        assertEquals(725L, database.operationDao().getById(SOURCE, transfer.sourceOperationId)!!.amountMinor)
        assertEquals(725L, database.operationDao().getById(DESTINATION, transfer.destinationOperationId)!!.amountMinor)
    }

    @Test
    fun transferCorrectionVoidsBothOriginalRowsAndCreatesMatchedReplacementPair() = runBlocking {
        val original = repository.recordTransfer(SOURCE, DESTINATION, 500L)
        val replacement = repository.updateTransfer(SOURCE, original.sourceOperationId, 800L, FIXED_TIME + 20L, "adjusted")
        assertTrue(database.operationDao().getById(SOURCE, original.sourceOperationId)!!.isVoided)
        assertTrue(database.operationDao().getById(DESTINATION, original.destinationOperationId)!!.isVoided)
        assertEquals(800L, database.operationDao().getById(SOURCE, replacement.sourceOperationId)!!.amountMinor)
        assertEquals(800L, database.operationDao().getById(DESTINATION, replacement.destinationOperationId)!!.amountMinor)
        assertEquals(1, database.operationDao().observePage(SOURCE, 20, 0).first().count { it.operationType == OperationType.TRANSFER.name && !it.isVoided })
    }

    @Test
    fun transferCanBeVoidedFromDestinationAndVoidsBothSides() = runBlocking {
        val transfer = repository.recordTransfer(SOURCE, DESTINATION, 350L)
        repository.voidLinkedOperation(DESTINATION, transfer.destinationOperationId)
        assertTrue(database.operationDao().getById(SOURCE, transfer.sourceOperationId)!!.isVoided)
        assertTrue(database.operationDao().getById(DESTINATION, transfer.destinationOperationId)!!.isVoided)
    }

    @Test
    fun transferTotalsAreVisibleOnlyInTheirOwnWorkspaces() = runBlocking {
        repository.recordTransfer(SOURCE, DESTINATION, 640L)
        assertEquals(640L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(640L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
    }

    private companion object {
        const val SOURCE = "financial-transfer-source"
        const val DESTINATION = "financial-transfer-destination"
        const val FIXED_TIME = 1_800_000_000_000L
        const val START = FIXED_TIME + 100L
        const val END = FIXED_TIME + 200L
    }
}
