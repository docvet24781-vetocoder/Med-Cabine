package com.medcabine.app.data.backup

import android.content.Context
import android.net.Uri
import com.medcabine.app.MedCabineApplication
import com.medcabine.app.data.local.DatabaseReplacementOutcome
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Application-scoped orchestration for a restore request.
 *
 * Import, archive validation, migration preflight and durable candidate staging all
 * finish before database quiescence begins. The live Room session is then replaced
 * only through MedCabineApplication's quiescence/session handoff, and the restore
 * journal is committed from its post-validation/pre-publication callback.
 *
 * This class deliberately exposes no UI and never deletes an operation-scoped staged
 * candidate after publication: an uncertain outcome must be reconciled at startup.
 */
class RestoreWorkflow internal constructor(
    private val importBackup: suspend (Uri) -> ImportedBackup,
    private val validateBackup: suspend (ValidatedBackup) -> ValidatedRestoreDatabase,
    private val stageDatabase: suspend (ValidatedRestoreDatabase, String) -> StagedRestoreDatabase,
    private val replaceSession: suspend (
        suspend () -> DatabaseReplacementOutcome,
        suspend (DatabaseReplacementOutcome) -> Unit
    ) -> DatabaseReplacementOutcome,
    private val installCandidate: suspend (String) -> DatabaseReplacementOutcome,
    private val commitCandidate: suspend (DatabaseReplacementOutcome) -> Unit,
    private val operationIdFactory: () -> String = { UUID.randomUUID().toString() }
) {
    private val workflowMutex = Mutex()

    /**
     * Restores from a read-only SAF document URI.
     *
     * The imported archive and migrated preflight copy are closed after the independent
     * operation-scoped staged copy has been published and validated. The staged copy is
     * retained for the durable move protocol and is never cleaned up speculatively.
     */
    suspend fun restore(source: Uri): DatabaseReplacementOutcome = workflowMutex.withLock {
        val operationId = operationIdFactory()
        requireCanonicalOperationId(operationId)

        importBackup(source).use { imported ->
            validateBackup(imported.backup).use { validated ->
                val staged = stageDatabase(validated, operationId)
                if (staged.operationId != operationId ||
                    staged.file.name != ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId) ||
                    !staged.file.isFile
                ) {
                    throw IOException("The staged restore candidate does not match its operation ID or expected file.")
                }
            }
        }

        replaceSession(
            { installCandidate(operationId) },
            { outcome -> commitCandidate(outcome) }
        )
    }

    private fun requireCanonicalOperationId(value: String) {
        val parsed = try {
            UUID.fromString(value)
        } catch (failure: IllegalArgumentException) {
            throw IllegalArgumentException("Restore operation ID must be a UUID.", failure)
        }
        require(parsed.toString() == value) {
            "Restore operation ID must use canonical lowercase UUID form."
        }
    }

    companion object {
        fun from(context: Context, application: MedCabineApplication): RestoreWorkflow {
            val appContext = context.applicationContext
            return from(
                appContext,
                application,
                ContentResolverBackupInputDocumentStore(appContext.contentResolver)
            )
        }

        /**
         * Uses the same production restore pipeline while allowing instrumentation tests
         * to supply bytes through a controlled read-only document boundary.
         */
        internal fun from(
            context: Context,
            application: MedCabineApplication,
            documentStore: BackupInputDocumentStore
        ): RestoreWorkflow = from(context, documentStore, replaceSession = { replaceFiles, beforePublish ->
            application.replaceDatabaseSession(
                replaceFiles = replaceFiles,
                beforePublish = { result -> beforePublish(result.outcome) }
            ).outcome
        })

        /**
         * Builds the production importer, validator, stager and transaction coordinator.
         * The replace-session boundary is injectable only so isolated process-death tests
         * can use a disposable Room directory; the coordinator's durable commit callback
         * remains the same production implementation.
         */
        internal fun from(
            context: Context,
            documentStore: BackupInputDocumentStore,
            replaceSession: suspend (
                suspend () -> DatabaseReplacementOutcome,
                suspend (DatabaseReplacementOutcome) -> Unit
            ) -> DatabaseReplacementOutcome,
            operationIdFactory: () -> String = { UUID.randomUUID().toString() }
        ): RestoreWorkflow {
            val appContext = context.applicationContext
            val importer = SafBackupImporter(
                documentStore = documentStore,
                stagingRoot = java.io.File(appContext.noBackupFilesDir, "backup-imports"),
                supportedSchemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION
            )
            val validator = BackupRestoreValidator(appContext)
            val stager = ValidatedRestoreDatabaseStager(appContext)
            val coordinator = RestoreTransactionCoordinator.from(appContext)

            return RestoreWorkflow(
                importBackup = importer::importFromDocument,
                validateBackup = validator::validate,
                stageDatabase = stager::stage,
                replaceSession = replaceSession,
                installCandidate = coordinator::installStagedCandidate,
                commitCandidate = coordinator::commitAfterSessionValidation,
                operationIdFactory = operationIdFactory
            )
        }
    }
}
