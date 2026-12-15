package com.medcabine.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.medcabine.app.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.medcabine.app.data.MoneyAmount
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.WorkspaceEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class FinancialEntryKind { EXPENSE, INCOME, TRANSFER }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OperationEntryScreen(workspace: WorkspaceEntity, workspaces: List<WorkspaceEntity>, viewModel: OperationEntryViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    var kind by rememberSaveable(workspace.id) { mutableStateOf(FinancialEntryKind.EXPENSE) }
    var amount by rememberSaveable(workspace.id) { mutableStateOf("") }
    var note by rememberSaveable(workspace.id) { mutableStateOf("") }
    var destinationId by rememberSaveable(workspace.id) { mutableStateOf<String?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var occurredAt by rememberSaveable(workspace.id) { mutableStateOf(System.currentTimeMillis()) }
    var showDatePicker by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val dateState = rememberDatePickerState(initialSelectedDateMillis = occurredAt)
    val destinations = workspaces.filter { it.id != workspace.id && !it.isArchived && it.currencyCode == workspace.currencyCode }
    val destination = destinations.firstOrNull { it.id == destinationId }
    val parsed = runCatching { MoneyAmount.parseMinorUnits(amount) }.getOrNull()
    val valid = parsed != null && parsed > 0 && (kind != FinancialEntryKind.TRANSFER || destination != null)

    fun complete(result: Result<OperationEntity>) {
        saving = false
        result.onSuccess {
            feedback = if (kind == FinancialEntryKind.EXPENSE) context.getString(R.string.operation_saved_expense) else context.getString(R.string.operation_saved_income)
            amount = ""
            note = ""
        }.onFailure { feedback = it.message ?: context.getString(R.string.operation_save_error) }
    }

    Scaffold(topBar = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
            TextButton(onClick = onBack, enabled = !saving) { Text(stringResource(R.string.back)) }
            Text(stringResource(R.string.new_operation), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(workspace.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Text(stringResource(R.string.operation_type), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    FinancialEntryKind.values().forEach { option ->
                        FilterChip(selected = kind == option, onClick = { kind = option; feedback = null }, label = {
                            Text(when (option) {
                                FinancialEntryKind.EXPENSE -> stringResource(R.string.expense)
                                FinancialEntryKind.INCOME -> stringResource(R.string.income_singular)
                                FinancialEntryKind.TRANSFER -> stringResource(R.string.transfer)
                            })
                        })
                    }
                }
            }
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.date), fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) { Text(formatEntryDate(occurredAt)) }
                        OutlinedTextField(amount, { amount = it.take(24); feedback = null }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.amount_currency, workspace.currencyCode)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        if (kind == FinancialEntryKind.TRANSFER) {
                            Box {
                                OutlinedButton(onClick = { menuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text(destination?.name ?: stringResource(R.string.choose_destination))
                                }
                                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                    destinations.forEach { target ->
                                        DropdownMenuItem(text = { Text(target.name) }, onClick = { destinationId = target.id; menuExpanded = false; feedback = null })
                                    }
                                }
                            }
                            if (destinations.isEmpty()) Text(stringResource(R.string.no_other_workspace_currency, workspace.currencyCode), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(note, { note = it.take(2_000) }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.note_optional)) }, minLines = 2)
                    }
                }
            }
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.summary), fontWeight = FontWeight.SemiBold)
                        Text(parsed?.let { MoneyAmount.formatMinorUnits(it) + " " + workspace.currencyCode } ?: stringResource(R.string.amount_to_check), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(when (kind) {
                            FinancialEntryKind.EXPENSE -> stringResource(R.string.expense_only)
                            FinancialEntryKind.INCOME -> stringResource(R.string.income_only)
                            FinancialEntryKind.TRANSFER -> stringResource(R.string.transfer_explanation)
                        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = {
                            val value = parsed ?: return@Button
                            saving = true
                            feedback = null
                            when (kind) {
                                FinancialEntryKind.EXPENSE -> viewModel.recordExpense(workspace.id, value, occurredAt, note, ::complete)
                                FinancialEntryKind.INCOME -> viewModel.recordIncome(workspace.id, value, occurredAt, note, ::complete)
                                FinancialEntryKind.TRANSFER -> {
                                    val target = destination
                                    if (target == null) saving = false
                                    else viewModel.recordTransfer(workspace.id, target.id, value, occurredAt, note) { result ->
                                        saving = false
                                        result.onSuccess { feedback = context.getString(R.string.transfer_saved); amount = ""; note = "" }
                                            .onFailure { feedback = it.message ?: context.getString(R.string.transfer_save_error) }
                                    }
                                }
                            }
                        }, enabled = valid && !saving, modifier = Modifier.fillMaxWidth()) {
                            Text(if (saving) stringResource(R.string.saving) else stringResource(R.string.save))
                        }
                    }
                }
            }
            feedback?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
        }
    }
    if (showDatePicker) {
        DatePickerDialog(onDismissRequest = { showDatePicker = false }, confirmButton = {
            TextButton(onClick = { occurredAt = dateState.selectedDateMillis ?: occurredAt; showDatePicker = false }) { Text(stringResource(R.string.confirm)) }
        }, dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text(stringResource(R.string.cancel)) } }) {
            DatePicker(state = dateState)
        }
    }
}

private fun formatEntryDate(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))
