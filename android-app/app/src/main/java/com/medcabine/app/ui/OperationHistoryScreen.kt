package com.medcabine.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.MoneyAmount
import com.medcabine.app.data.OperationHistoryFilter
import com.medcabine.app.data.OperationHistorySort
import com.medcabine.app.data.OperationType
import com.medcabine.app.data.local.OperationHistoryRow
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
    onBack: () -> Unit
) {
    var selectedType by rememberSaveable(workspace.id) { mutableStateOf<OperationType?>(null) }
    var search by rememberSaveable(workspace.id) { mutableStateOf("") }
    var sort by rememberSaveable(workspace.id) { mutableStateOf(OperationHistorySort.DATE_DESC) }
    var fromDate by rememberSaveable(workspace.id) { mutableStateOf<Long?>(null) }
    var toDate by rememberSaveable(workspace.id) { mutableStateOf<Long?>(null) }
    var offset by rememberSaveable(workspace.id) { mutableStateOf(0) }
    var datePickerFor by remember { mutableStateOf<String?>(null) }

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
                TextButton(onClick = onBack) { Text("← Retour") }
                Text("Historique des opérations", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(workspace.name + " · " + workspace.currencyCode, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it.take(100); offset = 0 },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Rechercher dans la note, le fournisseur ou l'espace") },
                    singleLine = true
                )
            }
            item {
                Text("Type", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = selectedType == null, onClick = { selectedType = null; offset = 0 }, label = { Text("Tout") })
                    FilterChip(selected = selectedType == OperationType.PURCHASE, onClick = { selectedType = OperationType.PURCHASE; offset = 0 }, label = { Text("Achats") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = selectedType == OperationType.EXPENSE, onClick = { selectedType = OperationType.EXPENSE; offset = 0 }, label = { Text("Dépenses") })
                    FilterChip(selected = selectedType == OperationType.INCOME, onClick = { selectedType = OperationType.INCOME; offset = 0 }, label = { Text("Revenus") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = selectedType == OperationType.PAYMENT, onClick = { selectedType = OperationType.PAYMENT; offset = 0 }, label = { Text("Versements") })
                    FilterChip(selected = selectedType == OperationType.TRANSFER, onClick = { selectedType = OperationType.TRANSFER; offset = 0 }, label = { Text("Transferts") })
                }
            }
            item {
                Text("Période", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { datePickerFor = "from" }) { Text(fromDate?.let { "Du " + historyDate(it) } ?: "Date début") }
                    OutlinedButton(onClick = { datePickerFor = "to" }) { Text(toDate?.let { "Au " + historyDate(it) } ?: "Date fin") }
                    TextButton(onClick = { fromDate = null; toDate = null; offset = 0 }) { Text("Effacer") }
                }
                if (invalidDateRange) Text("La date de fin doit être égale ou postérieure à la date de début.", color = MaterialTheme.colorScheme.error)
            }
            item {
                Text("Tri", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = sort == OperationHistorySort.DATE_DESC, onClick = { sort = OperationHistorySort.DATE_DESC; offset = 0 }, label = { Text("Plus récent") })
                    FilterChip(selected = sort == OperationHistorySort.DATE_ASC, onClick = { sort = OperationHistorySort.DATE_ASC; offset = 0 }, label = { Text("Plus ancien") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = sort == OperationHistorySort.AMOUNT_DESC, onClick = { sort = OperationHistorySort.AMOUNT_DESC; offset = 0 }, label = { Text("Montant ↓") })
                    FilterChip(selected = sort == OperationHistorySort.AMOUNT_ASC, onClick = { sort = OperationHistorySort.AMOUNT_ASC; offset = 0 }, label = { Text("Montant ↑") })
                }
            }
            if (invalidDateRange) {
                item { Text("Corrigez la période pour afficher les résultats.", color = MaterialTheme.colorScheme.error) }
            } else if (rows.isEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp)) {
                            Text("Aucune opération trouvée", fontWeight = FontWeight.SemiBold)
                            Text("Modifiez la recherche ou les filtres.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                items(rows, key = { it.id }) { operation ->
                    OperationHistoryCard(operation, workspace.currencyCode)
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton(onClick = { offset = (offset - HISTORY_PAGE_SIZE).coerceAtLeast(0) }, enabled = offset > 0) {
                        Text("Précédent")
                    }
                    Text("Page " + (offset / HISTORY_PAGE_SIZE + 1), modifier = Modifier.padding(top = 12.dp))
                    Button(onClick = { offset += HISTORY_PAGE_SIZE }, enabled = rows.size == HISTORY_PAGE_SIZE && !invalidDateRange) {
                        Text("Suivant")
                    }
                }
            }
        }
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
                }) { Text("Confirmer") }
            },
            dismissButton = { TextButton(onClick = { datePickerFor = null }) { Text("Annuler") } }
        ) { DatePicker(state = pickerState) }
    }
}

@Composable
private fun OperationHistoryCard(operation: OperationHistoryRow, currency: String) {
    val typeLabel = when (operation.operationType) {
        "PURCHASE" -> "Achat"
        "EXPENSE" -> "Dépense"
        "INCOME" -> "Revenu"
        "PAYMENT" -> "Versement"
        "TRANSFER" -> if (operation.transferDirection == "OUTGOING") "Transfert sortant" else "Transfert entrant"
        else -> operation.operationType
    }
    Card(shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(typeLabel, fontWeight = FontWeight.SemiBold)
                Text(MoneyAmount.formatMinorUnits(operation.amountMinor) + " " + currency, fontWeight = FontWeight.Bold)
            }
            Text(historyDate(operation.occurredAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            operation.supplierName?.takeIf(String::isNotBlank)?.let { Text("Fournisseur : $it", style = MaterialTheme.typography.bodySmall) }
            operation.counterpartyWorkspaceName?.let { Text("Espace lié : $it", style = MaterialTheme.typography.bodySmall) }
            operation.note?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private fun historyDate(value: Long): String =
    Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).toLocalDate()
        .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))
