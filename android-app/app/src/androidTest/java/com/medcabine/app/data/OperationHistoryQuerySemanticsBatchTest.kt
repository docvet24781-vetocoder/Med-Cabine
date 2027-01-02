package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationHistoryQuerySemanticsBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = OperationRepository(
        database, database.operationDao(), database.productDao()
    )

    @After
    fun closeDatabase() = database.close()

    @Test
    fun searchMatchesSupplierNameWithoutCaseSensitivity() = runBlocking {
        seedWorkspace()
        insert("supplier-match", supplierName = "HIKMA PHARMA")
        insert("other-supplier", supplierName = "Local Market")

        val rows = repository.observeHistory(
            WORKSPACE, OperationHistoryFilter(search = "hikma")
        ).first()

        assertEquals(listOf("supplier-match"), rows.map { it.id })
    }

    @Test
    fun whitespaceOnlySearchBehavesAsUnfilteredHistory() = runBlocking {
        seedWorkspace()
        insert("first", note = "First operation")
        insert("second", note = "Second operation")

        val rows = repository.observeHistory(
            WORKSPACE, OperationHistoryFilter(search = "   ")
        ).first()

        assertEquals(2, rows.size)
    }

    @Test
    fun fromInclusiveIncludesOperationAtExactStartBoundary() = runBlocking {
        seedWorkspace()
        insert("at-start", occurredAt = START)
        insert("before-start", occurredAt = START - 1)

        val rows = repository.observeHistory(
            WORKSPACE, OperationHistoryFilter(fromInclusive = START)
        ).first()

        assertEquals(listOf("at-start"), rows.map { it.id })
    }

    @Test
    fun toExclusiveExcludesOperationAtExactEndBoundary() = runBlocking {
        seedWorkspace()
        insert("before-end", occurredAt = END - 1)
        insert("at-end", occurredAt = END)

        val rows = repository.observeHistory(
            WORKSPACE, OperationHistoryFilter(toExclusive = END)
        ).first()

        assertEquals(listOf("before-end"), rows.map { it.id })
    }

    @Test
    fun operationTypeFilterExcludesOtherOperationTypes() = runBlocking {
        seedWorkspace()
        insert("expense", type = OperationType.EXPENSE.name)
        insert("income", type = OperationType.INCOME.name)
        insert("purchase", type = OperationType.PURCHASE.name)

        val rows = repository.observeHistory(
            WORKSPACE, OperationHistoryFilter(operationType = OperationType.INCOME)
        ).first()

        assertEquals(listOf("income"), rows.map { it.id })
    }

    @Test
    fun defaultSortOrdersNewestOccurrenceFirst() = runBlocking {
        seedWorkspace()
        insert("older", occurredAt = START)
        insert("newer", occurredAt = START + 2)
        insert("middle", occurredAt = START + 1)

        val rows = repository.observeHistory(WORKSPACE, OperationHistoryFilter()).first()

        assertEquals(listOf("newer", "middle", "older"), rows.map { it.id })
    }

    @Test
    fun defaultSortUsesNewestCreationTimeWhenOccurrenceTimesMatch() = runBlocking {
        seedWorkspace()
        insert("created-first", occurredAt = START, createdAt = RECORDED_AT)
        insert("created-last", occurredAt = START, createdAt = RECORDED_AT + 2)
        insert("created-middle", occurredAt = START, createdAt = RECORDED_AT + 1)

        val rows = repository.observeHistory(WORKSPACE, OperationHistoryFilter()).first()

        assertEquals(
            listOf("created-last", "created-middle", "created-first"),
            rows.map { it.id }
        )
    }

    @Test
    fun amountAscendingSortOrdersExactMinorUnits() = runBlocking {
        seedWorkspace()
        insert("amount-900", amount = 900)
        insert("amount-100", amount = 100)
        insert("amount-500", amount = 500)

        val rows = repository.observeHistory(
            WORKSPACE, OperationHistoryFilter(sortOrder = OperationHistorySort.AMOUNT_ASC)
        ).first()

        assertEquals(listOf(100L, 500L, 900L), rows.map { it.amountMinor })
    }

    @Test
    fun amountDescendingSortOrdersExactMinorUnits() = runBlocking {
        seedWorkspace()
        insert("amount-100", amount = 100)
        insert("amount-900", amount = 900)
        insert("amount-500", amount = 500)

        val rows = repository.observeHistory(
            WORKSPACE, OperationHistoryFilter(sortOrder = OperationHistorySort.AMOUNT_DESC)
        ).first()

        assertEquals(listOf(900L, 500L, 100L), rows.map { it.amountMinor })
    }

    @Test
    fun equalStartAndEndRangeReturnsNoRows() = runBlocking {
        seedWorkspace()
        insert("at-boundary", occurredAt = START)

        val rows = repository.observeHistory(
            WORKSPACE,
            OperationHistoryFilter(fromInclusive = START, toExclusive = START)
        ).first()

        assertTrue(rows.isEmpty())
    }

    private suspend fun seedWorkspace() {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = WORKSPACE,
                name = WORKSPACE,
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = RECORDED_AT,
                updatedAt = RECORDED_AT
            )
        )
    }

    private suspend fun insert(
        id: String,
        type: String = OperationType.EXPENSE.name,
        amount: Long = 500L,
        occurredAt: Long = START,
        createdAt: Long = RECORDED_AT,
        note: String? = id,
        supplierName: String? = null
    ) {
        database.operationDao().insert(
            OperationEntity(
                id = id,
                workspaceId = WORKSPACE,
                operationType = type,
                amountMinor = amount,
                occurredAt = occurredAt,
                createdAt = createdAt,
                note = note,
                supplierName = supplierName
            )
        )
    }

    private companion object {
        const val WORKSPACE = "history-query-semantics"
        const val START = 1_800_000_000_000L
        const val END = START + 100L
        const val RECORDED_AT = 1_800_000_100_000L
    }
}
