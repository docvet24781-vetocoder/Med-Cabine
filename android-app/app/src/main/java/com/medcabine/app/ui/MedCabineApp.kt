package com.medcabine.app.ui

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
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
    onCreateBackup: () -> Unit = {},
    backupStatus: String? = null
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
    val selectedWorkspace = workspaces.firstOrNull { it.id == selectedWorkspaceId }
        ?: workspaces.firstOrNull()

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
                        "Gestion claire, comptes séparés",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(contentPadding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Bonjour 👋", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Choisissez un espace ou créez-en un nouveau.",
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
                        onOpenPayments = { showPayments = true },
                        onOpenOperations = { showOperationEntry = true },
                        onOpenHistory = { showOperationHistory = true },
                        onOpenDashboard = { showDashboard = true },
                        onCreateBackup = onCreateBackup,
                        backupStatus = backupStatus
                    )
                }
                item {
                    Text("Vos espaces", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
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
                        Text("  Créer un autre espace")
                    }
                }
            }
        }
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
            Text("Votre premier espace commence ici", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "Créez un espace pour votre commerce, votre vie personnelle ou toute autre activité. Chaque espace gardera ses propres données.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onCreate, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("  Créer mon premier espace")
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
    onOpenPayments: () -> Unit,
    onOpenOperations: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDashboard: () -> Unit,
    onCreateBackup: () -> Unit,
    backupStatus: String?
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("ESPACE ACTIF", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(workspace.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(
                "Enregistrez vos achats et suivez les opérations de cet espace depuis un seul endroit.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Button(onClick = onOpenPurchase, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("  Enregistrer un achat")
            }
            OutlinedButton(onClick = onOpenOperations, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("  Dépenses, revenus et transferts")
            }
            OutlinedButton(onClick = onOpenDashboard, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Analytics, contentDescription = null)
                Text("  Tableau de bord et statistiques")
            }
            OutlinedButton(onClick = onOpenHistory, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Analytics, contentDescription = null)
                Text("  Historique des opérations")
            }
            OutlinedButton(onClick = onOpenPayments, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.AccountBalanceWallet, contentDescription = null)
                Text("  Gérer les versements")
            }
            OutlinedButton(onClick = onOpenCatalogue, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Storefront, contentDescription = null)
                Text("  Ouvrir le catalogue")
            }
            OutlinedButton(onClick = onCreateBackup, modifier = Modifier.fillMaxWidth()) {
                Text("  Créer une sauvegarde")
            }
            backupStatus?.let { status ->
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status.startsWith("Échec")) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            OutlinedButton(onClick = onAddAnother) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("  Nouvel espace")
            }
        }
    }
}

@Composable
private fun WorkspaceRow(workspace: WorkspaceEntity, selected: Boolean, onSelect: () -> Unit) {
    Surface(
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
                    if (selected) "Espace sélectionné" else "Ouvrir cet espace",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (selected) {
                Text("Actif", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CreateWorkspaceDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Créer un espace") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= WorkspaceNamePolicy.MAX_LENGTH) name = it },
                label = { Text("Nom de l'espace") },
                placeholder = { Text("Ex. : Commerce, Personnel…") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
            )
        },
        confirmButton = {
            Button(onClick = { onCreate(name) }, enabled = name.isNotBlank()) { Text("Créer") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } }
    )
}
