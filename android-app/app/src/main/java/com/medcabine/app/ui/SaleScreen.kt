package com.medcabine.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.R
import com.medcabine.app.data.MoneyAmount
import com.medcabine.app.data.PurchaseMath
import com.medcabine.app.data.QuantityAmount
import com.medcabine.app.data.SaleLineDraft
import com.medcabine.app.data.SaleDraftLineInput
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.SaleHistoryRow
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.ui.scanner.OfflineBarcodeScanner
import com.medcabine.app.ui.scanner.ScannedProductCode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay

private data class SaleLineUi(
    val product: ProductEntity,
    val quantity: String,
    val unitPrice: String
)

@Composable
fun SaleScreen(
    workspace: WorkspaceEntity,
    viewModel: SaleViewModel,
    onBack: () -> Unit,
    initialEditSaleId: String? = null
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var productQuery by rememberSaveable(workspace.id) { mutableStateOf("") }
    var showProductResults by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var historySearch by rememberSaveable(workspace.id) { mutableStateOf("") }
    var customerName by rememberSaveable(workspace.id) { mutableStateOf("") }
    var note by rememberSaveable(workspace.id) { mutableStateOf("") }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var showConfirmSave by rememberSaveable { mutableStateOf(false) }
    var showCancelConfirm by remember { mutableStateOf(false) }
    var showDeleteLineConfirm by remember { mutableStateOf(false) }
    var pendingDeleteProductId by remember { mutableStateOf<String?>(null) }
    var draftLoaded by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }
    var selectedSaleId by rememberSaveable(workspace.id, initialEditSaleId) { mutableStateOf(initialEditSaleId) }
    var editingSaleId by remember { mutableStateOf<String?>(null) }
    var editingSaleOccurredAt by remember { mutableStateOf<Long?>(null) }
    var pendingCancelId by remember { mutableStateOf<String?>(null) }
    var requestId by rememberSaveable(workspace.id) { mutableStateOf(UUID.randomUUID().toString()) }
    val lines = remember(workspace.id) { mutableStateListOf<SaleLineUi>() }

    val products by remember(workspace.id, productQuery) {
        viewModel.searchProducts(workspace.id, productQuery)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val sales by remember(workspace.id, historySearch) {
        viewModel.observeSales(workspace.id, historySearch)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val selectedSale = sales.firstOrNull { it.id == selectedSaleId }
    val saleLines by remember(workspace.id, selectedSaleId) {
        selectedSaleId?.let { viewModel.observeSaleLines(workspace.id, it) }
            ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    fun addProduct(product: ProductEntity) {
        if (lines.any { it.product.id == product.id }) {
            feedback = context.getString(R.string.sale_duplicate_product)
            feedbackIsError = true
        } else {
            lines.add(SaleLineUi(product, "1", ""))
            feedback = null
            feedbackIsError = false
        }
        productQuery = ""
        showProductResults = false
    }

    fun parseLine(line: SaleLineUi): SaleLineDraft? = runCatching {
        SaleLineDraft(
            productId = line.product.id,
            quantityMilli = QuantityAmount.parseMilliUnits(line.quantity),
            unitPriceMinor = MoneyAmount.parseMinorUnits(line.unitPrice)
        )
    }.getOrNull()

    fun currentDraftInputs() = lines.map {
        SaleDraftLineInput(it.product.id, it.quantity, it.unitPrice)
    }

    fun persistCurrentDraft() {
        if (!draftLoaded || editingSaleId != null) return
        viewModel.saveDraft(workspace.id, requestId, customerName, note, currentDraftInputs()) { result ->
            result.onFailure { feedback = context.getString(R.string.sale_save_error); feedbackIsError = true }
        }
    }

    LaunchedEffect(workspace.id) {
        viewModel.loadDraft(workspace.id) { result ->
            result.onSuccess { draft ->
                if (draft != null) {
                    requestId = draft.requestId
                    customerName = draft.customerName
                    note = draft.note
                    lines.clear()
                    lines.addAll(draft.lines.map { SaleLineUi(it.product, it.quantity, it.unitPrice) })
                    feedback = context.getString(R.string.sale_draft_restored)
                    feedbackIsError = false
                }
                draftLoaded = true
            }.onFailure { error ->
                feedback = context.getString(R.string.sale_save_error)
                feedbackIsError = true
                draftLoaded = true
            }
        }
    }

    LaunchedEffect(
        workspace.id, lines.toList(), customerName, note, requestId, draftLoaded, isSaving
    ) {
        if (draftLoaded && !isSaving && editingSaleId == null) {
            delay(450)
            viewModel.saveDraft(workspace.id, requestId, customerName, note, currentDraftInputs()) { result ->
                result.onFailure { feedback = context.getString(R.string.sale_save_error); feedbackIsError = true }
            }
        }
    }

    BackHandler(enabled = true) {
        persistCurrentDraft()
        onBack()
    }

    // LazyColumn must consume an immutable snapshot: the editable draft list can be
    // cleared/replaced by save and restore callbacks while lazy keys are being resolved.
    val lineItems = lines.toList()
    val drafts = lineItems.map(::parseLine)
    val validDrafts = drafts.filterNotNull()
    val totalMinor = runCatching {
        validDrafts.fold(0L) { total, line ->
            Math.addExact(total, PurchaseMath.calculateLineTotal(line.quantityMilli, line.unitPriceMinor))
        }
    }.getOrNull()
    val formValid = lines.isNotEmpty() && validDrafts.size == lines.size && totalMinor != null

    Scaffold(
        topBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                TextButton(onClick = { persistCurrentDraft(); onBack() }) { Text(stringResource(R.string.back)) }
                Text(stringResource(R.string.sale_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(workspace.name + " · " + workspace.currencyCode, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("sale-screen-list"),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(stringResource(if (editingSaleId != null) R.string.sale_edit_title else R.string.sale_new_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = productQuery,
                    onValueChange = { productQuery = it.take(100); showProductResults = true },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.sale_product_search)) },
                    singleLine = true,
                    enabled = draftLoaded
                )
                OutlinedButton(onClick = { showScanner = true }, enabled = draftLoaded, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.sale_scan_code))
                }
            }
            feedback?.let { message ->
                item { Text(message, modifier = Modifier.testTag("sale-feedback"), color = if (feedbackIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (showProductResults && products.isNotEmpty()) {
                items(products, key = { "sale-product-" + it.id }) { product ->
                    Card(
                        onClick = { addProduct(product) },
                        modifier = Modifier.testTag("sale-product-result-${product.id}"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(product.name, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(product.internalCode, product.unit).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            item {
                Text(stringResource(R.string.sale_lines_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            if (lineItems.isEmpty()) {
                item { Text(stringResource(R.string.sale_empty_guidance), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(lineItems, key = { it.product.id }) { line ->
                    val productId = line.product.id
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(line.product.name, fontWeight = FontWeight.SemiBold)
                                TextButton(modifier = Modifier.testTag("sale-remove-line-${line.product.id}"), onClick = { pendingDeleteProductId = line.product.id; showDeleteLineConfirm = true }) { Text(stringResource(R.string.delete)) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = line.quantity,
                                    onValueChange = { value ->
                                        val currentIndex = lines.indexOfFirst { it.product.id == productId }
                                        if (currentIndex >= 0) lines[currentIndex] = line.copy(quantity = value.take(24))
                                    },
                                    modifier = Modifier.weight(1f).testTag("sale-quantity-${line.product.id}"),
                                    label = { Text(stringResource(R.string.quantity)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                                )
                                OutlinedTextField(
                                    value = line.unitPrice,
                                    onValueChange = { value ->
                                        val currentIndex = lines.indexOfFirst { it.product.id == productId }
                                        if (currentIndex >= 0) lines[currentIndex] = line.copy(unitPrice = value.take(24))
                                    },
                                    modifier = Modifier.weight(1f).testTag("sale-unit-price-${line.product.id}"),
                                    label = { Text(stringResource(R.string.sale_unit_price)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                                )
                            }
                            val lineTotal = parseLine(line)?.let {
                                runCatching { PurchaseMath.calculateLineTotal(it.quantityMilli, it.unitPriceMinor) }.getOrNull()
                            }
                            Text(
                                lineTotal?.let { stringResource(R.string.sale_line_total, MoneyAmount.formatMinorUnits(it), workspace.currencyCode) }
                                    ?: stringResource(R.string.sale_invalid_line),
                                color = if (lineTotal == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = customerName,
                    onValueChange = { customerName = it.take(120) },
                    enabled = draftLoaded,
                    modifier = Modifier.fillMaxWidth().testTag("sale-customer-name"),
                    label = { Text(stringResource(R.string.sale_customer_optional)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() })
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(2_000) },
                    enabled = draftLoaded,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.note_optional)) },
                    minLines = 2
                )
            }
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.sale_total), style = MaterialTheme.typography.titleMedium)
                        Text(
                            totalMinor?.let { MoneyAmount.formatMinorUnits(it) + " " + workspace.currencyCode } ?: "—",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Button(
                            onClick = { showConfirmSave = true },
                            modifier = Modifier.fillMaxWidth().testTag("sale-confirm-button"),
                            enabled = draftLoaded && formValid && !isSaving
                        ) { Text(if (isSaving) stringResource(R.string.saving) else stringResource(if (editingSaleId != null) R.string.sale_save_edit else R.string.sale_confirm)) }
                        if (editingSaleId != null) {
                            OutlinedButton(onClick = {
                                editingSaleId = null
                                editingSaleOccurredAt = null
                                lines.clear()
                                customerName = ""
                                note = ""
                                requestId = UUID.randomUUID().toString()
                                feedback = context.getString(R.string.sale_edit_abandoned)
                                feedbackIsError = false
                            }, modifier = Modifier.fillMaxWidth(), enabled = !isSaving) {
                                Text(stringResource(R.string.sale_edit_cancel))
                            }
                        }
                    }
                }
            }
            item {
                Text(stringResource(R.string.sale_history_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = historySearch,
                    onValueChange = { historySearch = it.take(100) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.sale_history_search)) },
                    singleLine = true
                )
            }
            if (sales.isEmpty()) {
                item { Text(stringResource(R.string.sale_no_history), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(sales, key = { it.id }) { sale ->
                    Card(
                        onClick = { selectedSaleId = sale.id },
                        modifier = Modifier.testTag("sale-history-${sale.id}"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(sale.customerName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.sale_customer_unspecified), fontWeight = FontWeight.SemiBold)
                                Text(MoneyAmount.formatMinorUnits(sale.amountMinor) + " " + workspace.currencyCode, fontWeight = FontWeight.Bold)
                            }
                            Text(formatSaleDate(sale.occurredAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (sale.isVoided) Text(stringResource(R.string.sale_cancelled), color = MaterialTheme.colorScheme.error)
                            sale.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }

    if (showScanner) {
        Dialog(onDismissRequest = { showScanner = false }) {
            Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 4.dp) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.sale_scan_code), style = MaterialTheme.typography.titleLarge)
                    OfflineBarcodeScanner(
                        onCodeDetected = { code: ScannedProductCode ->
                            showScanner = false
                            viewModel.lookupProductByCode(workspace.id, code.value) { result ->
                                result.onSuccess { product ->
                                    if (product == null) { feedback = context.getString(R.string.sale_unknown_code); feedbackIsError = true }
                                    else addProduct(product)
                                }.onFailure { feedback = context.getString(R.string.sale_lookup_error); feedbackIsError = true }
                            }
                        },
                        onManualEntryRequested = {
                            showScanner = false
                            showProductResults = true
                            productQuery = ""
                        }
                    )
                    TextButton(onClick = { showScanner = false }) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }

    if (showConfirmSave) {
        AlertDialog(
            modifier = Modifier.testTag("sale-confirm-dialog"),
            onDismissRequest = { showConfirmSave = false },
            title = { Text(
                stringResource(if (editingSaleId != null) R.string.sale_edit_confirm_title else R.string.sale_confirm_title),
                modifier = Modifier.testTag("sale-confirm-dialog-title")
            ) },
            text = { Text(stringResource(if (editingSaleId != null) R.string.sale_edit_confirm_message else R.string.sale_confirm_message, MoneyAmount.formatMinorUnits(totalMinor ?: 0L), workspace.currencyCode)) },
            confirmButton = {
                Button(onClick = {
                    showConfirmSave = false
                    isSaving = true
                    val originalId = editingSaleId
                    val saveResult: ((Result<com.medcabine.app.data.local.OperationEntity>) -> Unit) = { result ->
                        isSaving = false
                        result.onSuccess { sale ->
                            feedback = context.getString(
                                if (originalId != null) R.string.sale_updated_value else R.string.sale_saved_value,
                                MoneyAmount.formatMinorUnits(sale.amountMinor), workspace.currencyCode
                            )
                            feedbackIsError = false
                            lines.clear()
                            customerName = ""
                            note = ""
                            productQuery = ""
                            showProductResults = false
                            editingSaleId = null
                            editingSaleOccurredAt = null
                            requestId = UUID.randomUUID().toString()
                        }.onFailure { error ->
                            feedback = context.getString(R.string.sale_save_error)
                            feedbackIsError = true
                        }
                    }
                    if (originalId == null) {
                        viewModel.recordSale(
                            workspace.id, validDrafts, System.currentTimeMillis(),
                            customerName, note, requestId, saveResult
                        )
                    } else {
                        viewModel.updateSale(
                            workspace.id, originalId, validDrafts,
                            editingSaleOccurredAt ?: System.currentTimeMillis(),
                            customerName, note, requestId, saveResult
                        )
                    }
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = { TextButton(onClick = { showConfirmSave = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    if (showDeleteLineConfirm && pendingDeleteProductId != null) {
        AlertDialog(
            onDismissRequest = { showDeleteLineConfirm = false; pendingDeleteProductId = null },
            title = { Text(stringResource(R.string.sale_remove_line_title)) },
            text = { Text(stringResource(R.string.sale_remove_line_message)) },
            confirmButton = {
                Button(modifier = Modifier.testTag("sale-remove-line-confirm"), onClick = {
                    val productId = pendingDeleteProductId
                    if (productId != null) {
                        val index = lines.indexOfFirst { it.product.id == productId }
                        if (index >= 0) lines.removeAt(index)
                    }
                    pendingDeleteProductId = null
                    showDeleteLineConfirm = false
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteLineConfirm = false; pendingDeleteProductId = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    selectedSale?.let { sale ->
        AlertDialog(
            onDismissRequest = { selectedSaleId = null },
            title = { Text(stringResource(R.string.sale_details_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text((sale.customerName ?: stringResource(R.string.sale_customer_unspecified)) + " · " + formatSaleDate(sale.occurredAt))
                    saleLines.forEach { line ->
                        Text(
                            line.productName + " — " + QuantityAmount.formatMilliUnits(line.quantityMilli) + " " + line.unit,
                            modifier = Modifier.testTag("sale-detail-line-${line.id}")
                        )
                        Text(
                            MoneyAmount.formatMinorUnits(line.lineTotalMinor) + " " + workspace.currencyCode,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(stringResource(R.string.sale_total) + ": " + MoneyAmount.formatMinorUnits(sale.amountMinor) + " " + workspace.currencyCode, fontWeight = FontWeight.Bold)
                    sale.note?.let { Text(it) }
                    if (sale.isVoided) Text(stringResource(R.string.sale_cancelled), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedSaleId = null }) { Text(stringResource(R.string.close)) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!sale.isVoided) TextButton(
                        modifier = Modifier.testTag("sale-edit-action"),
                        enabled = saleLines.isNotEmpty(),
                        onClick = {
                        val details = saleLines
                        if (details.isEmpty()) {
                            feedback = context.getString(R.string.sale_edit_load_error)
                            feedbackIsError = true
                        } else {
                            viewModel.loadProducts(workspace.id, details.map { it.productId }) { result ->
                                result.onSuccess { loadedProducts ->
                                    val byId = loadedProducts.associateBy { it.id }
                                    val restored = details.mapNotNull { detail ->
                                        byId[detail.productId]?.let { product ->
                                            SaleLineUi(
                                                product,
                                                QuantityAmount.formatMilliUnits(detail.quantityMilli),
                                                MoneyAmount.formatMinorUnits(detail.unitPriceMinor)
                                            )
                                        }
                                    }
                                    if (restored.size != details.size) {
                                        feedback = context.getString(R.string.sale_edit_load_error)
                                        feedbackIsError = true
                                    } else {
                                        lines.clear()
                                        lines.addAll(restored)
                                        customerName = sale.customerName.orEmpty()
                                        note = sale.note.orEmpty()
                                        editingSaleId = sale.id
                                        editingSaleOccurredAt = sale.occurredAt
                                        requestId = UUID.randomUUID().toString()
                                        feedback = context.getString(R.string.sale_edit_loaded)
                                        feedbackIsError = false
                                    }
                                }.onFailure { feedback = context.getString(R.string.sale_edit_load_error); feedbackIsError = true }
                            }
                        }
                        selectedSaleId = null
                    }) { Text(stringResource(if (saleLines.isEmpty()) R.string.loading_more else R.string.edit)) }
                    if (!sale.isVoided) TextButton(onClick = {
                        pendingCancelId = sale.id
                        showCancelConfirm = true
                        selectedSaleId = null
                    }) { Text(stringResource(R.string.sale_cancel_action), color = MaterialTheme.colorScheme.error) }
                }
            }
        )
    }

    if (showCancelConfirm && pendingCancelId != null) {
        AlertDialog(
            onDismissRequest = { showCancelConfirm = false; pendingCancelId = null },
            title = { Text(stringResource(R.string.sale_cancel_title)) },
            text = { Text(stringResource(R.string.sale_cancel_message)) },
            confirmButton = {
                Button(onClick = {
                    val id = pendingCancelId ?: return@Button
                    showCancelConfirm = false
                    pendingCancelId = null
                    viewModel.cancelSale(workspace.id, id) { result ->
                        result.onSuccess { feedback = context.getString(R.string.sale_cancelled_success); feedbackIsError = false }
                            .onFailure { feedback = context.getString(R.string.sale_cancel_error); feedbackIsError = true }
                    }
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = { TextButton(onClick = { showCancelConfirm = false; pendingCancelId = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

private fun formatSaleDate(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))