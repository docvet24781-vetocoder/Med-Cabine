package com.medcabine.app.data.local

data class OperationHistoryRow(
    val id: String,
    val workspaceId: String,
    val operationType: String,
    val amountMinor: Long,
    val occurredAt: Long,
    val createdAt: Long,
    val note: String?,
    val isVoided: Boolean,
    val supplierName: String?,
    val transferId: String?,
    val transferDirection: String?,
    val counterpartyWorkspaceName: String?
)
