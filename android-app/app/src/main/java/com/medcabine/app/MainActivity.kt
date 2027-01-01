package com.medcabine.app

import android.os.Bundle
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.medcabine.app.data.InventoryRepository
import com.medcabine.app.data.SaleRepository
import com.medcabine.app.data.backup.BackupArchiveService
import com.medcabine.app.data.backup.BackupArchiveWriter
import com.medcabine.app.data.backup.BackupRestoreValidator
import com.medcabine.app.data.backup.ContentResolverBackupDocumentStore
import com.medcabine.app.data.backup.RoomOwnedSqliteSnapshotter
import com.medcabine.app.data.backup.SafBackupExporter
import com.medcabine.app.ui.InventoryViewModel
import com.medcabine.app.ui.SaleViewModel
import com.medcabine.app.ui.SaleViewModelFactory
import com.medcabine.app.ui.InventoryViewModelFactory
import com.medcabine.app.ui.DashboardViewModel
import com.medcabine.app.ui.DashboardViewModelFactory
import com.medcabine.app.ui.CatalogueViewModel
import com.medcabine.app.ui.CatalogueViewModelFactory
import com.medcabine.app.ui.MedCabineApp
import com.medcabine.app.ui.PurchaseViewModel
import com.medcabine.app.ui.PurchaseViewModelFactory
import com.medcabine.app.ui.PaymentViewModel
import com.medcabine.app.ui.PaymentViewModelFactory
import com.medcabine.app.ui.OperationEntryViewModel
import com.medcabine.app.ui.OperationEntryViewModelFactory
import com.medcabine.app.ui.OperationHistoryViewModel
import com.medcabine.app.ui.OperationHistoryViewModelFactory
import com.medcabine.app.ui.WorkspaceViewModel
import com.medcabine.app.ui.WorkspaceViewModelFactory
import com.medcabine.app.ui.theme.MedCabineTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    private val backupStatus = androidx.compose.runtime.mutableStateOf<String?>(null)
    private val pendingRestoreDocument = androidx.compose.runtime.mutableStateOf<Uri?>(null)
    private val selectRestoreDocument = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { document ->
        if (document != null) pendingRestoreDocument.value = document
    }

    private fun requestRestoreDocument() {
        selectRestoreDocument.launch(arrayOf("application/zip", "application/octet-stream"))
    }
    private val createBackupDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { destination ->
        if (destination == null) {
            backupStatus.value = "Export annulé. Aucune sauvegarde n'a été créée."
        } else {
            lifecycleScope.launch {
                backupStatus.value = "Création de la sauvegarde en cours…"
                try {
                    val app = application as MedCabineApplication
                    val session = app.databaseSessionController.currentSession()
                    val archiveService = BackupArchiveService(
                        snapshotter = RoomOwnedSqliteSnapshotter(session.database, applicationContext),
                        operationGate = session.operationGate,
                        schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                        appVersion = BuildConfig.VERSION_NAME
                    )
                    val exporter = SafBackupExporter(
                        documentStore = ContentResolverBackupDocumentStore(contentResolver),
                        archiveWriter = BackupArchiveWriter { output, createdAt ->
                            archiveService.writeArchive(output, createdAt)
                        }
                    )
                    val metadata = exporter.exportToNewDocument(destination, System.currentTimeMillis())
                    backupStatus.value =
                        "Sauvegarde créée avec succès. Version du schéma : ${metadata.schemaVersion}."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    backupStatus.value = "Échec de la sauvegarde : ${failure.message ?: "erreur inconnue"}"
                }
            }
        }
    }

    private fun requestBackupDocument() {
        createBackupDocument.launch("med-cabine-backup-${System.currentTimeMillis()}.zip")
    }

    private val presentationHost get() = (application as MedCabineApplication).sessionPresentationLifecycleHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        presentationHost.attach(this)

        setContent {
            MedCabineTheme {
                StartupStatusScreen(
                    title = "Vérification de la sécurité",
                    message = "Vérification des fichiers de restauration avant l'ouverture de la base de données…"
                )
            }
        }

        lifecycleScope.launch {
            val app = application as MedCabineApplication
            val decision = try {
                com.medcabine.app.data.backup.AndroidRestoreStartupInspector
                    .from(applicationContext)
                    .inspect()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                com.medcabine.app.data.backup.UnifiedRestoreRecoveryDecision.preserve(
                    "Startup inspection failed: ${failure.message ?: failure.javaClass.simpleName}"
                )
            }

            val startupAction = decision.journalDecision?.action
            val safeTerminalStartup =
                startupAction == com.medcabine.app.data.backup.RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE ||
                    startupAction == com.medcabine.app.data.backup.RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE
            if (decision.route != com.medcabine.app.data.backup.UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT ||
                (startupAction != com.medcabine.app.data.backup.RestoreRecoveryAction.NO_PENDING_RESTORE &&
                    !safeTerminalStartup)
            ) {
                val reason = decision.journalDecision?.reason
                    ?: decision.ledgerDecision?.reason
                    ?: "Recovery evidence is incomplete. All database files have been preserved."
                setContent {
                    MedCabineTheme {
                        StartupStatusScreen(
                            title = "Démarrage sécurisé interrompu",
                            message = "Le démarrage est bloqué car la récupération n'a pas atteint un état sûr. Les fichiers restants sont préservés; une étape de récupération durable peut déjà avoir été exécutée. Ne supprimez aucun fichier.\n\n$reason"
                        )
                    }
                }
                return@launch
            }

            // This is the first permitted Room access in the Activity startup path.
            val session = try {
                app.databaseSessionController.currentSession()
            } catch (failure: Exception) {
                setContent {
                    MedCabineTheme {
                        StartupStatusScreen(
                            title = "Impossible d'ouvrir la base de données",
                            message = "La vérification de restauration est terminée, mais Room n'a pas pu ouvrir une session valide. Aucune opération de réparation automatique n'a été tentée.\\n\\n${failure.message ?: failure.javaClass.simpleName}"
                        )
                    }
                }
                return@launch
            }
            val viewModel = ViewModelProvider(this@MainActivity, WorkspaceViewModelFactory(session.workspaceRepository))
                .get("workspace-${session.generation}", WorkspaceViewModel::class.java)
            val catalogueViewModel = ViewModelProvider(this@MainActivity, CatalogueViewModelFactory(session.catalogueRepository))
                .get("catalogue-${session.generation}", CatalogueViewModel::class.java)
            val purchaseViewModel = ViewModelProvider(this@MainActivity, PurchaseViewModelFactory(session.catalogueRepository, session.operationRepository))
                .get("purchase-${session.generation}", PurchaseViewModel::class.java)
            val paymentViewModel = ViewModelProvider(this@MainActivity, PaymentViewModelFactory(session.operationRepository))
                .get("payment-${session.generation}", PaymentViewModel::class.java)
            val operationEntryViewModel = ViewModelProvider(this@MainActivity, OperationEntryViewModelFactory(session.operationRepository))
                .get("operation-entry-${session.generation}", OperationEntryViewModel::class.java)
            val saleRepository = SaleRepository(
                database = session.database,
                operationDao = session.database.operationDao(),
                productDao = session.database.productDao(),
                stockMovementDao = session.database.stockMovementDao(),
                operationGate = session.operationGate
            )
            val operationHistoryViewModel = ViewModelProvider(
                this@MainActivity,
                OperationHistoryViewModelFactory(session.operationRepository, saleRepository)
            ).get("operation-history-${session.generation}", OperationHistoryViewModel::class.java)
            val dashboardViewModel = ViewModelProvider(this@MainActivity, DashboardViewModelFactory(session.dashboardRepository))
                .get("dashboard-${session.generation}", DashboardViewModel::class.java)
            val inventoryRepository = InventoryRepository(
                database = session.database,
                productDao = session.database.productDao(),
                stockMovementDao = session.database.stockMovementDao(),
                operationGate = session.operationGate
            )
            val inventoryViewModel = ViewModelProvider(this@MainActivity, InventoryViewModelFactory(inventoryRepository))
                .get("inventory-${session.generation}", InventoryViewModel::class.java)

            val saleViewModel = ViewModelProvider(
                this@MainActivity,
                SaleViewModelFactory(session.catalogueRepository, saleRepository)
            ).get("sale-${session.generation}", SaleViewModel::class.java)

            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides presentationHost) {
                    MedCabineTheme {
                        MedCabineApp(
                            viewModel = viewModel,
                            catalogueViewModel = catalogueViewModel,
                            purchaseViewModel = purchaseViewModel,
                            paymentViewModel = paymentViewModel,
                            operationEntryViewModel = operationEntryViewModel,
                            operationHistoryViewModel = operationHistoryViewModel,
                            dashboardViewModel = dashboardViewModel,
                            inventoryViewModel = inventoryViewModel,
                            saleViewModel = saleViewModel,
                            onCreateBackup = { requestBackupDocument() },
                            backupStatus = backupStatus.value,
                            onSelectBackupToRestore = { requestRestoreDocument() },
                            pendingRestoreDocument = pendingRestoreDocument.value,
                            onConfirmRestore = { document ->
                                app.restoreFromDocument(document)
                                pendingRestoreDocument.value = null
                            },
                            onCancelRestore = { pendingRestoreDocument.value = null },
                            restoreStatus = app.restoreStatus.value,
                            restoreInProgress = app.restoreInProgress.value,
                            onLanguageSelected = { language ->
                                AppLocale.save(this@MainActivity, language)
                                recreate()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        presentationHost.detach(this)
        super.onDestroy()
    }
}


@androidx.compose.runtime.Composable
private fun StartupStatusScreen(title: String, message: String) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(
                message,
                modifier = Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}