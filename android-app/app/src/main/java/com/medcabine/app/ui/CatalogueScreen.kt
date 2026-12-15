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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.items
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.medcabine.app.data.CatalogueLimitReachedException
import com.medcabine.app.data.MAX_PRODUCTS_PER_WORKSPACE
import com.medcabine.app.data.ProductCodeInput
import com.medcabine.app.data.ProductNamePolicy
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.ui.scanner.OfflineBarcodeScanner
import com.medcabine.app.ui.scanner.ScannedProductCode

@Composable
fun CatalogueScreen(workspace: WorkspaceEntity, viewModel: CatalogueViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val productCountFlow = remember(workspace.id) { viewModel.observeProductCount(workspace.id) }
    val productCount by productCountFlow.collectAsStateWithLifecycle(initialValue = 0)
    var searchQuery by rememberSaveable(workspace.id) { mutableStateOf("") }
    var showArchived by rememberSaveable(workspace.id) { mutableStateOf(false) }
    val productsFlow = remember(workspace.id, searchQuery, showArchived) {
        viewModel.pagedCatalogue(workspace.id, searchQuery, showArchived)
    }
    val products = productsFlow.collectAsLazyPagingItems()
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var showManualEntry by rememberSaveable { mutableStateOf(false) }
    var manualCode by rememberSaveable { mutableStateOf("") }
    var pendingCode by remember { mutableStateOf<ScannedProductCode?>(null) }
    var matchedProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var productToEdit by remember { mutableStateOf<ProductEntity?>(null) }
    var productToView by remember { mutableStateOf<ProductEntity?>(null) }
    var productToArchive by remember { mutableStateOf<ProductEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    fun resolveCode(code: ScannedProductCode) {
        feedback = null
        viewModel.lookupCode(workspace.id, code.value) { result ->
            result.onSuccess { lookup ->
                if (lookup == null) {
                    pendingCode = code
                    showCreateDialog = true
                    feedback = context.getString(R.string.unknown_code_message)
                } else {
                    matchedProduct = lookup.product
                }
            }.onFailure { error ->
                feedback = error.message ?: context.getString(R.string.code_lookup_error)
            }
        }
    }

    productToView?.let { product ->
        ProductDetailScreen(
            workspace = workspace,
            product = product,
            viewModel = viewModel,
            onBack = { productToView = null }
        )
        return
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_workspaces)) }
                Text(stringResource(R.string.catalogue_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(workspace.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.catalogue_capacity, productCount, MAX_PRODUCTS_PER_WORKSPACE),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { showCreateDialog = true },
                        modifier = Modifier.weight(1f),
                        enabled = productCount < MAX_PRODUCTS_PER_WORKSPACE
                    ) {
                        Text(stringResource(R.string.add_product))
                    }
                    OutlinedButton(onClick = { showScanner = true }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.scan))
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it.take(100) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.catalogue_search_hint)) },
                    singleLine = true,
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            TextButton(onClick = { searchQuery = "" }) { Text(stringResource(R.string.clear)) }
                        }
                    }
                )
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { showArchived = !showArchived }) {
                        Text(stringResource(if (showArchived) R.string.hide_archived else R.string.show_archived))
                    }
                }
            }
            feedback?.let { message ->
                item {
                    Card(shape = RoundedCornerShape(14.dp)) {
                        Text(message, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            if (products.itemCount == 0) {
                when (val refresh = products.loadState.refresh) {
                    is LoadState.Loading -> item { Text(stringResource(R.string.catalogue_loading), modifier = Modifier.padding(18.dp)) }
                    is LoadState.Error -> item {
                        Column(modifier = Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.catalogue_load_error, refresh.error.localizedMessage ?: stringResource(R.string.unknown_error)))
                            Button(onClick = { products.retry() }) { Text(stringResource(R.string.retry)) }
                        }
                    }
                    is LoadState.NotLoading -> item {
                        Card(shape = RoundedCornerShape(18.dp)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(if (searchQuery.isBlank()) stringResource(R.string.no_products) else stringResource(R.string.no_results), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(if (searchQuery.isBlank()) stringResource(R.string.add_product_or_scan) else stringResource(R.string.try_another_search), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            items(count = products.itemCount, key = { index -> products.peek(index)?.id ?: "catalogue-placeholder-$index" }) { index ->
                val product = products[index]
                if (product != null) {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(product.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text(stringResource(R.string.unit_value, product.unit), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (product.isArchived) Text(stringResource(R.string.archived), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { productToView = product }) { Text(stringResource(R.string.details)) }
                                if (!product.isArchived) {
                                    OutlinedButton(onClick = { productToEdit = product }) { Text(stringResource(R.string.edit)) }
                                    TextButton(onClick = { productToArchive = product }) { Text(stringResource(R.string.archive)) }
                                } else {
                                    Button(onClick = {
                                        isSaving = true
                                        viewModel.setProductArchived(workspace.id, product.id, false) { result ->
                                            isSaving = false
                                            result.onSuccess { feedback = context.getString(R.string.restore_product_success) }
                                                .onFailure { error -> feedback = error.message ?: context.getString(R.string.restore_product_error) }
                                        }
                                    }, enabled = !isSaving) { Text(stringResource(R.string.restore)) }
                                }
                            }
                        }
                    }
                }
            }
            when (val append = products.loadState.append) {
                is LoadState.Loading -> item { Text(stringResource(R.string.loading_more), modifier = Modifier.padding(18.dp)) }
                is LoadState.Error -> item {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center) {
                        Button(onClick = { products.retry() }) { Text(stringResource(R.string.retry_load_more)) }
                    }
                }
                is LoadState.NotLoading -> Unit
            }
        }
    }

    if (showScanner) {
        Dialog(onDismissRequest = { showScanner = false }) {
            Surface(shape = RoundedCornerShape(22.dp), tonalElevation = 4.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.scan_product), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    OfflineBarcodeScanner(
                        onCodeDetected = { code ->
                            showScanner = false
                            resolveCode(code)
                        },
                        onManualEntryRequested = {
                            showScanner = false
                            showManualEntry = true
                        }
                    )
                    TextButton(onClick = { showScanner = false }) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }

    if (showManualEntry) {
        AlertDialog(
            onDismissRequest = { showManualEntry = false },
            title = { Text(stringResource(R.string.enter_code)) },
            text = {
                OutlinedTextField(
                    value = manualCode,
                    onValueChange = { if (it.length <= 2048) manualCode = it },
                    label = { Text(stringResource(R.string.barcode_or_qr)) },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showManualEntry = false
                        resolveCode(ScannedProductCode(manualCode, "UNKNOWN"))
                        manualCode = ""
                    },
                    enabled = manualCode.isNotBlank()
                ) { Text(stringResource(R.string.search)) }
            },
            dismissButton = { TextButton(onClick = { showManualEntry = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    matchedProduct?.let { product ->
        AlertDialog(
            onDismissRequest = { matchedProduct = null },
            title = { Text(stringResource(R.string.recognized_product)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(product.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.unit_value, product.unit))
                    Text(stringResource(R.string.code_already_exists))
                }
            },
            confirmButton = { Button(onClick = { matchedProduct = null }) { Text(stringResource(R.string.ok)) } }
        )
    }

    productToEdit?.let { product ->
        EditProductDialog(
            product = product,
            isSaving = isSaving,
            onDismiss = { if (!isSaving) productToEdit = null },
            onSave = { name, unit ->
                isSaving = true
                viewModel.updateProduct(workspace.id, product.id, name, unit) { result ->
                    isSaving = false
                    result.onSuccess {
                        productToEdit = null
                        feedback = context.getString(R.string.product_updated)
                    }.onFailure { error ->
                        feedback = error.message ?: context.getString(R.string.product_update_error)
                    }
                }
            }
        )
    }

    productToArchive?.let { product ->
        AlertDialog(
            onDismissRequest = { if (!isSaving) productToArchive = null },
            title = { Text(stringResource(R.string.archive_product_title)) },
            text = {
                Text(stringResource(R.string.archive_product_message, product.name))
            },
            confirmButton = {
                Button(
                    onClick = {
                        isSaving = true
                        viewModel.setProductArchived(workspace.id, product.id, true) { result ->
                            isSaving = false
                            result.onSuccess {
                                productToArchive = null
                                feedback = context.getString(R.string.archive_product_success)
                            }.onFailure { error ->
                                feedback = error.message ?: context.getString(R.string.archive_product_error)
                            }
                        }
                    },
                    enabled = !isSaving
                ) { Text(stringResource(R.string.archive)) }
            },
            dismissButton = {
                TextButton(onClick = { productToArchive = null }, enabled = !isSaving) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (showCreateDialog) {
        CreateProductDialog(
            scannedCode = pendingCode,
            isSaving = isSaving,
            onDismiss = {
                if (!isSaving) {
                    showCreateDialog = false
                    pendingCode = null
                }
            },
            onCreate = { name, unit ->
                isSaving = true
                viewModel.createProduct(
                    workspace.id, name, unit,
                    pendingCode?.let { ProductCodeInput(it.value, it.format) }
                ) { result ->
                    isSaving = false
                    result.onSuccess { product ->
                        showCreateDialog = false
                        pendingCode = null
                        feedback = context.getString(R.string.product_added_to_catalogue, product.name)
                    }.onFailure { error ->
                        feedback = if (error is CatalogueLimitReachedException) {
                            context.getString(R.string.catalogue_limit_reached)
                        } else {
                            error.message ?: context.getString(R.string.create_product_error)
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun EditProductDialog(
    product: ProductEntity,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by rememberSaveable(product.id) { mutableStateOf(product.name) }
    var unit by rememberSaveable(product.id) { mutableStateOf(product.unit) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_product_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        if (it.length <= ProductNamePolicy.MAX_LENGTH) {
                            name = it
                            validationError = null
                        }
                    },
                    label = { Text(stringResource(R.string.product_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                )
                OutlinedTextField(
                    value = unit,
                    onValueChange = { if (it.length <= 30) unit = it },
                    label = { Text(stringResource(R.string.unit)) },
                    singleLine = true
                )
                validationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalized = runCatching { ProductNamePolicy.normalize(name) }
                    if (normalized.isSuccess) onSave(normalized.getOrThrow(), unit)
                    else validationError = normalized.exceptionOrNull()?.message
                },
                enabled = !isSaving && name.isNotBlank()
            ) { Text(if (isSaving) stringResource(R.string.saving) else stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun CreateProductDialog(
    scannedCode: ScannedProductCode?,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onCreate: (String, String) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    val defaultUnit = stringResource(R.string.default_unit)
    var unit by rememberSaveable { mutableStateOf(defaultUnit) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_product)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        if (it.length <= ProductNamePolicy.MAX_LENGTH) {
                            name = it
                            validationError = null
                        }
                    },
                    label = { Text(stringResource(R.string.product_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                )
                OutlinedTextField(
                    value = unit,
                    onValueChange = { if (it.length <= 30) unit = it },
                    label = { Text(stringResource(R.string.unit)) },
                    singleLine = true
                )
                scannedCode?.let {
                    Text(stringResource(R.string.code_to_link, it.value), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.format_value, it.format), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                validationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalized = runCatching { ProductNamePolicy.normalize(name) }
                    if (normalized.isSuccess) onCreate(normalized.getOrThrow(), unit)
                    else validationError = normalized.exceptionOrNull()?.message
                },
                enabled = !isSaving && name.isNotBlank()
            ) { Text(if (isSaving) stringResource(R.string.saving) else stringResource(R.string.create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text(stringResource(R.string.cancel)) } }
    )
}
