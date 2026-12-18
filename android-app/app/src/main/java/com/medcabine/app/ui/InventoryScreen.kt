package com.medcabine.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.R
import com.medcabine.app.data.local.StockBalanceRow
import com.medcabine.app.data.local.WorkspaceEntity
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import java.util.Date
import java.text.DateFormat

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun InventoryScreen(
    workspace: WorkspaceEntity,
    viewModel: InventoryViewModel,
    onBack: () -> Unit
) {
    var query by rememberSaveable(workspace.id) { mutableStateOf("") }
    var selectedProduct by remember { mutableStateOf<StockBalanceRow?>(null) }
    var historyProduct by remember { mutableStateOf<StockBalanceRow?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val balances by viewModel.observeBalances(workspace.id, query)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.stock_and_adjustments)) },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(workspace.name, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(100) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.stock_search_hint)) }
            )
            feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            if (balances.isEmpty()) {
                Text(stringResource(R.string.stock_no_products), modifier = Modifier.padding(vertical = 20.dp))
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(balances, key = { it.productId }) { row ->
                        Card(shape = RoundedCornerShape(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(row.productName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        stringResource(
                                            R.string.stock_current_quantity,
                                            formatMilli(row.quantityMilli),
                                            row.unit
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    OutlinedButton(onClick = { selectedProduct = row }) {
                                        Text(stringResource(R.string.adjust_stock))
                                    }
                                    TextButton(onClick = { historyProduct = row }) {
                                        Text(stringResource(R.string.stock_movement_history))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    historyProduct?.let { product ->
        MovementHistoryDialog(
            workspaceId = workspace.id,
            product = product,
            viewModel = viewModel,
            onDismiss = { historyProduct = null }
        )
    }

    selectedProduct?.let { product ->
        StockAdjustmentDialog(
            product = product,
            onDismiss = { selectedProduct = null },
            onSubmit = { delta, reason, requestId, onComplete ->
                viewModel.adjustStock(workspace.id, product.productId, delta, reason, requestId) { result ->
                    result.onSuccess { movement ->
                        feedback = context.getString(R.string.stock_adjustment_saved, if (movement.quantityDeltaMilli > 0L) "+" + formatMilli(movement.quantityDeltaMilli) else formatMilli(movement.quantityDeltaMilli))
                        selectedProduct = null
                        onComplete(true)
                    }.onFailure {
                        feedback = context.getString(R.string.stock_adjustment_error)
                        onComplete(false)
                    }
                }
            }
        )
    }
}

@Composable
private fun StockAdjustmentDialog(
    product: StockBalanceRow,
    onDismiss: () -> Unit,
    onSubmit: (Long, String, String, (Boolean) -> Unit) -> Unit
) {
    var quantity by rememberSaveable(product.productId) { mutableStateOf("") }
    var reason by rememberSaveable(product.productId) { mutableStateOf("") }
    var requestId by rememberSaveable(product.productId) { mutableStateOf(UUID.randomUUID().toString()) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.stock_adjustment_title, product.productName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        R.string.stock_current_quantity,
                        formatMilli(product.quantityMilli),
                        product.unit
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedTextField(
                    value = quantity,
                    onValueChange = { quantity = it.take(24); validationError = null },
                    label = { Text(stringResource(R.string.stock_adjustment_quantity_hint)) },
                    supportingText = { Text(stringResource(R.string.stock_adjustment_sign_guidance)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it.take(2_000); validationError = null },
                    label = { Text(stringResource(R.string.stock_adjustment_reason)) }
                )
                validationError?.let { Text(stringResource(R.string.stock_adjustment_invalid), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val delta = parseMilli(quantity)
                if (delta == null || delta == 0L || reason.isBlank()) {
                    validationError = "invalid"
                } else {
                    onSubmit(delta, reason.trim(), requestId) { saved ->
                        if (saved) {
                            quantity = ""
                            reason = ""
                            requestId = UUID.randomUUID().toString()
                        }
                    }
                }
            }, enabled = quantity.isNotBlank() && reason.isNotBlank()) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

private fun parseMilli(raw: String): Long? = runCatching {
    BigDecimal(raw.trim().replace(',', '.'))
        .setScale(3, RoundingMode.UNNECESSARY)
        .movePointRight(3)
        .longValueExact()
}.getOrNull()

private fun formatMilli(value: Long): String =
    BigDecimal.valueOf(value, 3).stripTrailingZeros().toPlainString()



@Composable
private fun MovementHistoryDialog(
    workspaceId: String,
    product: StockBalanceRow,
    viewModel: InventoryViewModel,
    onDismiss: () -> Unit
) {
    val movements by viewModel.observeMovements(workspaceId, product.productId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.stock_movement_history) + " — " + product.productName) },
        text = {
            if (movements.isEmpty()) {
                Text(stringResource(R.string.stock_no_movements))
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(movements, key = { it.id }) { movement ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                movementTypeLabel(movement.movementType),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                stringResource(
                                    R.string.movement_delta_value,
                                    if (movement.quantityDeltaMilli > 0L) "+" + formatMilli(movement.quantityDeltaMilli)
                                    else formatMilli(movement.quantityDeltaMilli),
                                    product.unit
                                ),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                stringResource(
                                    R.string.movement_balance_transition,
                                    formatMilli(movement.quantityBeforeMilli),
                                    formatMilli(movement.quantityAfterMilli),
                                    product.unit
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                            movement.note?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(
                                DateFormat.getDateTimeInstance().format(Date(movement.occurredAt)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        }
    )
}

@Composable
private fun movementTypeLabel(type: String): String = when (type) {
    "PURCHASE" -> stringResource(R.string.movement_purchase)
    "ADJUSTMENT_IN" -> stringResource(R.string.movement_adjustment_in)
    "ADJUSTMENT_OUT" -> stringResource(R.string.movement_adjustment_out)
    else -> type
}
