package com.medcabine.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.ProductCodePolicy
import com.medcabine.app.data.local.PriceHistoryEntity
import com.medcabine.app.data.local.ProductCodeEntity
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.ui.scanner.OfflineBarcodeScanner
import java.math.BigDecimal
import java.text.DateFormat
import java.util.Date

@Composable
fun ProductDetailScreen(
    workspace: WorkspaceEntity,
    product: ProductEntity,
    viewModel: CatalogueViewModel,
    onBack: () -> Unit
) {
    val codes by viewModel.observeProductCodes(workspace.id, product.id)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var history by remember(workspace.id, product.id) { mutableStateOf<List<PriceHistoryEntity>>(emptyList()) }
    var historyError by remember(workspace.id, product.id) { mutableStateOf<String?>(null) }
    var showAddCode by rememberSaveable(workspace.id, product.id) { mutableStateOf(false) }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var codeToRemove by remember { mutableStateOf<ProductCodeEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(workspace.id, product.id) {
        viewModel.loadPriceHistory(workspace.id, product.id) { result ->
            result.onSuccess {
                history = it
                historyError = null
            }.onFailure {
                historyError = it.message ?: "Impossible de charger l'historique des prix."
            }
        }
    }

    fun addCode(value: String, format: String) {
        isSaving = true
        viewModel.addProductCode(workspace.id, product.id, value, format) { result ->
            isSaving = false
            result.onSuccess {
                showAddCode = false
                showScanner = false
                feedback = "Identifiant ajouté au produit."
            }.onFailure {
                feedback = it.message ?: "Impossible d'ajouter cet identifiant."
            }
        }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onBack) { Text("← Retour au catalogue") }
                Text(product.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(workspace.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Informations du produit", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        DetailValue("Unité", product.unit)
                        DetailValue("Code interne", product.internalCode ?: "Non défini")
                        DetailValue(
                            "Dernier prix d'achat",
                            product.latestPurchasePriceMinor?.let { formatMoney(it, workspace.currencyCode) } ?: "Aucun achat enregistré"
                        )
                        product.latestPurchaseAt?.let { DetailValue("Date du dernier achat", formatDate(it)) }
                        if (product.isArchived) {
                            Text("Produit archivé", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Codes-barres et QR", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (!product.isArchived) Button(onClick = { showAddCode = true }) { Text("Ajouter") }
                }
            }
            if (codes.isEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Text(
                            "Aucun identifiant associé. Vous pouvez ajouter plusieurs codes au même produit.",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(codes, key = { it.id }) { code ->
                    Card(shape = RoundedCornerShape(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(code.value, fontWeight = FontWeight.SemiBold)
                                Text(code.format, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!product.isArchived) TextButton(onClick = { codeToRemove = code }) { Text("Supprimer") }
                        }
                    }
                }
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Historique des prix", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("${history.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            historyError?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
            if (history.isEmpty() && historyError == null) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Text(
                            "Aucun historique d'achat pour le moment. Le prix actuel sera renseigné après le premier achat enregistré.",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(history, key = { it.id }) { entry -> PriceHistoryRow(entry, workspace.currencyCode) }
            }
            item {
                Text(
                    "L'historique est conservé séparément du dernier prix suggéré. La modification du nom ou de l'unité ne réécrit pas les anciens achats.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            feedback?.let { message ->
                item { Card(shape = RoundedCornerShape(12.dp)) { Text(message, modifier = Modifier.padding(12.dp)) } }
            }
        }
    }

    if (showAddCode) {
        AddProductCodeDialog(
            isSaving = isSaving,
            onDismiss = { if (!isSaving) showAddCode = false },
            onScan = { showAddCode = false; showScanner = true },
            onAdd = ::addCode
        )
    }
    if (showScanner) {
        Dialog(onDismissRequest = { if (!isSaving) showScanner = false }) {
            Surface(shape = RoundedCornerShape(22.dp), tonalElevation = 4.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Scanner un identifiant", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    OfflineBarcodeScanner(
                        onCodeDetected = { scanned -> addCode(scanned.value, scanned.format) },
                        onManualEntryRequested = { showScanner = false; showAddCode = true }
                    )
                    TextButton(onClick = { showScanner = false }) { Text("Fermer") }
                }
            }
        }
    }
    codeToRemove?.let { code ->
        AlertDialog(
            onDismissRequest = { codeToRemove = null },
            title = { Text("Supprimer cet identifiant ?") },
            text = { Text("Le code « ${code.value} » sera dissocié du produit. Le produit et son historique resteront intacts.") },
            confirmButton = {
                Button(
                    onClick = {
                        isSaving = true
                        viewModel.removeProductCode(workspace.id, product.id, code.id) { result ->
                            isSaving = false
                            result.onSuccess {
                                codeToRemove = null
                                feedback = "Identifiant supprimé."
                            }.onFailure { feedback = it.message ?: "Impossible de supprimer cet identifiant." }
                        }
                    },
                    enabled = !isSaving
                ) { Text("Supprimer") }
            },
            dismissButton = { TextButton(onClick = { codeToRemove = null }, enabled = !isSaving) { Text("Annuler") } }
        )
    }
}

@Composable
private fun DetailValue(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PriceHistoryRow(entry: PriceHistoryEntity, currencyCode: String) {
    Card(shape = RoundedCornerShape(14.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(formatDate(entry.purchaseAt), fontWeight = FontWeight.SemiBold)
                Text("Enregistré : ${formatDate(entry.recordedAt)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(formatMoney(entry.priceMinor, currencyCode), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun AddProductCodeDialog(
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onScan: () -> Unit,
    onAdd: (String, String) -> Unit
) {
    var value by rememberSaveable { mutableStateOf("") }
    var format by rememberSaveable { mutableStateOf("UNKNOWN") }
    var expanded by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajouter un identifiant") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { if (it.length <= ProductCodePolicy.MAX_CODE_LENGTH) { value = it; validationError = null } },
                    label = { Text("Code-barres ou QR") },
                    singleLine = true
                )
                androidx.compose.foundation.layout.Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text("Format : $format") }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        ProductCodePolicy.supportedFormats.sorted().forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { format = option; expanded = false })
                        }
                    }
                }
                OutlinedButton(onClick = onScan, modifier = Modifier.fillMaxWidth(), enabled = !isSaving) {
                    Text("Scanner avec la caméra")
                }
                validationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalized = runCatching { ProductCodePolicy.normalizeValue(value) }
                    if (normalized.isSuccess) onAdd(normalized.getOrThrow(), format)
                    else validationError = normalized.exceptionOrNull()?.message
                },
                enabled = !isSaving && value.isNotBlank()
            ) { Text(if (isSaving) "Enregistrement…" else "Ajouter") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Annuler") } }
    )
}

private fun formatMoney(minorUnits: Long, currencyCode: String): String {
    val amount = BigDecimal.valueOf(minorUnits, 2)
    return "${java.text.NumberFormat.getNumberInstance().format(amount)} $currencyCode"
}

private fun formatDate(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestamp))
