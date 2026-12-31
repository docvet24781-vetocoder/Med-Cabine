package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MonthlyFinancialTotals
import com.medcabine.app.data.local.OperationDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

data class DashboardMonth(
    val month: YearMonth,
    val purchaseAmountMinor: Long,
    val expenseAmountMinor: Long,
    val incomeAmountMinor: Long,
    val paymentAmountMinor: Long,
    val saleAmountMinor: Long,
    val outgoingTransferAmountMinor: Long,
    val incomingTransferAmountMinor: Long
)

data class DashboardSnapshot(
    val months: List<DashboardMonth>,
    val outstandingPurchaseBalanceMinor: Long
) {
    val currentMonth: DashboardMonth
        get() = months.last()
}

class DashboardRepository(
    private val operationDao: OperationDao,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val operationGate: DatabaseOperationGate = DatabaseOperationGate(1L)
) {
    fun observeDashboard(
        workspaceId: String,
        monthCount: Int = DEFAULT_MONTH_COUNT,
        now: Long = System.currentTimeMillis()
    ): Flow<DashboardSnapshot> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(monthCount in MIN_MONTH_COUNT..MAX_MONTH_COUNT) { "Month count must be between 3 and 24." }

        val currentMonth = YearMonth.from(Instant.ofEpochMilli(now).atZone(zoneId).toLocalDate())
        val firstMonth = currentMonth.minusMonths((monthCount - 1).toLong())
        val fromInclusive = firstMonth.atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val toExclusive = currentMonth.plusMonths(1).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

        return operationGate.observe(combine(
            operationDao.observeMonthlyFinancialTotals(workspaceId, fromInclusive, toExclusive),
            operationDao.observeOutstandingPurchaseBalance(workspaceId)
        ) { totals, outstanding ->
            val byMonth = totals.associateBy { YearMonth.parse(it.monthKey) }
            val months = (0 until monthCount).map { index ->
                val month = firstMonth.plusMonths(index.toLong())
                byMonth[month].toDashboardMonth(month)
            }
            DashboardSnapshot(months, outstanding)
        })
    }

    private fun MonthlyFinancialTotals?.toDashboardMonth(month: YearMonth) = DashboardMonth(
        month = month,
        purchaseAmountMinor = this?.purchaseAmountMinor ?: 0L,
        expenseAmountMinor = this?.expenseAmountMinor ?: 0L,
        incomeAmountMinor = this?.incomeAmountMinor ?: 0L,
        paymentAmountMinor = this?.paymentAmountMinor ?: 0L,
        saleAmountMinor = this?.saleAmountMinor ?: 0L,
        outgoingTransferAmountMinor = this?.outgoingTransferAmountMinor ?: 0L,
        incomingTransferAmountMinor = this?.incomingTransferAmountMinor ?: 0L
    )

    companion object {
        const val DEFAULT_MONTH_COUNT = 6
        const val MIN_MONTH_COUNT = 3
        const val MAX_MONTH_COUNT = 24
    }
}