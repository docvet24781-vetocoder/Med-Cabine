package com.medcabine.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
            feedback = if (kind == FinancialEntryKind.EXPENSE) "Dépense enregistrée." else "Revenu enregistré."
            amount = ""
            note = ""
        }.onFailure { feedback = it.message ?: "Impossible d'enregistrer l'opération." }
    }

    Scaffold(topBar = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
            TextButton(onClick = onBack, enabled = !saving) { Text("← Retour") }
            Text("Nouvelle opération", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(workspace.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Text("Type d'opération", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    FinancialEntryKind.values().forEach { option ->
                        FilterChip(selected = kind == option, onClick = { kind = option; feedback = null }, label = {
                            Text(when (option) {
                                FinancialEntryKind.EXPENSE -> "Dépense"
                                FinancialEntryKind.INCOME -> "Revenu"
                                FinancialEntryKind.TRANSFER -> "Transfert"
                            })
                        })
                    }
                }
            }
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Date", fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) { Text(formatEntryDate(occurredAt)) }
                        OutlinedTextField(amount, { amount = it.take(24); feedback = null }, modifier = Modifier.fillMaxWidth(), label = { Text("Montant (" + workspace.currencyCode + ")") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        if (kind == FinancialEntryKind.TRANSFER) {
                            Box {
                                OutlinedButton(onClick = { menuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text(destination?.name ?: "Choisir l'espace destinataire")
                                }
                                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                    destinations.forEach { target ->
                                        DropdownMenuItem(text = { Text(target.name) }, onClick = { destinationId = target.id; menuExpanded = false; feedback = null })
                                    }
                                }
                            }
                            if (destinations.isEmpty()) Text("Aucun autre espace actif avec la même devise (" + workspace.currencyCode + ").", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(note, { note = it.take(2_000) }, modifier = Modifier.fillMaxWidth(), label = { Text("Note (facultative)") }, minLines = 2)
                    }
                }
            }
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Récapitulatif", fontWeight = FontWeight.SemiBold)
                        Text(parsed?.let { MoneyAmount.formatMinorUnits(it) + " " + workspace.currencyCode } ?: "Montant à vérifier", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(when (kind) {
                            FinancialEntryKind.EXPENSE -> "Comptabilisée uniquement comme dépense."
                            FinancialEntryKind.INCOME -> "Comptabilisée uniquement comme revenu."
                            FinancialEntryKind.TRANSFER -> "Sortie dans cet espace et entrée dans l'espace destinataire, sans devenir une dépense ni un revenu."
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
                                        result.onSuccess { feedback = "Transfert enregistré dans les deux espaces."; amount = ""; note = "" }
                                            .onFailure { feedback = it.message ?: "Impossible d'enregistrer le transfert." }
                                    }
                                }
                            }
                        }, enabled = valid && !saving, modifier = Modifier.fillMaxWidth()) {
                            Text(if (saving) "Enregistrement…" else "Enregistrer")
                        }
                    }
                }
            }
            feedback?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
        }
    }
    if (showDatePicker) {
        DatePickerDialog(onDismissRequest = { showDatePicker = false }, confirmButton = {
            TextButton(onClick = { occurredAt = dateState.selectedDateMillis ?: occurredAt; showDatePicker = false }) { Text("Confirmer") }
        }, dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Annuler") } }) {
            DatePicker(state = dateState)
        }
    }
}

private fun formatEntryDate(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))
