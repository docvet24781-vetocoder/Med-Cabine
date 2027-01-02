package com.medcabine.app.ui

import com.medcabine.app.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.MoneyAmount
import com.medcabine.app.data.OperationHistoryFilter
import com.medcabine.app.data.OperationHistorySort
import com.medcabine.app.data.OperationType
import com.medcabine.app.data.local.OperationHistoryRow
import com.medcabine.app.data.local.PaymentAllocationDetailRow
import com.medcabine.app.data.local.PurchaseLineDetailRow
import com.medcabine.app.data.local.SaleLineDetailRow
import com.medcabine.app.data.local.WorkspaceEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val HISTORY_PAGE_SIZE = 50
private const val DAY_MILLIS = 86_400_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OperationHistoryScreen(
    workspace: WorkspaceEntity,
    viewModel: OperationHistoryViewModel,
    onBack: () -> Unit,
    onEditSale: (String) -> Unit = {}
) {
    var selectedType by rememberSaveable(workspace.id) { mutableStateOf<OperationType?>(null) }
    var search by rememberSaveable(workspace.id) { mutableStateOf("") }
    var sort by rememberSaveable(workspace.id) { mutableStateOf(OperationHistorySort.DATE_DESC) }
    var fromDate by rememberSaveable(workspace.id) { mutableStateOf<Long?>(null) }
    var toDate by rememberSaveable(workspace.id) { mutableStateOf<Long?>(null) }
    var offset by rememberSaveable(workspace.id) { mutableStateOf(0) }
    var datePickerFor by remember { mutableStateOf<String?>(null) }
    var selectedOperation by remember { mutableStateOf<OperationHistoryRow?>(null) }
    var editingOperation by remember { mutableStateOf<OperationHistoryRow?>(null) }
    var pendingVoidOperation by remember { mutableStateOf<OperationHistoryRow?>(null) }
    var editAmount by rememberSaveable { mutableStateOf("") }
    var editNote by rememberSaveable { mutableStateOf("") }
    var editValidationError by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf(false) }
    var paymentAllocationDetails by remember { mutableStateOf<List<PaymentAllocationDetailRow>>(emptyList()) }
    var purchaseLineDetails by remember { mutableStateOf<List<PurchaseLineDetailRow>>(emptyList()) }
    var saleLineDetails by remember { mutableStateOf<List<SaleLineDetailRow>>(emptyList()) }
    var operationDetailsLoading by remember { mutableStateOf(false) }

    LaunchedEffect(selectedOperation?.id, workspace.id) {
        val operation = selectedOperation
        paymentAllocationDetails = emptyList()
        purchaseLineDetails = emptyList()
        saleLineDetails = emptyList()
        operationDetailsLoading = operation != null && operation.operationType in setOf(
            OperationType.PAYMENT.name, OperationType.PURCHASE.name, OperationType.SALE.name
        )
        if (operation != null) {
            try {
                when (operation.operationType) {
                    OperationType.PAYMENT.name ->
                        paymentAllocationDetails = viewModel.loadPaymentAllocationDetails(workspace.id, operation.id)
                    OperationType.PURCHASE.name ->
                        purchaseLineDetails = viewModel.loadPurchaseLineDetails(workspace.id, operation.id)
                    OperationType.SALE.name ->
                        saleLineDetails = viewModel.loadSaleLineDetails(workspace.id, operation.id)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                actionError = true
            } finally {
                operationDetailsLoading = false
            }
        }
    }

    val invalidDateRange = fromDate != null && toDate != null && toDate!! < fromDate!!
    val filter = remember(selectedType, search, sort, fromDate, toDate, offset) {
        OperationHistoryFilter(
            operationType = selectedType,
            search = search,
            fromInclusive = fromDate,
            toExclusive = toDate?.plus(DAY_MILLIS),
            sortOrder = sort,
            limit = HISTORY_PAGE_SIZE,
            offset = offset
        )
    }
    val rows by remember(workspace.id, filter) {
        viewModel.observeHistory(workspace.id, filter)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    Scaffold(
        topBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                Text(stringResource(R.string.operation_history_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(workspace.name + " · " + workspace.currencyCode, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("operation-history-list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it.take(100); offset = 0 },
                    modifier = Modifier.fillMaxWidth().testTag("history-search-field"),
                    label = { Text(stringResource(R.string.history_search_hint)) },
                    singleLine = true
                )
            }
            item {
                Text(stringResource(R.string.type), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(modifier = Modifier.testTag("history-filter-all"), selected = selectedType == null, onClick = { selectedType = null; offset = 0 }, label = { Text(stringResource(R.string.all_types)) })
                    FilterChip(modifier = Modifier.testTag("history-filter-purchases"), selected = selectedType == OperationType.PURCHASE, onClick = { selectedType = OperationType.PURCHASE; offset = 0 }, label = { Text(stringResource(R.string.purchases)) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(modifier = Modifier.testTag("history-filter-expenses"), selected = selectedType == OperationType.EXPENSE, onClick = { selectedType = OperationType.EXPENSE; offset = 0 }, label = { Text(stringResource(R.string.expenses)) })
                    FilterChip(modifier = Modifier.testTag("history-filter-income"), selected = selectedType == OperationType.INCOME, onClick = { selectedType = OperationType.INCOME; offset = 0 }, label = { Text(stringResource(R.string.income)) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(modifier = Modifier.testTag("history-filter-payments"), selected = selectedType == OperationType.PAYMENT, onClick = { selectedType = OperationType.PAYMENT; offset = 0 }, label = { Text(stringResource(R.string.payments_label)) })
                    FilterChip(modifier = Modifier.testTag("history-filter-transfers"), selected = selectedType == OperationType.TRANSFER, onClick = { selectedType = OperationType.TRANSFER; offset = 0 }, label = { Text(stringResource(R.string.transfers)) })
                    FilterChip(modifier = Modifier.testTag("history-filter-sales"), selected = selectedType == OperationType.SALE, onClick = { selectedType = OperationType.SALE; offset = 0 }, label = { Text(stringResource(R.string.sale_title)) })
                }
            }
            item {
                Text(stringResource(R.string.period), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { datePickerFor = "from" }) { Text(fromDate?.let { stringResource(R.string.date_from, historyDate(it)) } ?: stringResource(R.string.start_date)) }
                    OutlinedButton(onClick = { datePickerFor = "to" }) { Text(toDate?.let { stringResource(R.string.date_to, historyDate(it)) } ?: stringResource(R.string.end_date)) }
                    TextButton(onClick = { fromDate = null; toDate = null; offset = 0 }) { Text(stringResource(R.string.clear)) }
                }
                if (invalidDateRange) Text(stringResource(R.string.invalid_date_range), color = MaterialTheme.colorScheme.error)
            }
            item {
                Text(stringResource(R.string.sort), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = sort == OperationHistorySort.DATE_DESC, onClick = { sort = OperationHistorySort.DATE_DESC; offset = 0 }, label = { Text(stringResource(R.string.newest_first)) })
                    FilterChip(selected = sort == OperationHistorySort.DATE_ASC, onClick = { sort = OperationHistorySort.DATE_ASC; offset = 0 }, label = { Text(stringResource(R.string.oldest_first)) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = sort == OperationHistorySort.AMOUNT_DESC, onClick = { sort = OperationHistorySort.AMOUNT_DESC; offset = 0 }, label = { Text(stringResource(R.string.amount_descending)) })
                    FilterChip(selected = sort == OperationHistorySort.AMOUNT_ASC, onClick = { sort = OperationHistorySort.AMOUNT_ASC; offset = 0 }, label = { Text(stringResource(R.string.amount_ascending)) })
                }
            }
            if (invalidDateRange) {
                item { Text(stringResource(R.string.correct_period_to_view), color = MaterialTheme.colorScheme.error) }
            } else if (rows.isEmpty()) {
                item {
                    Card(modifier = Modifier.testTag("history-empty-state"), shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp)) {
                            Text(stringResource(R.string.no_operations_found), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.change_search_or_filters), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                items(rows, key = { it.id }) { operation ->
                    OperationHistoryCard(operation, workspace.currencyCode) { selectedOperation = operation }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton(onClick = { offset = (offset - HISTORY_PAGE_SIZE).coerceAtLeast(0) }, enabled = offset > 0) {
                        Text(stringResource(R.string.previous))
                    }
                    Text(stringResource(R.string.page_number, offset / HISTORY_PAGE_SIZE + 1), modifier = Modifier.padding(top = 12.dp))
                    Button(onClick = { offset += HISTORY_PAGE_SIZE }, enabled = rows.size == HISTORY_PAGE_SIZE && !invalidDateRange) {
                        Text(stringResource(R.string.next))
                    }
                }
            }
        }
    }

    selectedOperation?.let { operation ->
        AlertDialog(
            onDismissRequest = { selectedOperation = null },
            title = { Text(stringResource(R.string.operation_details_title)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(stringResource(R.string.operation_reference, operation.id), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.date) + ": " + historyDate(operation.occurredAt))
                    Text(stringResource(R.string.operation_recorded_on, historyDate(operation.createdAt)))
                    Text(stringResource(R.string.amount_currency, workspace.currencyCode) + ": " + MoneyAmount.formatMinorUnits(operation.amountMinor))
                    Text(stringResource(if (operation.isVoided) R.string.operation_voided_status else R.string.operation_active_status),
                        color = if (operation.isVoided) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold)
                    operation.supplierName?.takeIf(String::isNotBlank)?.let { Text(stringResource(R.string.supplier_value, it)) }
                    if (operationDetailsLoading) {
                        Text(stringResource(R.string.payment_allocation_loading))
                    } else when (operation.operationType) {
                        OperationType.PURCHASE.name -> {
                            Text(stringResource(R.string.operation_items), fontWeight = FontWeight.SemiBold)
                            purchaseLineDetails.forEachIndexed { index, line ->
                                HistoryLineDetail(index, line.productName, line.quantityMilli, line.unit,
                                    line.unitPriceMinor, line.lineTotalMinor, workspace.currencyCode)
                            }
                        }
                        OperationType.SALE.name -> {
                            Text(stringResource(R.string.operation_items), fontWeight = FontWeight.SemiBold)
                            saleLineDetails.forEachIndexed { index, line ->
                                HistoryLineDetail(index, line.productName, line.quantityMilli, line.unit,
                                    line.unitPriceMinor, line.lineTotalMinor, workspace.currencyCode)
                            }
                        }
                        OperationType.PAYMENT.name -> {
                            Text(stringResource(R.string.payment) + " — " + stringResource(R.string.purchase), fontWeight = FontWeight.SemiBold)
                            paymentAllocationDetails.forEachIndexed { index, allocation ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        stringResource(R.string.purchase) + " " + (index + 1) +
                                            " · " + historyDate(allocation.occurredAt),
                                        fontWeight = FontWeight.Medium
                                    )
                                    allocation.supplierName?.takeIf(String::isNotBlank)?.let {
                                        Text(stringResource(R.string.supplier_value, it), style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (allocation.purchaseIsVoided) {
                                        Text(stringResource(R.string.operation_voided_status), color = MaterialTheme.colorScheme.error)
                                    }
                                    Text(
                                        stringResource(R.string.amount_currency, workspace.currencyCode) + ": " +
                                            MoneyAmount.formatMinorUnits(allocation.allocatedAmountMinor) +
                                            " / " + MoneyAmount.formatMinorUnits(allocation.purchaseAmountMinor),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                    operation.counterpartyWorkspaceName?.let { Text(stringResource(R.string.related_workspace_value, it)) }
                    operation.note?.takeIf(String::isNotBlank)?.let { Text(stringResource(R.string.operation_note_value, it)) }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!operation.isVoided) {
                        if (operation.operationType == OperationType.SALE.name) {
                            TextButton(
                                modifier = Modifier.testTag("history-edit-sale-${operation.id}"),
                                onClick = {
                                    selectedOperation = null
                                    onEditSale(operation.id)
                                }
                            ) { Text(stringResource(R.string.operation_edit)) }
                        }
                        if (operation.operationType == OperationType.EXPENSE.name ||
                            operation.operationType == OperationType.INCOME.name ||
                            operation.operationType == OperationType.PAYMENT.name ||
                            operation.operationType == OperationType.TRANSFER.name) {
                            TextButton(onClick = {
                                editAmount = MoneyAmount.formatMinorUnits(operation.amountMinor)
                                editNote = operation.note.orEmpty()
                                editValidationError = false
                                editingOperation = operation
                                selectedOperation = null
                            }) { Text(stringResource(R.string.operation_edit)) }
                        }
                        if (operation.operationType == OperationType.PURCHASE.name ||
                            operation.operationType == OperationType.SALE.name ||
                            operation.operationType == OperationType.EXPENSE.name ||
                            operation.operationType == OperationType.INCOME.name ||
                            operation.operationType == OperationType.PAYMENT.name ||
                            operation.operationType == OperationType.TRANSFER.name) {
                            TextButton(onClick = {
                                pendingVoidOperation = operation
                                selectedOperation = null
                            }) { Text(stringResource(R.string.operation_void)) }
                        }
                    }
                    TextButton(onClick = { selectedOperation = null }) { Text(stringResource(R.string.close)) }
                }
            }
        )
    }

    editingOperation?.let { operation ->
        AlertDialog(
            onDismissRequest = { editingOperation = null },
            title = { Text(stringResource(R.string.operation_edit_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = editAmount,
                        onValueChange = {
                            editAmount = it.take(24)
                            editValidationError = false
                        },
                        label = { Text(stringResource(R.string.operation_amount) + " (" + workspace.currencyCode + ")") },
                        isError = editValidationError,
                        supportingText = {
                            if (editValidationError) {
                                Text(
                                    stringResource(R.string.operation_amount_invalid),
                                    modifier = Modifier.testTag("operation-edit-amount-error")
                                )
                            }
                        },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = editNote,
                        onValueChange = { editNote = it.take(2_000) },
                        label = { Text(stringResource(R.string.note_optional)) },
                        minLines = 2
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val amountMinor = runCatching { MoneyAmount.parseMinorUnits(editAmount) }.getOrNull()
                    if (amountMinor == null || amountMinor <= 0L) {
                        editValidationError = true
                    } else {
                        editValidationError = false
                        val onSaved: (Result<Unit>) -> Unit = { result ->
                            if (result.isSuccess) editingOperation = null else { editingOperation = null; actionError = true }
                        }
                        when (operation.operationType) {
                            OperationType.PAYMENT.name -> viewModel.updatePayment(
                                workspace.id, operation.id, amountMinor, operation.occurredAt, editNote, onSaved
                            )
                            OperationType.TRANSFER.name -> viewModel.updateTransfer(
                                workspace.id, operation.id, amountMinor, operation.occurredAt, editNote, onSaved
                            )
                            else -> viewModel.updateSimpleOperation(
                                workspace.id, operation.id, amountMinor, operation.occurredAt, editNote
                            ) { result ->
                                if (result.isSuccess) editingOperation = null else { editingOperation = null; actionError = true }
                            }
                        }
                    }
                }) { Text(stringResource(R.string.operation_edit_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { editingOperation = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    pendingVoidOperation?.let { operation ->
        AlertDialog(
            onDismissRequest = { pendingVoidOperation = null },
            title = { Text(stringResource(R.string.operation_void_confirm_title)) },
            text = { Text(stringResource(R.string.operation_void_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    val onVoided: (Result<com.medcabine.app.data.local.OperationEntity>) -> Unit = { result ->
                        if (result.isSuccess) pendingVoidOperation = null else { pendingVoidOperation = null; actionError = true }
                    }
                    when (operation.operationType) {
                        OperationType.PURCHASE.name -> viewModel.voidPurchase(workspace.id, operation.id, onVoided)
                        OperationType.SALE.name -> viewModel.voidSale(workspace.id, operation.id, onVoided)
                        OperationType.EXPENSE.name, OperationType.INCOME.name ->
                            viewModel.voidSimpleOperation(workspace.id, operation.id, onVoided)
                        else -> viewModel.voidLinkedOperation(workspace.id, operation.id, onVoided)
                    }
                }) { Text(stringResource(R.string.operation_void)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingVoidOperation = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (actionError) {
        AlertDialog(
            onDismissRequest = { actionError = false },
            title = { Text(stringResource(R.string.operation_details_title)) },
            text = { Text(stringResource(R.string.operation_action_error)) },
            confirmButton = {
                TextButton(onClick = { actionError = false }) { Text(stringResource(R.string.close)) }
            }
        )
    }

    datePickerFor?.let { target ->
        val initial = if (target == "from") fromDate else toDate
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { datePickerFor = null },
            confirmButton = {
                TextButton(onClick = {
                    if (target == "from") fromDate = pickerState.selectedDateMillis else toDate = pickerState.selectedDateMillis
                    offset = 0
                    datePickerFor = null
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = { TextButton(onClick = { datePickerFor = null }) { Text(stringResource(R.string.cancel)) } }
        ) { DatePicker(state = pickerState) }
    }
}

@Composable
private fun OperationHistoryCard(operation: OperationHistoryRow, currency: String, onDetails: () -> Unit) {
    val typeLabel = when (operation.operationType) {
        "PURCHASE" -> stringResource(R.string.purchase)
        "SALE" -> stringResource(R.string.sale_title)
        "EXPENSE" -> stringResource(R.string.expense)
        "INCOME" -> stringResource(R.string.income_singular)
        "PAYMENT" -> stringResource(R.string.payment)
        "TRANSFER" -> if (operation.transferDirection == "OUTGOING") stringResource(R.string.outgoing_transfer) else stringResource(R.string.incoming_transfer)
        else -> operation.operationType
    }
    Card(
        modifier = Modifier.testTag("operation-history-${operation.id}"),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(typeLabel, fontWeight = FontWeight.SemiBold)
                val isOutflow = operation.operationType == "EXPENSE" || operation.operationType == "PAYMENT" ||
                    (operation.operationType == "TRANSFER" && operation.transferDirection == "OUTGOING")
                val isInflow = operation.operationType == "INCOME" ||
                    (operation.operationType == "TRANSFER" && operation.transferDirection == "INCOMING")
                Text(
                    (if (isOutflow) "−" else if (isInflow) "+" else "") +
                        MoneyAmount.formatMinorUnits(operation.amountMinor) + " " + currency,
                    color = if (isOutflow) MaterialTheme.colorScheme.error
                        else if (isInflow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(historyDate(operation.occurredAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (operation.isVoided) Text(stringResource(R.string.operation_voided_status), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
            operation.supplierName?.takeIf(String::isNotBlank)?.let { Text(stringResource(R.string.supplier_value, it), style = MaterialTheme.typography.bodySmall) }
            operation.counterpartyWorkspaceName?.let { Text(stringResource(R.string.related_workspace_value, it), style = MaterialTheme.typography.bodySmall) }
            operation.note?.takeIf(String::isNotBlank)?.let { note -> Text(note, modifier = Modifier.testTag("operation-note-${operation.id}"), style = MaterialTheme.typography.bodyMedium) }
            TextButton(
                modifier = Modifier.testTag("operation-details-${operation.id}"),
                onClick = onDetails
            ) { Text(stringResource(R.string.details)) }
        }
    }
}

@Composable
private fun HistoryLineDetail(
    index: Int,
    productName: String,
    quantityMilli: Long,
    unit: String,
    unitPriceMinor: Long,
    lineTotalMinor: Long,
    currencyCode: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("${index + 1}. $productName", fontWeight = FontWeight.Medium)
        Text(
            stringResource(R.string.quantity_value, java.math.BigDecimal.valueOf(quantityMilli, 3).stripTrailingZeros().toPlainString() + " " + unit),
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            stringResource(R.string.unit_price_value, MoneyAmount.formatMinorUnits(unitPriceMinor) + " " + currencyCode),
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            stringResource(R.string.line_total_value, MoneyAmount.formatMinorUnits(lineTotalMinor), currencyCode),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private fun historyDate(value: Long): String =
    Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).toLocalDate()
        .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))