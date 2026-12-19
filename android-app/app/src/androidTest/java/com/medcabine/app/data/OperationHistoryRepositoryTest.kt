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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationHistoryRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = OperationRepository(
        database,
        database.operationDao(),
        database.productDao()
    ) { RECORDED_AT }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun filtersByWorkspaceTypeLiteralSearchAndOccurrenceRange() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        repository.recordExpense(SOURCE, 1_000L, OCCURRED_AT, "Fuel 100%")
        repository.recordIncome(SOURCE, 2_000L, OCCURRED_AT + 1, "Consulting")
        repository.recordExpense(OTHER, 9_000L, OCCURRED_AT, "Fuel 100%")

        val filtered = repository.observeHistory(
            SOURCE,
            OperationHistoryFilter(
                operationType = OperationType.EXPENSE,
                search = "100%",
                fromInclusive = OCCURRED_AT,
                toExclusive = OCCURRED_AT + 1
            )
        ).first()

        assertEquals(1, filtered.size)
        assertEquals("Fuel 100%", filtered.single().note)
        assertEquals(SOURCE, filtered.single().workspaceId)

        val wildcardOnly = repository.observeHistory(
            SOURCE,
            OperationHistoryFilter(search = "%")
        ).first()
        assertEquals(1, wildcardOnly.size)
        val otherWorkspaceRows = repository.observeHistory(OTHER, OperationHistoryFilter()).first()
        assertEquals(1, otherWorkspaceRows.size)
        assertTrue(otherWorkspaceRows.all { it.workspaceId == OTHER })
    }

    @Test
    fun transferHistoryShowsExactlyOneCorrectSideAndCounterparty() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(DESTINATION)
        repository.recordTransfer(SOURCE, DESTINATION, 4_250L, OCCURRED_AT, "Caisse")

        val outgoing = repository.observeHistory(SOURCE, OperationHistoryFilter()).first()
        val incoming = repository.observeHistory(DESTINATION, OperationHistoryFilter()).first()

        assertEquals(1, outgoing.size)
        assertEquals(1, incoming.size)
        assertEquals("OUTGOING", outgoing.single().transferDirection)
        assertEquals("INCOMING", incoming.single().transferDirection)
        assertEquals(DESTINATION, outgoing.single().counterpartyWorkspaceName)
        assertEquals(SOURCE, incoming.single().counterpartyWorkspaceName)
        assertEquals(outgoing.single().transferId, incoming.single().transferId)
        assertNull(outgoing.single().supplierName)
    }

    @Test
    fun voidedOperationsRemainVisibleInAuditHistory() = runBlocking {
        seedWorkspace(SOURCE)
        database.operationDao().insert(
            com.medcabine.app.data.local.OperationEntity(
                id = "voided-expense",
                workspaceId = SOURCE,
                operationType = OperationType.EXPENSE.name,
                amountMinor = 900L,
                occurredAt = OCCURRED_AT,
                createdAt = RECORDED_AT,
                note = "Correction requested",
                isVoided = true
            )
        )
        val rows = repository.observeHistory(SOURCE, OperationHistoryFilter()).first()
        assertEquals(1, rows.size)
        assertEquals("voided-expense", rows.single().id)
        assertTrue(rows.single().isVoided)
    }

    @Test
    fun editingAndVoidingSimpleOperationsPreservesAuditTrailAndActiveBalances() = runBlocking {
        seedWorkspace(SOURCE)
        val original = repository.recordExpense(SOURCE, 1_250L, OCCURRED_AT, "Fuel")
        val replacement = repository.updateSimpleOperation(
            workspaceId = SOURCE,
            operationId = original.id,
            amountMinor = 1_500L,
            occurredAt = OCCURRED_AT + 10,
            note = "Fuel corrected"
        )

        assertTrue(replacement.id != original.id)
        assertEquals(OperationType.EXPENSE.name, replacement.operationType)
        assertEquals(1_500L, replacement.amountMinor)
        assertTrue(replacement.note.orEmpty().contains(original.id))
        assertTrue(database.operationDao().getById(SOURCE, original.id)?.isVoided == true)
        assertEquals(listOf(replacement.id), repository.observeOperations(SOURCE).first().map { it.id })

        val voided = repository.voidSimpleOperation(SOURCE, replacement.id)
        assertTrue(voided.isVoided)
        assertTrue(repository.observeOperations(SOURCE).first().isEmpty())

        val history = repository.observeHistory(SOURCE, OperationHistoryFilter()).first()
        assertEquals(2, history.size)
        assertTrue(history.all { it.isVoided })
        assertTrue(history.any { it.id == original.id })
        assertTrue(history.any { it.id == replacement.id })
    }

    @Test
    fun simpleOperationCorrectionRejectsForeignWorkspaceAndUnsupportedTypes() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val expense = repository.recordExpense(SOURCE, 500L, OCCURRED_AT, "Local")
        val foreignError = runCatching {
            repository.updateSimpleOperation(OTHER, expense.id, 600L, OCCURRED_AT, "Foreign")
        }.exceptionOrNull()
        assertTrue(foreignError is IllegalArgumentException)

        val transfer = repository.recordTransfer(SOURCE, OTHER, 100L, OCCURRED_AT, "Internal")
        val unsupportedError = runCatching {
            repository.voidSimpleOperation(SOURCE, transfer.sourceOperationId)
        }.exceptionOrNull()
        assertTrue(unsupportedError is IllegalArgumentException)
        assertTrue(database.operationDao().getById(SOURCE, transfer.sourceOperationId)?.isVoided == false)
    }

    @Test
    fun historyUsesBoundedPagesAndExactAmountOrdering() = runBlocking {
        seedWorkspace(SOURCE)
        repository.recordExpense(SOURCE, 300L, OCCURRED_AT, "Third")
        repository.recordExpense(SOURCE, 100L, OCCURRED_AT + 1, "First")
        repository.recordExpense(SOURCE, 200L, OCCURRED_AT + 2, "Second")

        val firstPage = repository.observeHistory(
            SOURCE,
            OperationHistoryFilter(
                sortOrder = OperationHistorySort.AMOUNT_ASC,
                limit = 2,
                offset = 0
            )
        ).first()
        val secondPage = repository.observeHistory(
            SOURCE,
            OperationHistoryFilter(
                sortOrder = OperationHistorySort.AMOUNT_ASC,
                limit = 2,
                offset = 2
            )
        ).first()

        assertEquals(2, firstPage.size)
        assertEquals(listOf(100L, 200L), firstPage.map { it.amountMinor })
        assertEquals(listOf(300L), secondPage.map { it.amountMinor })
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = id,
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = RECORDED_AT,
                updatedAt = RECORDED_AT
            )
        )
    }

    private companion object {
        const val SOURCE = "history-source"
        const val DESTINATION = "history-destination"
        const val OTHER = "history-other"
        const val OCCURRED_AT = 1_800_000_000_000L
        const val RECORDED_AT = 1_800_000_100_000L
    }
}
