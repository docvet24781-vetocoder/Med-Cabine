package com.medcabine.app.ui

import com.medcabine.app.R
import androidx.compose.ui.platform.LocalContext

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.MoneyAmount
import com.medcabine.app.data.local.PurchaseBalanceRow
import com.medcabine.app.data.local.WorkspaceEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun PaymentScreen(workspace: WorkspaceEntity, viewModel: PaymentViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val purchases by viewModel.observePurchases(workspace.id).collectAsStateWithLifecycle(initialValue = emptyList())
    var purchaseFilter by rememberSaveable(workspace.id) { mutableStateOf("all") }
    val visiblePurchases = purchases.filter { purchase ->
        when (purchaseFilter) {
            "unpaid" -> purchase.outstandingAmountMinor > 0
            "paid" -> purchase.outstandingAmountMinor == 0L
            else -> true
        }
    }
    var selected by remember { mutableStateOf<PurchaseBalanceRow?>(null) }
    var multiSelectionEnabled by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var selectedPurchaseIds by remember(workspace.id) { mutableStateOf(emptySet<String>()) }
    var showMultiPaymentDialog by remember { mutableStateOf(false) }
    var amount by rememberSaveable { mutableStateOf("") }
    var multiAmount by rememberSaveable { mutableStateOf("") }
    var multiNote by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    Scaffold(topBar = {
        Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.payments), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(stringResource(R.string.payment_balance_note), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = purchaseFilter == "all", onClick = { purchaseFilter = "all" }, label = { Text(stringResource(R.string.payment_filter_all)) })
                    FilterChip(selected = purchaseFilter == "unpaid", onClick = { purchaseFilter = "unpaid" }, label = { Text(stringResource(R.string.payment_filter_unpaid)) })
                    FilterChip(selected = purchaseFilter == "paid", onClick = { purchaseFilter = "paid" }, label = { Text(stringResource(R.string.payment_filter_paid)) })
                    if (purchases.any { it.outstandingAmountMinor > 0L }) {
                        TextButton(onClick = {
                            multiSelectionEnabled = !multiSelectionEnabled
                            selectedPurchaseIds = emptySet()
                        }) { Text(stringResource(if (multiSelectionEnabled) R.string.cancel else R.string.payment_select_multiple)) }
                    }
                }
            }
            if (multiSelectionEnabled && selectedPurchaseIds.isNotEmpty()) item {
                Button(onClick = {
                    val selectedTotal = purchases.filter { it.purchaseOperationId in selectedPurchaseIds }
                        .fold(0L) { total, row -> Math.addExact(total, row.outstandingAmountMinor) }
                    multiAmount = MoneyAmount.formatMinorUnits(selectedTotal)
                    multiNote = ""
                    feedback = null
                    showMultiPaymentDialog = true
                }, modifier = Modifier.fillMaxWidth().testTag("payment-multiple-open")) {
                    Text(stringResource(R.string.payment_multiple_selected, selectedPurchaseIds.size))
                }
            }
            if (visiblePurchases.isEmpty()) item {
                Card { Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(stringResource(R.string.no_unpaid_purchases), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.all_purchases_paid))
                } }
            }
            items(visiblePurchases, key = { it.purchaseOperationId }) { p ->
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        if (multiSelectionEnabled && p.outstandingAmountMinor > 0L) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                                Checkbox(
                                    modifier = Modifier.testTag("payment-select-${p.purchaseOperationId}"),
                                    checked = p.purchaseOperationId in selectedPurchaseIds,
                                    onCheckedChange = { checked ->
                                        selectedPurchaseIds = if (checked) selectedPurchaseIds + p.purchaseOperationId
                                        else selectedPurchaseIds - p.purchaseOperationId
                                    }
                                )
                                Text(stringResource(R.string.payment_select_multiple), modifier = Modifier.padding(top = 12.dp))
                            }
                        }
                        Text(p.supplierName?.takeIf(String::isNotBlank) ?: stringResource(R.string.purchase_without_supplier), fontWeight = FontWeight.SemiBold)
                        Text(paymentDate(p.occurredAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!p.note.isNullOrBlank()) Text(p.note, style = MaterialTheme.typography.bodySmall)
                        BalanceLine(stringResource(R.string.purchase_total_label), p.purchaseAmountMinor, workspace.currencyCode)
                        BalanceLine(stringResource(R.string.already_paid), p.paidAmountMinor, workspace.currencyCode)
                        BalanceLine(stringResource(R.string.remaining_to_pay), p.outstandingAmountMinor, workspace.currencyCode, true)
                        Text(
                            stringResource(if (p.outstandingAmountMinor == 0L) R.string.purchase_paid_status else R.string.purchase_unpaid_status),
                            color = if (p.outstandingAmountMinor == 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold
                        )
                        if (p.outstandingAmountMinor > 0L) {
                            Button(onClick = {
                                selected = p
                                amount = MoneyAmount.formatMinorUnits(p.outstandingAmountMinor)
                                note = ""
                                feedback = null
                            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_payment)) }
                        }
                    }
                }
            }
            feedback?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
        }
    }
    if (showMultiPaymentDialog) {
        val selectedPurchases = purchases.filter { it.purchaseOperationId in selectedPurchaseIds }
        val selectedOutstanding = selectedPurchases.fold(0L) { total, row ->
            Math.addExact(total, row.outstandingAmountMinor)
        }
        val parsedMulti = runCatching { MoneyAmount.parseMinorUnits(multiAmount) }.getOrNull()
        val validMulti = selectedPurchases.size == selectedPurchaseIds.size &&
            selectedPurchases.isNotEmpty() && selectedPurchases.all { it.outstandingAmountMinor > 0L } &&
            parsedMulti != null && parsedMulti > 0L && parsedMulti <= selectedOutstanding
        AlertDialog(
            onDismissRequest = { if (!saving) showMultiPaymentDialog = false },
            title = { Text(stringResource(R.string.payment_multiple_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.payment_multiple_hint, selectedPurchases.size,
                        MoneyAmount.formatMinorUnits(selectedOutstanding) + " " + workspace.currencyCode))
                    OutlinedTextField(multiAmount, { multiAmount = it.take(24) },
                        modifier = Modifier.testTag("payment-multiple-amount"),
                        label = { Text(stringResource(R.string.amount_paid)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(multiNote, { multiNote = it.take(2_000) },
                        label = { Text(stringResource(R.string.note_optional)) }, minLines = 2)
                    if (parsedMulti != null && parsedMulti > selectedOutstanding) {
                        Text(stringResource(R.string.payment_exceeds_balance), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                Button(modifier = Modifier.testTag("payment-multiple-confirm"), enabled = validMulti && !saving, onClick = {
                    val submitted = parsedMulti ?: return@Button
                    saving = true
                    viewModel.recordMultiplePayment(
                        workspace.id, selectedPurchaseIds.toList(), submitted,
                        System.currentTimeMillis(), multiNote
                    ) { result ->
                        saving = false
                        result.onSuccess {
                            showMultiPaymentDialog = false
                            multiSelectionEnabled = false
                            selectedPurchaseIds = emptySet()
                            feedback = context.getString(R.string.payment_multiple_saved,
                                MoneyAmount.formatMinorUnits(it.amountMinor) + " " + workspace.currencyCode)
                        }.onFailure { feedback = context.getString(R.string.payment_save_error) }
                    }
                }) { Text(if (saving) stringResource(R.string.saving) else stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { showMultiPaymentDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    selected?.let { p ->
        val parsed = runCatching { MoneyAmount.parseMinorUnits(amount) }.getOrNull()
        val valid = parsed != null && parsed > 0 && parsed <= p.outstandingAmountMinor
        AlertDialog(
            onDismissRequest = { if (!saving) selected = null },
            title = { Text(stringResource(R.string.record_payment)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.balance_value, MoneyAmount.formatMinorUnits(p.outstandingAmountMinor) + " " + workspace.currencyCode))
                    OutlinedTextField(amount, { amount = it.take(24) }, modifier = Modifier.testTag("payment-single-amount"), label = { Text(stringResource(R.string.amount_paid)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(note, { note = it.take(2_000) }, label = { Text(stringResource(R.string.note_optional)) }, minLines = 2)
                    if (parsed != null && parsed > p.outstandingAmountMinor) Text(stringResource(R.string.payment_exceeds_balance), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(modifier = Modifier.testTag("payment-single-confirm"), enabled = valid && !saving, onClick = {
                    val submitted = parsed ?: return@Button
                    saving = true
                    viewModel.recordPayment(workspace.id, p.purchaseOperationId, submitted, System.currentTimeMillis(), note) { result ->
                        saving = false
                        result.onSuccess {
                            selected = null
                            feedback = context.getString(R.string.payment_saved_value, MoneyAmount.formatMinorUnits(it.amountMinor) + " " + workspace.currencyCode)
                        }.onFailure { feedback = context.getString(R.string.payment_save_error) }
                    }
                }) { Text(if (saving) stringResource(R.string.saving) else stringResource(R.string.confirm)) }
            },
            dismissButton = { TextButton(modifier = Modifier.testTag("payment-single-cancel"), enabled = !saving, onClick = { selected = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@Composable
private fun BalanceLine(label: String, value: Long, currency: String, emphasis: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontWeight = if (emphasis) FontWeight.Bold else FontWeight.Normal)
        Text(MoneyAmount.formatMinorUnits(value) + " " + currency, fontWeight = if (emphasis) FontWeight.Bold else FontWeight.Normal)
    }
}

private fun paymentDate(value: Long): String =
    Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).toLocalDate()
        .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))
