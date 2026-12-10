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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.ProductCodeInput
import com.medcabine.app.data.ProductNamePolicy
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.ui.scanner.OfflineBarcodeScanner
import com.medcabine.app.ui.scanner.ScannedProductCode

@Composable
fun CatalogueScreen(workspace: WorkspaceEntity, viewModel: CatalogueViewModel, onBack: () -> Unit) {
    val productsFlow = remember(workspace.id) { viewModel.observeProducts(workspace.id) }
    val products by productsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var showManualEntry by rememberSaveable { mutableStateOf(false) }
    var manualCode by rememberSaveable { mutableStateOf("") }
    var pendingCode by remember { mutableStateOf<ScannedProductCode?>(null) }
    var matchedProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    fun resolveCode(code: ScannedProductCode) {
        feedback = null
        viewModel.lookupCode(workspace.id, code.value) { result ->
            result.onSuccess { lookup ->
                if (lookup == null) {
                    pendingCode = code
                    showCreateDialog = true
                    feedback = "Code inconnu : associez-le à un nouveau produit."
                } else {
                    matchedProduct = lookup.product
                }
            }.onFailure { error ->
                feedback = error.message ?: "Impossible de rechercher ce code."
            }
        }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onBack) { Text("← Retour aux espaces") }
                Text("Catalogue", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(workspace.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    Button(onClick = { showCreateDialog = true }, modifier = Modifier.weight(1f)) {
                        Text("Ajouter un produit")
                    }
                    OutlinedButton(onClick = { showScanner = true }, modifier = Modifier.weight(1f)) {
                        Text("Scanner")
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
            item {
                Text("Produits (${products.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            if (products.isEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(18.dp)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Catalogue vide", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Ajoutez un produit ou scannez son code pour commencer.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                items(products, key = { it.id }) { product ->
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(product.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Unité : ${product.unit}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    if (showScanner) {
        Dialog(onDismissRequest = { showScanner = false }) {
            Surface(shape = RoundedCornerShape(22.dp), tonalElevation = 4.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Scanner un produit", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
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
                    TextButton(onClick = { showScanner = false }) { Text("Fermer") }
                }
            }
        }
    }

    if (showManualEntry) {
        AlertDialog(
            onDismissRequest = { showManualEntry = false },
            title = { Text("Saisir un code") },
            text = {
                OutlinedTextField(
                    value = manualCode,
                    onValueChange = { if (it.length <= 2048) manualCode = it },
                    label = { Text("Code-barres ou QR") },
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
                ) { Text("Rechercher") }
            },
            dismissButton = { TextButton(onClick = { showManualEntry = false }) { Text("Annuler") } }
        )
    }

    matchedProduct?.let { product ->
        AlertDialog(
            onDismissRequest = { matchedProduct = null },
            title = { Text("Produit reconnu") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(product.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Unité : ${product.unit}")
                    Text("Le code existe déjà dans cet espace.")
                }
            },
            confirmButton = { Button(onClick = { matchedProduct = null }) { Text("OK") } }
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
                        feedback = "Produit « ${product.name} » ajouté au catalogue."
                    }.onFailure { error ->
                        feedback = error.message ?: "Impossible de créer le produit."
                    }
                }
            }
        )
    }
}

@Composable
private fun CreateProductDialog(
    scannedCode: ScannedProductCode?,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onCreate: (String, String) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf("unité") }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nouveau produit") },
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
                    label = { Text("Nom du produit") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                )
                OutlinedTextField(
                    value = unit,
                    onValueChange = { if (it.length <= 30) unit = it },
                    label = { Text("Unité") },
                    singleLine = true
                )
                scannedCode?.let {
                    Text("Code à associer : ${it.value}", style = MaterialTheme.typography.bodySmall)
                    Text("Format : ${it.format}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            ) { Text(if (isSaving) "Enregistrement…" else "Créer") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Annuler") } }
    )
}
