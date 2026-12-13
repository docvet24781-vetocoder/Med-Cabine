package com.medcabine.app

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.medcabine.app.data.backup.BackupArchiveService
import com.medcabine.app.data.backup.BackupArchiveWriter
import com.medcabine.app.data.backup.BackupRestoreValidator
import com.medcabine.app.data.backup.ContentResolverBackupDocumentStore
import com.medcabine.app.data.backup.RoomOwnedSqliteSnapshotter
import com.medcabine.app.data.backup.SafBackupExporter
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
    private val backupStatus = androidx.compose.runtime.mutableStateOf<String?>(null)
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

        val session = (application as MedCabineApplication)
            .databaseSessionController
            .currentSession()

        val viewModel = ViewModelProvider(this, WorkspaceViewModelFactory(session.workspaceRepository))
            .get("workspace-${session.generation}", WorkspaceViewModel::class.java)
        val catalogueViewModel = ViewModelProvider(this, CatalogueViewModelFactory(session.catalogueRepository))
            .get("catalogue-${session.generation}", CatalogueViewModel::class.java)
        val purchaseViewModel = ViewModelProvider(this, PurchaseViewModelFactory(session.catalogueRepository, session.operationRepository))
            .get("purchase-${session.generation}", PurchaseViewModel::class.java)
        val paymentViewModel = ViewModelProvider(this, PaymentViewModelFactory(session.operationRepository))
            .get("payment-${session.generation}", PaymentViewModel::class.java)
        val operationEntryViewModel = ViewModelProvider(this, OperationEntryViewModelFactory(session.operationRepository))
            .get("operation-entry-${session.generation}", OperationEntryViewModel::class.java)
        val operationHistoryViewModel = ViewModelProvider(this, OperationHistoryViewModelFactory(session.operationRepository))
            .get("operation-history-${session.generation}", OperationHistoryViewModel::class.java)
        val dashboardViewModel = ViewModelProvider(this, DashboardViewModelFactory(session.dashboardRepository))
            .get("dashboard-${session.generation}", DashboardViewModel::class.java)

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
                        onCreateBackup = { requestBackupDocument() },
                        backupStatus = backupStatus.value
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        presentationHost.detach(this)
        super.onDestroy()
    }
}
