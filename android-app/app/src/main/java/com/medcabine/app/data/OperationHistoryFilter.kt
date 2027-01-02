package com.medcabine.app.data

data class OperationHistoryFilter(
    val operationType: OperationType? = null,
    val search: String = "",
    val fromInclusive: Long? = null,
    val toExclusive: Long? = null,
    val sortOrder: OperationHistorySort = OperationHistorySort.DATE_DESC,
    val limit: Int = 50,
    val offset: Int = 0
)

enum class OperationHistorySort {
    DATE_DESC,
    DATE_ASC,
    AMOUNT_DESC,
    AMOUNT_ASC
}
