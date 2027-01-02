package com.medcabine.app.ui

import com.medcabine.app.R

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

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
import com.medcabine.app.data.local.PriceHistoryRecord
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
    val context = LocalContext.current
    val codes by viewModel.observeProductCodes(workspace.id, product.id)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var history by remember(workspace.id, product.id) { mutableStateOf<List<PriceHistoryRecord>>(emptyList()) }
    var historyError by remember(workspace.id, product.id) { mutableStateOf<String?>(null) }
    var showAddCode by rememberSaveable(workspace.id, product.id) { mutableStateOf(false) }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var codeEntryValue by rememberSaveable(workspace.id, product.id) { mutableStateOf("") }
    var codeEntryFormat by rememberSaveable(workspace.id, product.id) { mutableStateOf("UNKNOWN") }
    var codeEntryError by remember { mutableStateOf<String?>(null) }
    var codeToRemove by remember { mutableStateOf<ProductCodeEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(workspace.id, product.id) {
        viewModel.loadPriceHistory(workspace.id, product.id) { result ->
            result.onSuccess {
                history = it
                historyError = null
            }.onFailure {
                historyError = context.getString(R.string.price_history_load_error)
            }
        }
    }

    fun addCode(value: String, format: String) {
        codeEntryValue = value
        codeEntryFormat = format
        codeEntryError = null
        feedback = null
        showScanner = false
        isSaving = true
        viewModel.addProductCode(workspace.id, product.id, value, format) { result ->
            isSaving = false
            result.onSuccess {
                showAddCode = false
                showScanner = false
                codeEntryError = null
                codeEntryValue = ""
                codeEntryFormat = "UNKNOWN"
                feedback = context.getString(R.string.identifier_added)
            }.onFailure { error ->
                val duplicateCode = error.message.orEmpty().contains("already assigned", ignoreCase = true)
                codeEntryError = context.getString(
                    if (duplicateCode) R.string.code_already_exists else R.string.identifier_add_error
                )
                if (duplicateCode) {
                    viewModel.lookupCode(workspace.id, value) { lookup ->
                        lookup.getOrNull()?.product?.name?.let { existingProductName ->
                            codeEntryError = context.getString(
                                R.string.code_already_assigned_to_product,
                                existingProductName
                            )
                        }
                    }
                }
                // A scan is a one-result session. Close it and return to the editable entry
                // dialog so the user sees the rejection and can correct the value or retry.
                showScanner = false
                showAddCode = true
            }
        }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_catalogue)) }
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
                        Text(stringResource(R.string.product_information), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        DetailValue(stringResource(R.string.unit), product.unit)
                        DetailValue(stringResource(R.string.internal_code), product.internalCode ?: stringResource(R.string.not_defined))
                        DetailValue(
                            stringResource(R.string.latest_purchase_price),
                            product.latestPurchasePriceMinor?.let { formatMoney(it, workspace.currencyCode) } ?: stringResource(R.string.no_purchase_recorded)
                        )
                        product.latestPurchaseAt?.let { DetailValue(stringResource(R.string.last_purchase_date), formatDate(it)) }
                        if (product.isArchived) {
                            Text(stringResource(R.string.product_archived), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.barcodes_and_qr), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (!product.isArchived) Button(onClick = { showAddCode = true }) { Text(stringResource(R.string.add)) }
                }
            }
            if (codes.isEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Text(
                            stringResource(R.string.no_identifiers_associated),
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
                            if (!product.isArchived) TextButton(onClick = { codeToRemove = code }) { Text(stringResource(R.string.delete)) }
                        }
                    }
                }
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.price_history), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("${history.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            historyError?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
            if (history.isEmpty() && historyError == null) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Text(
                            stringResource(R.string.no_price_history),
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
                    stringResource(R.string.price_history_explanation),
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
            value = codeEntryValue,
            format = codeEntryFormat,
            errorMessage = codeEntryError,
            onValueChange = { codeEntryValue = it; codeEntryError = null },
            onFormatChange = { codeEntryFormat = it; codeEntryError = null },
            onDismiss = {
                if (!isSaving) {
                    showAddCode = false
                    codeEntryError = null
                    codeEntryValue = ""
                    codeEntryFormat = "UNKNOWN"
                }
            },
            onScan = { codeEntryError = null; showAddCode = false; showScanner = true },
            onAdd = ::addCode
        )
    }
    if (showScanner) {
        Dialog(onDismissRequest = { if (!isSaving) showScanner = false }) {
            Surface(shape = RoundedCornerShape(22.dp), tonalElevation = 4.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.scan_identifier), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    OfflineBarcodeScanner(
                        onCodeDetected = { scanned -> addCode(scanned.value, scanned.format) },
                        onManualEntryRequested = { showScanner = false; showAddCode = true }
                    )
                    TextButton(onClick = { showScanner = false }) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }
    codeToRemove?.let { code ->
        AlertDialog(
            onDismissRequest = { codeToRemove = null },
            title = { Text(stringResource(R.string.remove_identifier_title)) },
            text = { Text(stringResource(R.string.remove_identifier_message, code.value)) },
            confirmButton = {
                Button(
                    onClick = {
                        isSaving = true
                        viewModel.removeProductCode(workspace.id, product.id, code.id) { result ->
                            isSaving = false
                            result.onSuccess {
                                codeToRemove = null
                                feedback = context.getString(R.string.identifier_removed)
                            }.onFailure { feedback = context.getString(R.string.identifier_remove_error) }
                        }
                    },
                    enabled = !isSaving
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { codeToRemove = null }, enabled = !isSaving) { Text(stringResource(R.string.cancel)) } }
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
private fun PriceHistoryRow(entry: PriceHistoryRecord, currencyCode: String) {
    Card(shape = RoundedCornerShape(14.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(formatDate(entry.purchaseAt), fontWeight = FontWeight.SemiBold)
                if (entry.purchaseVoided) {
                    Text(
                        stringResource(R.string.price_history_purchase_cancelled),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(stringResource(R.string.recorded_date, formatDate(entry.recordedAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(formatMoney(entry.priceMinor, currencyCode), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun AddProductCodeDialog(
    isSaving: Boolean,
    value: String,
    format: String,
    errorMessage: String?,
    onValueChange: (String) -> Unit,
    onFormatChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onScan: () -> Unit,
    onAdd: (String, String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    val invalidCodeMessage = stringResource(R.string.invalid_product_code)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_identifier)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = {
                        if (it.length <= ProductCodePolicy.MAX_CODE_LENGTH) {
                            onValueChange(it)
                            validationError = null
                        }
                    },
                    label = { Text(stringResource(R.string.barcode_or_qr)) },
                    singleLine = true
                )
                androidx.compose.foundation.layout.Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.format_value, format)) }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        ProductCodePolicy.supportedFormats.sorted().forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = {
                                onFormatChange(option)
                                validationError = null
                                expanded = false
                            })
                        }
                    }
                }
                OutlinedButton(onClick = onScan, modifier = Modifier.fillMaxWidth(), enabled = !isSaving) {
                    Text(stringResource(R.string.scan_with_camera))
                }
                (validationError ?: errorMessage)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalized = runCatching { ProductCodePolicy.normalizeValue(value) }
                    if (normalized.isSuccess) onAdd(normalized.getOrThrow(), format)
                    else validationError = invalidCodeMessage
                },
                enabled = !isSaving && value.isNotBlank()
            ) { Text(if (isSaving) stringResource(R.string.saving) else stringResource(R.string.add)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text(stringResource(R.string.cancel)) } }
    )
}

private fun formatMoney(minorUnits: Long, currencyCode: String): String {
    val amount = BigDecimal.valueOf(minorUnits, 2)
    return "${java.text.NumberFormat.getNumberInstance().format(amount)} $currencyCode"
}

private fun formatDate(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestamp))
