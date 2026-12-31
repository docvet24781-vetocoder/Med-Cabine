package com.medcabine.app.data.local

data class MonthlyFinancialTotals(
    val monthKey: String,
    val purchaseAmountMinor: Long,
    val expenseAmountMinor: Long,
    val incomeAmountMinor: Long,
    val paymentAmountMinor: Long,
    val saleAmountMinor: Long,
    val outgoingTransferAmountMinor: Long,
    val incomingTransferAmountMinor: Long
)