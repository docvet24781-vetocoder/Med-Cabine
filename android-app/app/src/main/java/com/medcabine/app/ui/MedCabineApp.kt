package com.medcabine.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.medcabine.app.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.WorkspaceNamePolicy
import com.medcabine.app.data.local.WorkspaceEntity

@Composable
fun MedCabineApp(
    viewModel: WorkspaceViewModel,
    catalogueViewModel: CatalogueViewModel,
    purchaseViewModel: PurchaseViewModel,
    paymentViewModel: PaymentViewModel,
    operationEntryViewModel: OperationEntryViewModel,
    operationHistoryViewModel: OperationHistoryViewModel,
    dashboardViewModel: DashboardViewModel,
    inventoryViewModel: InventoryViewModel,
    saleViewModel: SaleViewModel,
    onCreateBackup: () -> Unit = {},
    backupStatus: String? = null,
    onSelectBackupToRestore: () -> Unit = {},
    pendingRestoreDocument: Uri? = null,
    onConfirmRestore: (Uri) -> Unit = {},
    onCancelRestore: () -> Unit = {},
    restoreStatus: String? = null,
    restoreInProgress: Boolean = false,
    onLanguageSelected: (String) -> Unit = {}
) {
    val workspaces by viewModel.workspaces.collectAsStateWithLifecycle()
    var selectedWorkspaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var showCatalogue by rememberSaveable { mutableStateOf(false) }
    var showPurchase by rememberSaveable { mutableStateOf(false) }
    var showPayments by rememberSaveable { mutableStateOf(false) }
    var showOperationEntry by rememberSaveable { mutableStateOf(false) }
    var showOperationHistory by rememberSaveable { mutableStateOf(false) }
    var showDashboard by rememberSaveable { mutableStateOf(false) }
    var showInventory by rememberSaveable { mutableStateOf(false) }
    var showSale by rememberSaveable { mutableStateOf(false) }
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }
    val selectedWorkspace = workspaces.firstOrNull { it.id == selectedWorkspaceId }
        ?: workspaces.firstOrNull()

    val hasOpenScreen = showSale || showInventory || showDashboard || showOperationHistory ||
        showOperationEntry || showPayments || showPurchase || showCatalogue
    BackHandler(enabled = hasOpenScreen) {
        when {
            showSale -> showSale = false
            showInventory -> showInventory = false
            showDashboard -> showDashboard = false
            showOperationHistory -> showOperationHistory = false
            showOperationEntry -> showOperationEntry = false
            showPayments -> showPayments = false
            showPurchase -> showPurchase = false
            showCatalogue -> showCatalogue = false
        }
    }

    if (showSale && selectedWorkspace != null) {
        SaleScreen(workspace = selectedWorkspace, viewModel = saleViewModel, onBack = { showSale = false })
        return
    }

    if (showInventory && selectedWorkspace != null) {
        InventoryScreen(workspace = selectedWorkspace, viewModel = inventoryViewModel, onBack = { showInventory = false })
        return
    }

    if (showDashboard && selectedWorkspace != null) {
        DashboardScreen(workspace = selectedWorkspace, viewModel = dashboardViewModel, onBack = { showDashboard = false })
        return
    }

    if (showOperationHistory && selectedWorkspace != null) {
        OperationHistoryScreen(workspace = selectedWorkspace, viewModel = operationHistoryViewModel, onBack = { showOperationHistory = false })
        return
    }

    if (showOperationEntry && selectedWorkspace != null) {
        OperationEntryScreen(workspace = selectedWorkspace, workspaces = workspaces, viewModel = operationEntryViewModel, onBack = { showOperationEntry = false })
        return
    }

    if (showPayments && selectedWorkspace != null) {
        PaymentScreen(workspace = selectedWorkspace, viewModel = paymentViewModel, onBack = { showPayments = false })
        return
    }

    if (showPurchase && selectedWorkspace != null) {
        PurchaseScreen(
            workspace = selectedWorkspace,
            viewModel = purchaseViewModel,
            onBack = { showPurchase = false }
        )
        return
    }

    if (showCatalogue && selectedWorkspace != null) {
        CatalogueScreen(
            workspace = selectedWorkspace,
            viewModel = catalogueViewModel,
            onBack = { showCatalogue = false }
        )
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.size(46.dp),
                    shape = RoundedCornerShape(15.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.AccountBalanceWallet,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                }
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text("Med-Cabine", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.app_tagline),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                TextButton(onClick = { showLanguageDialog = true }) {
                    Text(stringResource(R.string.language))
                }
            }
        }
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(contentPadding).testTag("workspace-home-list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(stringResource(R.string.greeting), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.choose_or_create_workspace),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (selectedWorkspace == null) {
                item { EmptyStartCard(onCreate = { showCreateDialog = true }) }
            } else {
                item {
                    WorkspaceOverviewCard(
                        workspace = selectedWorkspace,
                        onAddAnother = { showCreateDialog = true },
                        onOpenCatalogue = { showCatalogue = true },
                        onOpenPurchase = { showPurchase = true },
                        onOpenSale = { showSale = true },
                        onOpenPayments = { showPayments = true },
                        onOpenOperations = { showOperationEntry = true },
                        onOpenHistory = { showOperationHistory = true },
                        onOpenDashboard = { showDashboard = true },
                        onOpenInventory = { showInventory = true },
                        onCreateBackup = onCreateBackup,
                        backupStatus = backupStatus,
                        onSelectBackupToRestore = onSelectBackupToRestore,
                        restoreStatus = restoreStatus,
                        restoreInProgress = restoreInProgress
                    )
                }
                item {
                    Text(stringResource(R.string.your_workspaces), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                items(workspaces, key = { it.id }) { workspace ->
                    WorkspaceRow(
                        workspace = workspace,
                        selected = workspace.id == selectedWorkspace.id,
                        onSelect = { selectedWorkspaceId = workspace.id }
                    )
                }
                item {
                    OutlinedButton(onClick = { showCreateDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text(stringResource(R.string.create_another_workspace))
                    }
                }
            }
        }
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text(stringResource(R.string.choose_language)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { showLanguageDialog = false; onLanguageSelected("ar") }, modifier = Modifier.fillMaxWidth().testTag("language-option-ar")) { Text("العربية") }
                    TextButton(onClick = { showLanguageDialog = false; onLanguageSelected("fr") }, modifier = Modifier.fillMaxWidth().testTag("language-option-fr")) { Text("Français") }
                    TextButton(onClick = { showLanguageDialog = false; onLanguageSelected("en") }, modifier = Modifier.fillMaxWidth().testTag("language-option-en")) { Text("English") }
                    TextButton(onClick = { showLanguageDialog = false; onLanguageSelected("system") }, modifier = Modifier.fillMaxWidth().testTag("language-option-system")) { Text(stringResource(R.string.system_language)) }
                }
            },
            confirmButton = { TextButton(onClick = { showLanguageDialog = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    if (showCreateDialog) {
        CreateWorkspaceDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { name ->
                viewModel.createWorkspace(name) { id ->
                    selectedWorkspaceId = id
                    showCreateDialog = false
                }
            }
        )
    }

    pendingRestoreDocument?.let { document ->
        AlertDialog(
            onDismissRequest = onCancelRestore,
            title = { Text(stringResource(R.string.restore_confirm_title)) },
            text = { Text(stringResource(R.string.restore_confirm_message)) },
            confirmButton = {
                Button(
                    onClick = { onConfirmRestore(document) },
                    enabled = !restoreInProgress
                ) { Text(stringResource(R.string.restore_backup)) }
            },
            dismissButton = {
                TextButton(onClick = onCancelRestore, enabled = !restoreInProgress) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun EmptyStartCard(onCreate: () -> Unit) {
    ElevatedCard(shape = RoundedCornerShape(26.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                modifier = Modifier.size(76.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.Storefront,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
            Text(stringResource(R.string.first_workspace_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.first_workspace_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onCreate, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(stringResource(R.string.create_first_workspace))
            }
        }
    }
}

@Composable
private fun WorkspaceOverviewCard(
    workspace: WorkspaceEntity,
    onAddAnother: () -> Unit,
    onOpenCatalogue: () -> Unit,
    onOpenPurchase: () -> Unit,
    onOpenSale: () -> Unit,
    onOpenPayments: () -> Unit,
    onOpenOperations: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDashboard: () -> Unit,
    onOpenInventory: () -> Unit,
    onCreateBackup: () -> Unit,
    backupStatus: String?,
    onSelectBackupToRestore: () -> Unit,
    restoreStatus: String?,
    restoreInProgress: Boolean
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.active_workspace), modifier = Modifier.testTag("active-workspace-label"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(workspace.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(
                stringResource(R.string.workspace_overview_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Button(onClick = onOpenPurchase, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(stringResource(R.string.record_purchase))
            }
            OutlinedButton(onClick = onOpenSale, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(stringResource(R.string.sale_title))
            }
            OutlinedButton(onClick = onOpenOperations, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(stringResource(R.string.expenses_income_transfers))
            }
            OutlinedButton(onClick = onOpenInventory, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Storefront, contentDescription = null)
                Text(stringResource(R.string.stock_and_adjustments))
            }
            OutlinedButton(onClick = onOpenDashboard, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Analytics, contentDescription = null)
                Text(stringResource(R.string.dashboard_and_statistics))
            }
            OutlinedButton(onClick = onOpenHistory, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Analytics, contentDescription = null)
                Text(stringResource(R.string.operation_history))
            }
            OutlinedButton(onClick = onOpenPayments, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.AccountBalanceWallet, contentDescription = null)
                Text(stringResource(R.string.manage_payments))
            }
            OutlinedButton(onClick = onOpenCatalogue, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Storefront, contentDescription = null)
                Text(stringResource(R.string.open_catalogue))
            }
            OutlinedButton(onClick = onCreateBackup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.create_backup))
            }
            backupStatus?.let { status ->
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status.startsWith("Échec")) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            OutlinedButton(
                onClick = onSelectBackupToRestore,
                modifier = Modifier.fillMaxWidth(),
                enabled = !restoreInProgress
            ) {
                Text(stringResource(R.string.restore_backup))
            }
            restoreStatus?.let { status ->
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (restoreInProgress || status == stringResource(R.string.restore_success))
                        MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.error
                )
            }
            OutlinedButton(onClick = onAddAnother) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(stringResource(R.string.new_workspace))
            }
        }
    }
}

@Composable
private fun WorkspaceRow(workspace: WorkspaceEntity, selected: Boolean, onSelect: () -> Unit) {
    Surface(
        modifier = Modifier.testTag(
            if (selected) "workspace-selected-row-${workspace.name}"
            else "workspace-row-${workspace.name}"
        ),
        onClick = onSelect,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        tonalElevation = if (selected) 2.dp else 0.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(42.dp),
                shape = RoundedCornerShape(13.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(workspace.name, fontWeight = FontWeight.SemiBold)
                Text(
                    if (selected) stringResource(R.string.workspace_selected) else stringResource(R.string.open_workspace),
                    modifier = Modifier.testTag(if (selected) "workspace-selected-${workspace.name}" else "workspace-open-${workspace.name}"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (selected) {
                Text(stringResource(R.string.active), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CreateWorkspaceDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.create_workspace)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= WorkspaceNamePolicy.MAX_LENGTH) name = it },
                label = { Text(stringResource(R.string.workspace_name)) },
                placeholder = { Text(stringResource(R.string.workspace_name_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
            )
        },
        confirmButton = {
            Button(onClick = { onCreate(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}