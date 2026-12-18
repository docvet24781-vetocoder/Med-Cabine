package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DashboardRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
    private val repository = DashboardRepository(database.operationDao(), ZoneOffset.UTC)

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun monthlyTotalsAreWorkspaceScopedAndExcludeTransfersAndVoidedRows() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val december = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        insert(SOURCE, "PURCHASE", 10_000, december)
        insert(SOURCE, "EXPENSE", 2_000, december)
        insert(SOURCE, "INCOME", 18_000, december)
        insert(SOURCE, "PAYMENT", 4_000, december)
        insert(SOURCE, "SALE", 12_000, december)
        insert(SOURCE, "SALE", 8_000, december, voided = true)
        insert(SOURCE, "TRANSFER", 99_000, december)
        insert(SOURCE, "EXPENSE", 7_000, december, voided = true)
        insert(OTHER, "INCOME", 50_000, december)

        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = december).first()
        val current = result.currentMonth
        assertEquals(10_000L, current.purchaseAmountMinor)
        assertEquals(2_000L, current.expenseAmountMinor)
        assertEquals(18_000L, current.incomeAmountMinor)
        assertEquals(4_000L, current.paymentAmountMinor)
        assertEquals(12_000L, current.saleAmountMinor)
        assertEquals(listOf(0L, 0L, 10_000L), result.months.map { it.purchaseAmountMinor })
        assertEquals(0L, result.months[0].incomeAmountMinor)
    }

    @Test
    fun outstandingBalanceSubtractsOnlyValidPaymentsAllocatedToWorkspacePurchases() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val purchase = insert(SOURCE, "PURCHASE", 10_000, date)
        val validPayment = insert(SOURCE, "PAYMENT", 3_000, date + 1)
        val voidedPayment = insert(SOURCE, "PAYMENT", 2_000, date + 2, voided = true)
        insert(OTHER, "PURCHASE", 50_000, date)
        insert(OTHER, "PAYMENT", 40_000, date + 1)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, validPayment.id, purchase.id, 3_000L)
        )
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, voidedPayment.id, purchase.id, 2_000L)
        )

        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(7_000L, result.outstandingPurchaseBalanceMinor)
    }

    @Test
    fun dashboardFillsEmptyMonthsAndUsesLocalMonthBoundaries() = runBlocking {
        seedWorkspace(SOURCE)
        val beforeNovember = Instant.parse("2026-10-31T23:59:59Z").toEpochMilli()
        val novemberStart = Instant.parse("2026-11-01T00:00:00Z").toEpochMilli()
        val december = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        insert(SOURCE, "INCOME", 1_000, beforeNovember)
        insert(SOURCE, "INCOME", 2_000, novemberStart)
        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = december).first()

        assertEquals(listOf("2026-10", "2026-11", "2026-12"), result.months.map { it.month.toString() })
        assertEquals(listOf(1_000L, 2_000L, 0L), result.months.map { it.incomeAmountMinor })
        assertTrue(result.months.all { it.purchaseAmountMinor == 0L })
    }

    private suspend fun insert(
        workspaceId: String,
        type: String,
        amount: Long,
        occurredAt: Long,
        voided: Boolean = false
    ): OperationEntity {
        val operation = OperationEntity(
            id = UUID.randomUUID().toString(),
            workspaceId = workspaceId,
            operationType = type,
            amountMinor = amount,
            occurredAt = occurredAt,
            createdAt = occurredAt + 1,
            note = null,
            isVoided = voided
        )
        database.operationDao().insert(operation)
        return operation
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = id,
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = NOW,
                updatedAt = NOW
            )
        )
    }

    private companion object {
        const val SOURCE = "dashboard-source"
        const val OTHER = "dashboard-other"
        const val NOW = 1_800_000_000_000L
    }
}