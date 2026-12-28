package com.medcabine.app.ui

import com.medcabine.app.R

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.MoneyAmount
import com.medcabine.app.data.PurchaseLineDraft
import com.medcabine.app.data.PurchaseMath
import com.medcabine.app.data.QuantityAmount
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.ui.scanner.OfflineBarcodeScanner
import com.medcabine.app.ui.scanner.ScannedProductCode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private data class PurchaseLineUi(
    val product: ProductEntity,
    val quantity: String,
    val unitPrice: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurchaseScreen(
    workspace: WorkspaceEntity,
    viewModel: PurchaseViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var productQuery by rememberSaveable(workspace.id) { mutableStateOf("") }
    var showProductResults by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var purchaseDateMillis by rememberSaveable { mutableStateOf(System.currentTimeMillis()) }
    var supplierName by rememberSaveable(workspace.id) { mutableStateOf("") }
    var note by rememberSaveable(workspace.id) { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var pendingDeleteProductId by remember { mutableStateOf<String?>(null) }
    var showCreateProductDialog by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var newProductName by rememberSaveable(workspace.id) { mutableStateOf("") }
    var newProductUnit by rememberSaveable(workspace.id) { mutableStateOf(context.getString(R.string.default_unit)) }
    var isCreatingProduct by remember { mutableStateOf(false) }
    var purchaseRequestId by rememberSaveable(workspace.id) { mutableStateOf(UUID.randomUUID().toString()) }
    val lines = remember(workspace.id) { mutableStateListOf<PurchaseLineUi>() }

    val productFlow = remember(workspace.id, productQuery) {
        viewModel.searchProducts(workspace.id, productQuery)
    }
    val products by productFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = purchaseDateMillis)

    fun addProduct(product: ProductEntity) {
        if (lines.any { it.product.id == product.id }) {
            feedback = context.getString(R.string.duplicate_purchase_product)
        } else {
            lines.add(
                PurchaseLineUi(
                    product = product,
                    quantity = "1",
                    unitPrice = product.latestPurchasePriceMinor?.let { MoneyAmount.formatMinorUnits(it) } ?: ""
                )
            )
            feedback = null
        }
        productQuery = ""
        showProductResults = false
    }

    fun updateLine(index: Int, quantity: String? = null, unitPrice: String? = null) {
        val current = lines[index]
        lines[index] = current.copy(
            quantity = quantity ?: current.quantity,
            unitPrice = unitPrice ?: current.unitPrice
        )
    }

    fun parseLine(line: PurchaseLineUi): PurchaseLineDraft? = runCatching {
        PurchaseLineDraft(
            productId = line.product.id,
            quantityMilli = QuantityAmount.parseMilliUnits(line.quantity),
            unitPriceMinor = MoneyAmount.parseMinorUnits(line.unitPrice)
        )
    }.getOrNull()

    val drafts = lines.map { line -> parseLine(line) }
    val validDrafts = drafts.filterNotNull()
    val totalMinor = runCatching {
        validDrafts.fold(0L) { total, draft ->
            Math.addExact(total, PurchaseMath.calculateLineTotal(draft.quantityMilli, draft.unitPriceMinor))
        }
    }.getOrNull()
    val isFormValid = lines.isNotEmpty() && validDrafts.size == lines.size && totalMinor != null

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onBack, enabled = !isSaving) { Text(stringResource(R.string.back)) }
                Text(stringResource(R.string.new_purchase), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(workspace.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("purchase_list"),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.purchase_date), fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(formatPurchaseDate(purchaseDateMillis))
                        }
                        OutlinedTextField(
                            value = supplierName,
                            onValueChange = { supplierName = it.take(120) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.supplier_optional)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words)
                        )
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { showProductResults = !showProductResults },
                        modifier = Modifier.weight(1f),
                        enabled = !isSaving
                    ) { Text(stringResource(if (showProductResults) R.string.hide_products else R.string.add_purchase_line)) }
                    OutlinedButton(
                        onClick = { showScanner = true },
                        modifier = Modifier.weight(1f),
                        enabled = !isSaving
                    ) { Text(stringResource(R.string.scan_code)) }
                }
            }
            if (showProductResults) {
                item {
                    OutlinedTextField(
                        value = productQuery,
                        onValueChange = { productQuery = it.take(100) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.search_product_or_code)) },
                        singleLine = true
                    )
                }
                item {
                    OutlinedButton(
                        onClick = {
                            newProductName = productQuery.trim()
                            newProductUnit = context.getString(R.string.default_unit)
                            showCreateProductDialog = true
                        },
                        enabled = productQuery.isNotBlank() && !isSaving && !isCreatingProduct,
                        modifier = Modifier.fillMaxWidth().testTag("purchase_create_product")
                    ) { Text(stringResource(R.string.create_product_from_purchase)) }
                }
                if (products.isEmpty()) {
                    item {
                        Text(
                            if (productQuery.isBlank()) stringResource(R.string.no_active_products)
                            else stringResource(R.string.no_matching_products),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    items(products, key = { "product-${it.id}" }) { product ->
                        Card(shape = RoundedCornerShape(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(product.name, fontWeight = FontWeight.SemiBold)
                                    Text(stringResource(R.string.unit_value, product.unit), style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        product.latestPurchasePriceMinor?.let {
                                            stringResource(R.string.last_purchase_price_value, MoneyAmount.formatMinorUnits(it), workspace.currencyCode)
                                        } ?: stringResource(R.string.no_previous_purchase_price),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = { addProduct(product) }) { Text(stringResource(R.string.add)) }
                            }
                        }
                    }
                }
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.purchased_products), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.line_count, lines.size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (lines.isEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Text(
                            stringResource(R.string.purchase_empty_guidance),
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                itemsIndexed(lines, key = { _, line -> line.product.id }) { index, line ->
                    val lineTotal = parseLine(line)?.let {
                        runCatching { PurchaseMath.calculateLineTotal(it.quantityMilli, it.unitPriceMinor) }.getOrNull()
                    }
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(line.product.name, fontWeight = FontWeight.SemiBold)
                                    Text(stringResource(R.string.unit_value, line.product.unit), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(
                                    onClick = { pendingDeleteProductId = line.product.id },
                                    enabled = !isSaving,
                                    modifier = Modifier.testTag("purchase_line_delete_${line.product.id}")
                                ) { Text(stringResource(R.string.delete)) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedTextField(
                                    value = line.quantity,
                                    onValueChange = { updateLine(index, quantity = it.take(20)) },
                                    modifier = Modifier.weight(1f),
                                    label = { Text(stringResource(R.string.quantity)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                                )
                                OutlinedTextField(
                                    value = line.unitPrice,
                                    onValueChange = { updateLine(index, unitPrice = it.take(24)) },
                                    modifier = Modifier.weight(1f),
                                    label = { Text(stringResource(R.string.unit_price)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                                )
                            }
                            Text(
                                lineTotal?.let { stringResource(R.string.line_total_value, MoneyAmount.formatMinorUnits(it), workspace.currencyCode) }
                                    ?: stringResource(R.string.invalid_line_values),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (lineTotal == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                            )
                            line.product.latestPurchasePriceMinor?.let { suggested ->
                                Text(
                                    stringResource(R.string.latest_price_recorded_value, MoneyAmount.formatMinorUnits(suggested), workspace.currencyCode),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(2_000) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.note_optional)) },
                    minLines = 2,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                )
            }
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.purchase_total), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            totalMinor?.let { "${MoneyAmount.formatMinorUnits(it)} ${workspace.currencyCode}" } ?: "—",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        if (lines.isNotEmpty() && !isFormValid) {
                            Text(stringResource(R.string.invalid_purchase_lines), color = MaterialTheme.colorScheme.error)
                        }
                        Button(
                            onClick = {
                                val submitted = drafts.filterNotNull()
                                isSaving = true
                                viewModel.recordPurchase(
                                    workspaceId = workspace.id,
                                    lines = submitted,
                                    occurredAt = purchaseDateMillis,
                                    supplierName = supplierName,
                                    note = note,
                                    requestId = purchaseRequestId
                                ) { result ->
                                    isSaving = false
                                    result.onSuccess { purchase ->
                                        feedback = context.getString(R.string.purchase_saved_value, MoneyAmount.formatMinorUnits(purchase.amountMinor), workspace.currencyCode)
                                        lines.clear()
                                        supplierName = ""
                                        note = ""
                                        purchaseRequestId = UUID.randomUUID().toString()
                                        productQuery = ""
                                        showProductResults = false
                                    }.onFailure { error ->
                                        feedback = context.getString(R.string.save_purchase_error)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = isFormValid && !isSaving
                        ) { Text(if (isSaving) stringResource(R.string.saving) else stringResource(R.string.save_purchase)) }
                    }
                }
            }
            feedback?.let { message ->
                item {
                    Text(message, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(4.dp))
                }
            }
        }
    }

    if (showCreateProductDialog) {
        AlertDialog(
            onDismissRequest = { if (!isCreatingProduct) showCreateProductDialog = false },
            title = { Text(stringResource(R.string.add_product)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.create_product_from_purchase_message))
                    OutlinedTextField(
                        value = newProductName,
                        onValueChange = { newProductName = it.take(120) },
                        label = { Text(stringResource(R.string.product_name)) },
                        singleLine = true,
                        modifier = Modifier.testTag("purchase_new_product_name")
                    )
                    OutlinedTextField(
                        value = newProductUnit,
                        onValueChange = { newProductUnit = it.take(30) },
                        label = { Text(stringResource(R.string.unit)) },
                        singleLine = true,
                        modifier = Modifier.testTag("purchase_new_product_unit")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        isCreatingProduct = true
                        viewModel.createProduct(workspace.id, newProductName, newProductUnit) { result ->
                            isCreatingProduct = false
                            result.onSuccess { product ->
                                showCreateProductDialog = false
                                addProduct(product)
                            }.onFailure {
                                feedback = context.getString(R.string.create_product_error)
                            }
                        }
                    },
                    enabled = newProductName.isNotBlank() && !isCreatingProduct,
                    modifier = Modifier.testTag("purchase_create_product_confirm")
                ) { Text(if (isCreatingProduct) stringResource(R.string.saving) else stringResource(R.string.add_product)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateProductDialog = false }, enabled = !isCreatingProduct) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    pendingDeleteProductId?.let { productId ->
        val pendingLine = lines.firstOrNull { it.product.id == productId }
        AlertDialog(
            onDismissRequest = { pendingDeleteProductId = null },
            title = { Text(stringResource(R.string.purchase_line_delete_title)) },
            text = {
                Text(stringResource(
                    R.string.purchase_line_delete_message,
                    pendingLine?.product?.name.orEmpty()
                ))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val index = lines.indexOfFirst { it.product.id == productId }
                        if (index >= 0) lines.removeAt(index)
                        pendingDeleteProductId = null
                    },
                    modifier = Modifier.testTag("purchase_line_delete_confirm")
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProductId = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showScanner) {
        Dialog(onDismissRequest = { showScanner = false }) {
            Surface(shape = RoundedCornerShape(22.dp), tonalElevation = 4.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.scan_product), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    OfflineBarcodeScanner(
                        onCodeDetected = { code: ScannedProductCode ->
                            showScanner = false
                            viewModel.lookupProductByCode(workspace.id, code.value) { result ->
                                result.onSuccess { product ->
                                    if (product == null) {
                                        feedback = context.getString(R.string.unknown_purchase_code)
                                    } else {
                                        addProduct(product)
                                    }
                                }.onFailure { error ->
                                    feedback = context.getString(R.string.purchase_code_lookup_error)
                                }
                            }
                        },
                        onManualEntryRequested = {
                            showScanner = false
                            showProductResults = true
                            productQuery = ""
                            feedback = context.getString(R.string.manual_code_guidance)
                        }
                    )
                    TextButton(onClick = { showScanner = false }) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }

    if (showDatePicker) {
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    purchaseDateMillis = datePickerState.selectedDateMillis ?: purchaseDateMillis
                    showDatePicker = false
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text(stringResource(R.string.cancel)) }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

private fun formatPurchaseDate(millis: Long): String =
    Instant.ofEpochMilli(millis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.getDefault()))
