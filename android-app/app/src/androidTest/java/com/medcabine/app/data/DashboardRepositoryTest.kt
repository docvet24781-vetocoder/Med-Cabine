package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.local.TransferEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    fun monthlyTotalsAreWorkspaceScopedAndExcludeOrphanTransfersAndVoidedRows() = runBlocking {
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
        assertEquals(0L, current.incomingTransferAmountMinor)
        assertEquals(0L, current.outgoingTransferAmountMinor)
        assertEquals(listOf(0L, 0L, 10_000L), result.months.map { it.purchaseAmountMinor })
        assertEquals(0L, result.months[0].incomeAmountMinor)
    }

    @Test
    fun incomingAndOutgoingTransfersAreSeparateFromIncome() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        recordTransfer(SOURCE, OTHER, 7_500L, date)
        val source = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first().currentMonth
        val destination = repository.observeDashboard(OTHER, monthCount = 3, now = date).first().currentMonth
        assertEquals(7_500L, source.outgoingTransferAmountMinor)
        assertEquals(0L, source.incomingTransferAmountMinor)
        assertEquals(0L, source.incomeAmountMinor)
        assertEquals(7_500L, destination.incomingTransferAmountMinor)
        assertEquals(0L, destination.outgoingTransferAmountMinor)
        assertEquals(0L, destination.incomeAmountMinor)
    }

    @Test
    fun monthlyTransferTotalsAggregateBothDirectionsAndRemainWorkspaceScoped() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        recordTransfer(SOURCE, OTHER, 1_000L, date)
        recordTransfer(SOURCE, OTHER, 2_500L, date + 1)
        recordTransfer(OTHER, SOURCE, 700L, date + 2)
        val source = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first().currentMonth
        val other = repository.observeDashboard(OTHER, monthCount = 3, now = date).first().currentMonth
        assertEquals(3_500L, source.outgoingTransferAmountMinor)
        assertEquals(700L, source.incomingTransferAmountMinor)
        assertEquals(3_500L, other.incomingTransferAmountMinor)
        assertEquals(700L, other.outgoingTransferAmountMinor)
    }

    @Test
    fun voidedTransferOperationsAreExcludedFromDashboardTransferTotals() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val transfer = recordTransfer(SOURCE, OTHER, 8_000L, date)
        database.operationDao().setVoided(SOURCE, transfer.first.id, true)
        database.operationDao().setVoided(OTHER, transfer.second.id, true)
        val source = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first().currentMonth
        val destination = repository.observeDashboard(OTHER, monthCount = 3, now = date).first().currentMonth
        assertEquals(0L, source.outgoingTransferAmountMinor)
        assertEquals(0L, destination.incomingTransferAmountMinor)
    }

    @Test
    fun monthlyTransferTotalsRespectDashboardMonthWindow() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val october = Instant.parse("2026-10-15T12:00:00Z").toEpochMilli()
        val november = Instant.parse("2026-11-15T12:00:00Z").toEpochMilli()
        val december = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        recordTransfer(SOURCE, OTHER, 900L, october)
        recordTransfer(SOURCE, OTHER, 1_100L, november)
        recordTransfer(SOURCE, OTHER, 1_300L, december)
        val source = repository.observeDashboard(SOURCE, monthCount = 3, now = december).first()
        val destination = repository.observeDashboard(OTHER, monthCount = 3, now = december).first()
        assertEquals(listOf(900L, 1_100L, 1_300L), source.months.map { it.outgoingTransferAmountMinor })
        assertEquals(listOf(900L, 1_100L, 1_300L), destination.months.map { it.incomingTransferAmountMinor })
    }

    @Test
    fun workspaceCanReceiveAndSendTransfersWithoutNettingTheDirections() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        recordTransfer(OTHER, SOURCE, 9_000L, date)
        recordTransfer(SOURCE, OTHER, 4_000L, date + 1)

        val snapshot = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(9_000L, snapshot.currentMonth.incomingTransferAmountMinor)
        assertEquals(4_000L, snapshot.currentMonth.outgoingTransferAmountMinor)
        assertEquals(0L, snapshot.currentMonth.incomeAmountMinor)
        assertEquals(0L, snapshot.currentMonth.expenseAmountMinor)
    }

    @Test
    fun transfersFromMultipleCounterpartiesAggregateOnlyForTheSelectedWorkspace() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        seedWorkspace(THIRD)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        recordTransfer(SOURCE, OTHER, 1_250L, date)
        recordTransfer(SOURCE, THIRD, 2_750L, date + 1)
        recordTransfer(OTHER, SOURCE, 500L, date + 2)
        recordTransfer(THIRD, OTHER, 8_000L, date + 3)

        val source = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first().currentMonth
        val other = repository.observeDashboard(OTHER, monthCount = 3, now = date).first().currentMonth
        assertEquals(4_000L, source.outgoingTransferAmountMinor)
        assertEquals(500L, source.incomingTransferAmountMinor)
        assertEquals(9_250L, other.incomingTransferAmountMinor)
        assertEquals(500L, other.outgoingTransferAmountMinor)
    }

    @Test
    fun transferTotalsRemainSeparateFromEveryOtherFinancialCategory() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        recordTransfer(SOURCE, OTHER, 6_500L, date)

        val current = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first().currentMonth
        assertEquals(0L, current.purchaseAmountMinor)
        assertEquals(0L, current.expenseAmountMinor)
        assertEquals(0L, current.incomeAmountMinor)
        assertEquals(0L, current.paymentAmountMinor)
        assertEquals(0L, current.saleAmountMinor)
        assertEquals(6_500L, current.outgoingTransferAmountMinor)
    }

    @Test
    fun addingTransferPublishesBothDirectionsToExistingDashboardCollectors() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val sourceUpdate = awaitTransferDashboardUpdate(
            workspaceId = SOURCE,
            date = date,
            expectedIncoming = 0L,
            expectedOutgoing = 3_300L
        ) { recordTransfer(SOURCE, OTHER, 3_300L, date) }
        val destination = repository.observeDashboard(OTHER, monthCount = 3, now = date).first().currentMonth
        assertEquals(3_300L, sourceUpdate.currentMonth.outgoingTransferAmountMinor)
        assertEquals(3_300L, destination.incomingTransferAmountMinor)
    }

    @Test
    fun voidingBothTransferSidesPublishesRemovalFromExistingDashboardCollector() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val transfer = recordTransfer(SOURCE, OTHER, 4_400L, date)
        val updated = awaitTransferDashboardUpdate(
            workspaceId = SOURCE,
            date = date,
            expectedIncoming = 0L,
            expectedOutgoing = 0L
        ) {
            database.operationDao().setVoided(SOURCE, transfer.first.id, true)
            database.operationDao().setVoided(OTHER, transfer.second.id, true)
        }
        assertEquals(0L, updated.currentMonth.outgoingTransferAmountMinor)
        val destination = repository.observeDashboard(OTHER, monthCount = 3, now = date).first().currentMonth
        assertEquals(0L, destination.incomingTransferAmountMinor)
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

    @Test
    fun dashboardRejectsBlankWorkspaceId() {
        assertTrue(runCatching { repository.observeDashboard("   ") }.isFailure)
    }

    @Test
    fun dashboardRejectsMonthCountBelowMinimum() {
        assertTrue(runCatching { repository.observeDashboard(SOURCE, monthCount = 2) }.isFailure)
    }

    @Test
    fun dashboardRejectsMonthCountAboveMaximum() {
        assertTrue(runCatching { repository.observeDashboard(SOURCE, monthCount = 25) }.isFailure)
    }

    @Test
    fun dashboardAcceptsMinimumThreeMonthWindow() = runBlocking {
        seedWorkspace(SOURCE)
        val result = repository.observeDashboard(
            SOURCE, monthCount = DashboardRepository.MIN_MONTH_COUNT,
            now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        ).first()
        assertEquals(3, result.months.size)
        assertEquals(listOf("2026-10", "2026-11", "2026-12"), result.months.map { it.month.toString() })
    }

    @Test
    fun dashboardAcceptsMaximumTwentyFourMonthWindowInChronologicalOrder() = runBlocking {
        seedWorkspace(SOURCE)
        val result = repository.observeDashboard(
            SOURCE, monthCount = DashboardRepository.MAX_MONTH_COUNT,
            now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        ).first()
        assertEquals(24, result.months.size)
        assertEquals("2025-01", result.months.first().month.toString())
        assertEquals("2026-12", result.months.last().month.toString())
        assertTrue(result.months.zipWithNext().all { (a, b) -> a.month < b.month })
    }

    @Test
    fun monthlyTotalsExcludeOperationAtExclusiveNextMonthBoundary() = runBlocking {
        seedWorkspace(SOURCE)
        val decemberEnd = Instant.parse("2026-12-31T23:59:59Z").toEpochMilli()
        val januaryStart = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()
        insert(SOURCE, "INCOME", 1_000, decemberEnd)
        insert(SOURCE, "INCOME", 9_000, januaryStart)

        val result = repository.observeDashboard(
            SOURCE, monthCount = 3,
            now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        ).first()
        assertEquals(listOf(0L, 0L, 1_000L), result.months.map { it.incomeAmountMinor })
    }

    @Test
    fun monthlyTotalsExcludeOperationsAfterTheDashboardCurrentMonth() = runBlocking {
        seedWorkspace(SOURCE)
        val december = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val january = Instant.parse("2027-01-10T12:00:00Z").toEpochMilli()
        insert(SOURCE, "SALE", 2_000, december)
        insert(SOURCE, "SALE", 8_000, january)

        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = december).first()
        assertEquals(2_000L, result.currentMonth.saleAmountMinor)
    }

    @Test
    fun dashboardPublishesNewMonthlyOperationToExistingCollector() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val updated = awaitDashboardUpdate(date, expectedExpenseAmountMinor = 4_500) {
            insert(SOURCE, "EXPENSE", 4_500, date)
        }
        assertEquals(4_500L, updated.currentMonth.expenseAmountMinor)
    }

    @Test
    fun dashboardPublishesVoidedOperationRemovalToExistingCollector() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val expense = insert(SOURCE, "EXPENSE", 4_500, date)
        val updated = awaitDashboardUpdate(date, expectedExpenseAmountMinor = 0) {
            database.operationDao().setVoided(SOURCE, expense.id, true)
        }
        assertEquals(0L, updated.currentMonth.expenseAmountMinor)
    }

    @Test
    fun outstandingBalanceSumsRemainingAmountsAcrossMultiplePartiallyPaidPurchases() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val firstPurchase = insert(SOURCE, "PURCHASE", 10_000, date)
        val secondPurchase = insert(SOURCE, "PURCHASE", 8_000, date + 1)
        val payment = insert(SOURCE, "PAYMENT", 4_000, date + 2)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, payment.id, firstPurchase.id, 2_500L)
        )
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, payment.id, secondPurchase.id, 1_500L)
        )

        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(14_000L, result.outstandingPurchaseBalanceMinor)
    }

    @Test
    fun outstandingBalanceIgnoresVoidedPurchases() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        insert(SOURCE, "PURCHASE", 10_000, date, voided = true)
        insert(SOURCE, "PURCHASE", 3_000, date + 1)

        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(3_000L, result.outstandingPurchaseBalanceMinor)
    }


    @Test
    // Regression batch: month-window and allocation isolation boundaries.
    fun emptyWorkspaceDashboardReturnsZeroTotalsForEveryMonth() = runBlocking {
        seedWorkspace(SOURCE)
        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = NOW).first()
        assertEquals(3, result.months.size)
        assertTrue(result.months.all {
            it.purchaseAmountMinor == 0L && it.expenseAmountMinor == 0L &&
                it.incomeAmountMinor == 0L && it.paymentAmountMinor == 0L &&
                it.saleAmountMinor == 0L && it.incomingTransferAmountMinor == 0L &&
                it.outgoingTransferAmountMinor == 0L
        })
        assertEquals(0L, result.outstandingPurchaseBalanceMinor)
    }

    @Test
    fun defaultDashboardWindowContainsSixChronologicalMonths() = runBlocking {
        seedWorkspace(SOURCE)
        val result = repository.observeDashboard(
            SOURCE, now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        ).first()
        assertEquals(6, result.months.size)
        assertEquals("2026-07", result.months.first().month.toString())
        assertEquals("2026-12", result.months.last().month.toString())
        assertTrue(result.months.zipWithNext().all { (a, b) -> a.month < b.month })
    }

    @Test
    fun leapYearFebruaryOperationIsIncludedInFebruaryTotals() = runBlocking {
        seedWorkspace(SOURCE)
        val february29 = Instant.parse("2024-02-29T12:00:00Z").toEpochMilli()
        val march1 = Instant.parse("2024-03-01T00:00:00Z").toEpochMilli()
        insert(SOURCE, "INCOME", 2_900, february29)
        insert(SOURCE, "INCOME", 3_100, march1)
        val result = repository.observeDashboard(
            SOURCE, monthCount = 3,
            now = Instant.parse("2024-03-15T12:00:00Z").toEpochMilli()
        ).first()
        assertEquals(listOf("2024-01", "2024-02", "2024-03"), result.months.map { it.month.toString() })
        assertEquals(2_900L, result.months[1].incomeAmountMinor)
        assertEquals(3_100L, result.months[2].incomeAmountMinor)
    }

    @Test
    fun firstInstantOfDashboardWindowIsIncluded() = runBlocking {
        seedWorkspace(SOURCE)
        val fromInclusive = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli()
        insert(SOURCE, "SALE", 1_111, fromInclusive)
        val result = repository.observeDashboard(
            SOURCE, monthCount = 3,
            now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        ).first()
        assertEquals(1_111L, result.months.first().saleAmountMinor)
    }

    @Test
    fun instantImmediatelyBeforeDashboardWindowIsExcluded() = runBlocking {
        seedWorkspace(SOURCE)
        val beforeWindow = Instant.parse("2026-09-30T23:59:59.999Z").toEpochMilli()
        val firstInstant = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli()
        insert(SOURCE, "SALE", 9_999, beforeWindow)
        insert(SOURCE, "SALE", 1_000, firstInstant)
        val result = repository.observeDashboard(
            SOURCE, monthCount = 3,
            now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        ).first()
        assertEquals(1_000L, result.months.first().saleAmountMinor)
    }

    @Test
    fun outstandingBalanceIgnoresAllocationFromNonPaymentOperation() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val purchase = insert(SOURCE, "PURCHASE", 10_000, date)
        val expense = insert(SOURCE, "EXPENSE", 4_000, date + 1)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, expense.id, purchase.id, 4_000L)
        )
        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(10_000L, result.outstandingPurchaseBalanceMinor)
    }

    @Test
    fun outstandingBalanceIgnoresAllocationsForVoidedPurchases() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val voidedPurchase = insert(SOURCE, "PURCHASE", 10_000, date, voided = true)
        val payment = insert(SOURCE, "PAYMENT", 8_000, date + 1)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, payment.id, voidedPurchase.id, 8_000L)
        )
        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(0L, result.outstandingPurchaseBalanceMinor)
    }

    @Test
    fun outstandingBalanceCombinesMultipleActivePaymentAllocations() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val purchase = insert(SOURCE, "PURCHASE", 10_000, date)
        val firstPayment = insert(SOURCE, "PAYMENT", 2_000, date + 1)
        val secondPayment = insert(SOURCE, "PAYMENT", 3_000, date + 2)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, firstPayment.id, purchase.id, 2_000L)
        )
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, secondPayment.id, purchase.id, 3_000L)
        )
        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(5_000L, result.outstandingPurchaseBalanceMinor)
    }

    @Test
    fun fullyAllocatedPurchaseContributesZeroOutstandingBalance() = runBlocking {
        seedWorkspace(SOURCE)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val purchase = insert(SOURCE, "PURCHASE", 7_500, date)
        val payment = insert(SOURCE, "PAYMENT", 7_500, date + 1)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(UUID.randomUUID().toString(), SOURCE, payment.id, purchase.id, 7_500L)
        )
        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(0L, result.outstandingPurchaseBalanceMinor)
    }

    @Test
    fun dashboardDoesNotMixFinancialTotalsFromAnotherWorkspaceWithSameMonth() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(OTHER)
        val date = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        insert(SOURCE, "PURCHASE", 1_000, date)
        insert(OTHER, "PURCHASE", 99_000, date)
        insert(OTHER, "EXPENSE", 88_000, date)
        val result = repository.observeDashboard(SOURCE, monthCount = 3, now = date).first()
        assertEquals(1_000L, result.currentMonth.purchaseAmountMinor)
        assertEquals(0L, result.currentMonth.expenseAmountMinor)
    }

    private suspend fun awaitTransferDashboardUpdate(
        workspaceId: String,
        date: Long,
        expectedIncoming: Long,
        expectedOutgoing: Long,
        update: suspend () -> Unit
    ): DashboardSnapshot {
        val updates = Channel<DashboardSnapshot>(Channel.UNLIMITED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val collector = scope.launch {
            repository.observeDashboard(workspaceId, monthCount = 3, now = date).collect {
                updates.send(it)
            }
        }
        try {
            withTimeout(10_000) { updates.receive() }
            update()
            return withTimeout(10_000) {
                updates.receiveAsFlow().first {
                    it.currentMonth.incomingTransferAmountMinor == expectedIncoming &&
                        it.currentMonth.outgoingTransferAmountMinor == expectedOutgoing
                }
            }
        } finally {
            collector.cancelAndJoin()
            scope.cancel()
            updates.close()
        }
    }

    private suspend fun awaitDashboardUpdate(
        date: Long,
        expectedExpenseAmountMinor: Long,
        update: suspend () -> Unit
    ): DashboardSnapshot {
        val updates = Channel<DashboardSnapshot>(Channel.UNLIMITED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val collector = scope.launch {
            repository.observeDashboard(SOURCE, monthCount = 3, now = date).collect {
                updates.send(it)
            }
        }
        try {
            withTimeout(10_000) { updates.receive() }
            update()
            return withTimeout(10_000) {
                updates.receiveAsFlow().first {
                    it.currentMonth.expenseAmountMinor == expectedExpenseAmountMinor
                }
            }
        } finally {
            collector.cancelAndJoin()
            scope.cancel()
            updates.close()
        }
    }

    private suspend fun recordTransfer(sourceWorkspaceId: String, destinationWorkspaceId: String, amountMinor: Long, occurredAt: Long): Pair<OperationEntity, OperationEntity> {
        val sourceOperation = insert(sourceWorkspaceId, "TRANSFER", amountMinor, occurredAt)
        val destinationOperation = insert(destinationWorkspaceId, "TRANSFER", amountMinor, occurredAt)
        database.operationDao().insertTransfer(
            TransferEntity(
                id = UUID.randomUUID().toString(),
                sourceWorkspaceId = sourceWorkspaceId,
                destinationWorkspaceId = destinationWorkspaceId,
                sourceOperationId = sourceOperation.id,
                destinationOperationId = destinationOperation.id,
                amountMinor = amountMinor,
                occurredAt = occurredAt,
                createdAt = occurredAt + 1,
                note = null
            )
        )
        return sourceOperation to destinationOperation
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
        const val THIRD = "dashboard-third"
        const val NOW = 1_800_000_000_000L
    }
}