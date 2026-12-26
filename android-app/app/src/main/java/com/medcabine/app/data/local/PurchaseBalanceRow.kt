package com.medcabine.app.data.local

/** Read-only projection for an unpaid purchase and its allocated payments. */
data class PurchaseBalanceRow(
    val purchaseOperationId: String,
    val purchaseAmountMinor: Long,
    val paidAmountMinor: Long,
    val occurredAt: Long,
    val supplierName: String?,
    val note: String?
) {
    val outstandingAmountMinor: Long
        get() = Math.subtractExact(purchaseAmountMinor, paidAmountMinor)
}
