package com.medcabine.app.data.backup

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import com.medcabine.app.data.local.DatabaseReplacementOutcome
import com.medcabine.app.data.local.DatabaseSessionController
import com.medcabine.app.data.local.DatabaseSessionDependencies
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readString
import kotlinx.coroutines.runBlocking

/**
 * Debug-only helper process. It dies after an atomic rename and before directory
 * fsync/MOVED persistence so instrumentation can verify recovery across real process death.
 * This component is absent from the release manifest.
 */
class MoveRecoveryProbeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val operationId = intent?.getStringExtra(EXTRA_OPERATION_ID)
        val crashAfterMember = intent?.getIntExtra(EXTRA_CRASH_AFTER_MEMBER, 0) ?: 0
        val instrumentationPid = intent?.getIntExtra(EXTRA_INSTRUMENTATION_PID, -1) ?: -1
        if (operationId == null || runCatching { UUID.fromString(operationId) }.isFailure) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Return START_NOT_STICKY to ActivityManager before running the destructive
        // checkpoint. If we kill this process inside onStartCommand, Android has not
        // yet observed the return value and may recreate the started service with the
        // same MOVE_AND_CRASH intent, replaying setup over a partially moved file set.
        Handler(Looper.getMainLooper()).post {
            val isProductionRestoreWorkflowProbe = action == ACTION_PRODUCTION_RESTORE_WORKFLOW_AFTER_COMMIT_AND_CRASH ||
                action == ACTION_PRODUCTION_RESTORE_WORKFLOW_BEFORE_COMMIT_AND_CRASH
            if (action == ACTION_ROOM_BACKED_ROLLBACK_DURING_MOVE_AND_CRASH) {
                Thread({
                    roomBackedRollbackAndCrash(operationId, instrumentationPid)
                }, "room-backed-rollback-probe").start()
                return@post
            }
            if (action == ACTION_VERIFY_PRODUCTION_RESTORE_STARTUP) {
                Thread({
                    productionRestoreStartupInspection(operationId, instrumentationPid)
                }, "restore-startup-probe").start()
                return@post
            }
            if (isProductionRestoreWorkflowProbe) {
                Thread({
                    productionRestoreWorkflowAndCrash(
                        operationId,
                        instrumentationPid,
                        crashBeforeCommit = action == ACTION_PRODUCTION_RESTORE_WORKFLOW_BEFORE_COMMIT_AND_CRASH
                    )
                }, "restore-workflow-probe").start()
                return@post
            }
            val isRestoreTransactionProbe = action == ACTION_RESTORE_TRANSACTION_AND_CRASH ||
                action == ACTION_RESTORE_TRANSACTION_AFTER_DIRECTORY_FSYNC_AND_CRASH ||
                action == ACTION_RESTORE_TRANSACTION_AFTER_ORIGINAL_MOVED_JOURNAL_AND_CRASH ||
                action == ACTION_RESTORE_TRANSACTION_AFTER_RESTORE_INSTALLED_JOURNAL_AND_CRASH ||
                action == ACTION_RESTORE_TRANSACTION_AFTER_ROLLBACK_STARTED_JOURNAL_AND_CRASH ||
                action == ACTION_RESTORE_TRANSACTION_DURING_ROLLBACK_MOVE_AND_CRASH
            val directoryPrefix = when {
                isRestoreTransactionProbe -> "restore-transaction-probe-"
                action == ACTION_ROOM_VALIDATED_BEFORE_PUBLISH_AND_CRASH -> "room-session-probe-"
                else -> "move-recovery-probe-"
            }
            val directory = File(noBackupFilesDir, directoryPrefix + operationId)
            when (action) {
                ACTION_MOVE_AND_CRASH -> moveAndCrash(
                    directory,
                    operationId,
                    crashAfterMember,
                    instrumentationPid
                )
                ACTION_RECOVER -> recover(directory, operationId, startId)
                ACTION_ROOM_VALIDATED_BEFORE_PUBLISH_AND_CRASH -> roomValidatedBeforePublishAndCrash(
                    directory, operationId, instrumentationPid
                )
                ACTION_RESTORE_TRANSACTION_AND_CRASH,
                ACTION_RESTORE_TRANSACTION_AFTER_DIRECTORY_FSYNC_AND_CRASH,
                ACTION_RESTORE_TRANSACTION_AFTER_ORIGINAL_MOVED_JOURNAL_AND_CRASH,
                ACTION_RESTORE_TRANSACTION_AFTER_RESTORE_INSTALLED_JOURNAL_AND_CRASH,
                ACTION_RESTORE_TRANSACTION_AFTER_ROLLBACK_STARTED_JOURNAL_AND_CRASH,
                ACTION_RESTORE_TRANSACTION_DURING_ROLLBACK_MOVE_AND_CRASH -> restoreTransactionAndCrash(
                    directory,
                    operationId,
                    instrumentationPid,
                    crashCheckpoint = when (action) {
                        ACTION_RESTORE_TRANSACTION_AND_CRASH -> DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE
                        ACTION_RESTORE_TRANSACTION_AFTER_DIRECTORY_FSYNC_AND_CRASH -> DatabaseFileOperationCheckpoint.AFTER_DIRECTORY_FSYNC
                        else -> null
                    },
                    crashAfterJournalPhase = when (action) {
                        ACTION_RESTORE_TRANSACTION_AFTER_ORIGINAL_MOVED_JOURNAL_AND_CRASH -> RestoreJournalPhase.ORIGINAL_MOVED
                        ACTION_RESTORE_TRANSACTION_AFTER_RESTORE_INSTALLED_JOURNAL_AND_CRASH -> RestoreJournalPhase.RESTORE_INSTALLED
                        ACTION_RESTORE_TRANSACTION_AFTER_ROLLBACK_STARTED_JOURNAL_AND_CRASH -> RestoreJournalPhase.ROLLBACK_STARTED
                        else -> null
                    },
                    crashDuringRollbackMove = action == ACTION_RESTORE_TRANSACTION_DURING_ROLLBACK_MOVE_AND_CRASH
                )
                else -> stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun moveAndCrash(
        directory: File,
        operationId: String,
        crashAfterMemberOrdinal: Int,
        instrumentationPid: Int
    ) {
        try {
            if (!directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Could not create process-recovery test directory.")
            }
            val probePid = Process.myPid()
            File(directory, PID_FILE).writeText(probePid.toString())
            if (instrumentationPid <= 0 || probePid == instrumentationPid) {
                throw IOException(
                    "Refusing destructive process-death probe: service PID $probePid " +
                        "does not differ from instrumentation PID $instrumentationPid."
                )
            }
            val sourceName = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                File(directory, sourceName + member.suffix)
                    .writeBytes(byteArrayOf(index.toByte(), 41, 73, 109))
            }
            val snapshot = DatabaseFileSet.inDirectory(directory, sourceName).inspect()
            val initial = DatabaseFileMoveLedger.fromSnapshot(
                operationId,
                sourceName,
                "med-cabine-rollback-$operationId.db",
                snapshot
            )
            val store = DatabaseFileMoveLedgerStore(directory, operationId)
            var completedMemberMoves = 0
            val operations = ScopedDatabaseFileOperations(
                directory = directory,
                operationId = operationId,
                faultInjector = DatabaseFileOperationFaultInjector { checkpoint ->
                    if (checkpoint == DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE) {
                        if (completedMemberMoves == crashAfterMemberOrdinal) {
                            val currentPid = Process.myPid()
                            if (currentPid == instrumentationPid) {
                                throw IOException(
                                    "Refusing to kill instrumentation process $instrumentationPid."
                                )
                            }
                            Process.killProcess(currentPid)
                        }
                        completedMemberMoves += 1
                    }
                }
            )
            DatabaseFileMoveExecutor(operations, store).execute(initial)
            File(directory, ERROR_FILE).writeText("Crash checkpoint was not reached.")
        } catch (failure: Exception) {
            File(directory, ERROR_FILE).writeText(failure.stackTraceToString())
            stopSelf()
        }
    }

    /**
     * Runs the real restore transaction coordinator in this isolated helper process,
     * then terminates immediately after the first original-database member rename.
     * The durable PREPARED journal and MOVE_INTENT ledger must survive that death.
     */
    private fun restoreTransactionAndCrash(
        directory: File,
        operationId: String,
        instrumentationPid: Int,
        crashCheckpoint: DatabaseFileOperationCheckpoint?,
        crashAfterJournalPhase: RestoreJournalPhase?,
        crashDuringRollbackMove: Boolean
    ) {
        try {
            if (!directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Could not create restore-transaction probe directory.")
            }
            val probePid = Process.myPid()
            File(directory, PID_FILE).writeText(probePid.toString())
            if (instrumentationPid <= 0 || probePid == instrumentationPid) {
                throw IOException("Refusing restore transaction probe in the instrumentation process.")
            }

            val liveName = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
            DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                File(directory, liveName + member.suffix)
                    .writeBytes(byteArrayOf(index.toByte(), 11, 29, 47))
                File(directory, stagedName + member.suffix)
                    .writeBytes(byteArrayOf(index.toByte(), 61, 79, 97))
            }

            val killed = AtomicBoolean(false)
            val durableStore = RestoreJournalStore(directory)
            val coordinator = RestoreTransactionCoordinator(
                journalPersistence = run {
                    if (crashAfterJournalPhase == null) {
                        durableStore
                    } else {
                        object : RestoreJournalPersistence {
                            override fun read(): RestoreJournalRecord? = durableStore.read()

                            override fun write(record: RestoreJournalRecord) {
                                durableStore.write(record)
                                if (record.phase == crashAfterJournalPhase &&
                                    killed.compareAndSet(false, true)
                                ) {
                                    val currentPid = Process.myPid()
                                    if (currentPid == instrumentationPid) {
                                        throw IOException("Refusing to kill instrumentation process $instrumentationPid.")
                                    }
                                    Process.killProcess(currentPid)
                                }
                            }

                            override fun clearTerminal(record: RestoreJournalRecord) {
                                durableStore.clearTerminal(record)
                            }
                        }
                    }
                },
                fileOperationsFactory = { scopedOperationId ->
                    ScopedDatabaseFileOperations(
                        directory = directory,
                        operationId = scopedOperationId,
                        faultInjector = DatabaseFileOperationFaultInjector { checkpoint ->
                            val rollbackMoveStarted = crashDuringRollbackMove &&
                                durableStore.read()?.phase == RestoreJournalPhase.FAILED_INSTALL_STAGED &&
                                checkpoint == DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE
                            val ordinaryCheckpoint = crashCheckpoint != null && checkpoint == crashCheckpoint
                            if ((ordinaryCheckpoint || rollbackMoveStarted) && killed.compareAndSet(false, true)) {
                                val currentPid = Process.myPid()
                                if (currentPid == instrumentationPid) {
                                    throw IOException("Refusing to kill instrumentation process $instrumentationPid.")
                                }
                                Process.killProcess(currentPid)
                            }
                        }
                    )
                },
                ledgerPersistenceFactory = { scopedOperationId ->
                    DatabaseFileMoveLedgerStore(directory, scopedOperationId)
                },
                validateDatabase = {
                    // Force the production coordinator down its rollback path. The
                    // candidate and original are byte fixtures, not Room databases.
                    throw IOException("Injected candidate validation failure for rollback process-death probe.")
                }
            )
            runBlocking { coordinator.installStagedCandidate(operationId) }
            File(directory, ERROR_FILE).writeText("Restore transaction crash checkpoint was not reached.")
        } catch (failure: Exception) {
            File(directory, ERROR_FILE).writeText(failure.stackTraceToString())
            stopSelf()
        }
    }


    /**
     * Creates real original and candidate Room databases, starts the production
     * coordinator, rejects the already Room-validated candidate to enter rollback,
     * then dies after the first rollback-to-live atomic rename.
     */
    private fun roomBackedRollbackAndCrash(
        operationId: String,
        instrumentationPid: Int
    ) {
        val isolated = IsolatedRestoreProbeContext(applicationContext, operationId)
        val directory = isolated.databaseDirectory()
        val noBackup = isolated.noBackupFilesDir
        val pidFile = File(noBackup, "room-backed-rollback-probe.pid")
        val checkpointFile = File(noBackup, "room-backed-rollback-checkpoint.txt")
        val errorFile = File(noBackup, "room-backed-rollback-error.txt")
        try {
            var candidateRejected = false
            val probePid = Process.myPid()
            if (instrumentationPid <= 0 || probePid == instrumentationPid) {
                throw IOException("Refusing Room-backed rollback probe in the instrumentation process.")
            }
            pidFile.writeText(probePid.toString())

            val journalStore = RestoreJournalStore(directory)
            val killed = AtomicBoolean(false)
            val coordinator = RestoreTransactionCoordinator(
                journalPersistence = journalStore,
                fileOperationsFactory = { scopedOperationId ->
                    ScopedDatabaseFileOperations(
                        directory = directory,
                        operationId = scopedOperationId,
                        faultInjector = DatabaseFileOperationFaultInjector { checkpoint ->
                            val rollbackMoveStarted =
                                journalStore.read()?.phase == RestoreJournalPhase.FAILED_INSTALL_STAGED &&
                                    checkpoint == DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE
                            if (rollbackMoveStarted && killed.compareAndSet(false, true)) {
                                checkpointFile.writeText(
                                    operationId + "\n" +
                                        RestoreJournalPhase.FAILED_INSTALL_STAGED.name + "\n" +
                                        probePid + "\n" + checkpoint.name
                                )
                                if (Process.myPid() == instrumentationPid) {
                                    throw IOException("Refusing to kill instrumentation process $instrumentationPid.")
                                }
                                Process.killProcess(probePid)
                                throw IOException("Process-death signal returned before rollback helper terminated.")
                            }
                        }
                    )
                },
                ledgerPersistenceFactory = { scopedOperationId ->
                    DatabaseFileMoveLedgerStore(directory, scopedOperationId)
                },
                validateDatabase = { databaseName ->
                    RestoreDatabaseIntegrityValidator.validate(isolated, directory, databaseName)
                    if (databaseName == ScopedDatabaseFileOperations.LIVE_DATABASE_NAME &&
                        !candidateRejected
                    ) {
                        candidateRejected = true
                        throw IOException("Injected post-install rejection after independent Room validation.")
                    }
                }
            )
            runBlocking { coordinator.installStagedCandidate(operationId) }
            errorFile.writeText("Room-backed rollback did not reach its process-death checkpoint.")
        } catch (failure: Exception) {
            errorFile.writeText(failure.stackTraceToString())
            stopSelf()
        }
    }

    /**
     * Exercises the real Room session handoff and dies inside beforePublish: the
     * replacement Room instance has completed DatabaseSessionController's production
     * integrity/schema/foreign-key validation, but the session is not yet published.
     * The isolated database name prevents this probe from touching the user's live DB.
     */
    private fun roomValidatedBeforePublishAndCrash(
        directory: File,
        operationId: String,
        instrumentationPid: Int
    ) {
        try {
            if (!directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Could not create Room session process-death probe directory.")
            }
            val probePid = Process.myPid()
            File(directory, PID_FILE).writeText(probePid.toString())
            if (instrumentationPid <= 0 || probePid == instrumentationPid) {
                throw IOException("Refusing Room session probe in the instrumentation process.")
            }

            val databaseName = "restore-room-probe-$operationId.db"
            val controller = DatabaseSessionController(
                applicationContext,
                DatabaseSessionDependencies(
                    openDatabase = { context ->
                        MedCabineDatabaseFactory.create(context, databaseName)
                    }
                )
            )
            val original = controller.currentSession()
            val sentinel = WorkspaceEntity(
                id = "room-process-death-$operationId",
                name = "Room process-death sentinel",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = 1_800_000_000_000L,
                updatedAt = 1_800_000_000_000L
            )
            runBlocking { original.database.workspaceDao().insert(sentinel) }
            runBlocking { original.operationGate.awaitQuiescence() }
            runBlocking {
                controller.replaceAfterQuiescence(
                    replaceFiles = { DatabaseReplacementOutcome.Installed },
                    beforePublish = { candidate ->
                        // The default dependency has already executed the full production
                        // Room integrity_check, foreign_key_check and schema-version check.
                        if (candidate.session.database.workspaceDao().countActive() != 1) {
                            throw IOException("Room candidate did not retain the process-death sentinel workspace.")
                        }
                        File(directory, ROOM_VALIDATED_FILE).writeText(databaseName + "\n" + sentinel.id)
                        val currentPid = Process.myPid()
                        if (currentPid == instrumentationPid) {
                            throw IOException("Refusing to kill instrumentation process $instrumentationPid.")
                        }
                        Process.killProcess(currentPid)
                    }
                )
            }
            File(directory, ERROR_FILE).writeText("Room beforePublish crash checkpoint was not reached.")
        } catch (failure: Exception) {
            File(directory, ERROR_FILE).writeText(failure.stackTraceToString())
            stopSelf()
        }
    }

    /**
     * Runs the real importer, Room preflight, stager, file coordinator and Room validation.
     * It then dies either before COMMITTED persistence or after the durable COMMITTED write,
     * always before the session controller can publish its new repository graph.
     */
    private fun productionRestoreWorkflowAndCrash(
        operationId: String,
        instrumentationPid: Int,
        crashBeforeCommit: Boolean
    ) {
        val isolated = IsolatedRestoreProbeContext(applicationContext, operationId)
        val directory = isolated.noBackupFilesDir
        val pidFile = File(directory, "production-workflow-probe.pid")
        val checkpointFile = File(directory, "production-workflow-checkpoint.txt")
        val errorFile = File(directory, "production-workflow-error.txt")
        try {
            val probePid = Process.myPid()
            if (instrumentationPid <= 0 || probePid == instrumentationPid) {
                throw IOException("Refusing production restore probe in the instrumentation process.")
            }
            pidFile.writeText(probePid.toString())
            val archive = File(directory, "source-archive-$operationId.bin")
            if (!archive.isFile || archive.length() <= 0L) {
                throw IOException("The isolated production restore archive is missing or empty.")
            }

            val coordinator = RestoreTransactionCoordinator.from(isolated)
            val importer = SafBackupImporter(
                documentStore = BackupInputDocumentStore { uri ->
                    if (uri.scheme != "file" || File(uri.path ?: "").canonicalFile != archive.canonicalFile) {
                        throw IOException("Production restore probe rejected an archive URI outside its isolated input.")
                    }
                    FileInputStream(archive)
                },
                stagingRoot = File(directory, "backup-imports"),
                supportedSchemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION
            )
            val controller = DatabaseSessionController(isolated)
            val workflow = RestoreWorkflow(
                importBackup = importer::importFromDocument,
                validateBackup = BackupRestoreValidator(isolated)::validate,
                stageDatabase = ValidatedRestoreDatabaseStager(isolated)::stage,
                replaceSession = { replaceFiles, beforePublish ->
                    val current = controller.currentSession()
                    current.operationGate.awaitQuiescence()
                    controller.replaceAfterQuiescence(
                        replaceFiles = replaceFiles,
                        beforePublish = { result -> beforePublish(result.outcome) }
                    ).outcome
                },
                installCandidate = coordinator::installStagedCandidate,
                commitCandidate = { outcome ->
                    val journalStore = RestoreJournalStore(isolated.databaseDirectory())
                    if (crashBeforeCommit) {
                        val installed = journalStore.read()
                        if (installed?.phase != RestoreJournalPhase.RESTORE_INSTALLED ||
                            installed.operationId != operationId
                        ) {
                            throw IOException("Room validation completed without a durable RESTORE_INSTALLED journal.")
                        }
                        checkpointFile.writeText(
                            installed.operationId + "\n" + installed.phase.name + "\n" + probePid
                        )
                        if (Process.myPid() == instrumentationPid) {
                            throw IOException("Refusing to kill instrumentation process $instrumentationPid.")
                        }
                        Process.killProcess(probePid)
                    throw IOException("Process-death signal returned before the helper terminated; refusing session publication.")
                    }

                    coordinator.commitAfterSessionValidation(outcome)
                    val committed = journalStore.read()
                    if (committed?.phase != RestoreJournalPhase.COMMITTED ||
                        committed.operationId != operationId
                    ) {
                        throw IOException("Production restore journal did not durably reach COMMITTED.")
                    }
                    checkpointFile.writeText(
                        committed.operationId + "\n" + committed.phase.name + "\n" + probePid
                    )
                    if (Process.myPid() == instrumentationPid) {
                        throw IOException("Refusing to kill instrumentation process $instrumentationPid.")
                    }
                    Process.killProcess(probePid)
                    throw IOException("Process-death signal returned before the helper terminated; refusing session publication.")
                },
                operationIdFactory = { operationId }
            )
            runBlocking { workflow.restore(Uri.fromFile(archive)) }
            errorFile.writeText("Production restore workflow returned without reaching its process-death checkpoint.")
        } catch (failure: Exception) {
            errorFile.writeText(failure.stackTraceToString())
            stopSelf()
        }
    }

    /**
     * Runs startup inspection and, for a terminal COMMITTED journal, independent Room
     * validation from a newly created helper process after the restore process has died.
     * The instrumentation process only reads this process's durable result marker.
     */
    private fun productionRestoreStartupInspection(operationId: String, instrumentationPid: Int) {
        val isolated = IsolatedRestoreProbeContext(applicationContext, operationId)
        val directory = isolated.databaseDirectory()
        val pidFile = File(isolated.noBackupFilesDir, "production-startup-probe.pid")
        val resultFile = File(isolated.noBackupFilesDir, "production-startup-result.txt")
        val errorFile = File(isolated.noBackupFilesDir, "production-startup-error.txt")
        try {
            val probePid = Process.myPid()
            if (instrumentationPid <= 0 || probePid == instrumentationPid) {
                throw IOException("Startup recovery must run outside the instrumentation process.")
            }
            pidFile.writeText(probePid.toString())
            val journal = RestoreJournalStore(directory).read()
                ?: throw IOException("Fresh startup process could not read the durable restore journal.")
            if (journal.operationId != operationId) {
                throw IOException("Fresh startup process found a different restore operation.")
            }
            val validationCalls = java.util.concurrent.atomic.AtomicInteger()
            val decision = runBlocking {
                AndroidRestoreStartupInspector(directory) { databaseName ->
                    validationCalls.incrementAndGet()
                    RestoreDatabaseIntegrityValidator.validate(isolated, directory, databaseName)
                }.inspect()
            }
            val integrity = if (journal.phase == RestoreJournalPhase.COMMITTED) {
                if (decision.journalDecision?.action != RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE ||
                    validationCalls.get() != 1
                ) {
                    throw IOException("Fresh startup did not independently validate the COMMITTED live database.")
                }
                val reopened = MedCabineDatabaseFactory.create(isolated)
                try {
                    runBlocking {
                        if (reopened.readString("PRAGMA integrity_check") != "ok" ||
                            reopened.workspaceDao().getById("after-restore-$operationId") == null ||
                            reopened.workspaceDao().getById("before-restore-$operationId") != null
                        ) {
                            throw IOException("Fresh Room reopen did not contain the restored workspace state.")
                        }
                    }
                    "ok"
                } finally {
                    reopened.close()
                }
            } else if (journal.phase == RestoreJournalPhase.RESTORE_INSTALLED) {
                if (decision.journalDecision?.action != RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE ||
                    validationCalls.get() != 0
                ) {
                    throw IOException("Fresh startup must fail closed without opening Room for RESTORE_INSTALLED.")
                }
                "not-opened"
            } else {
                throw IOException("Unexpected journal phase for production startup probe: ${journal.phase}.")
            }
            resultFile.writeText(
                operationId + "\\n" + journal.phase.name + "\\n" + probePid + "\\n" +
                    decision.journalDecision?.action?.name + "\\n" + validationCalls.get() + "\\n" + integrity
            )
        } catch (failure: Exception) {
            errorFile.writeText(failure.stackTraceToString())
        } finally {
            stopSelf()
        }
    }

    private fun recover(directory: File, operationId: String, startId: Int) {
        try {
            val store = DatabaseFileMoveLedgerStore(directory, operationId)
            val persisted = store.read()
                ?: throw IOException("No durable move ledger survived process death.")
            val recovered = DatabaseFileMoveExecutor(
                ScopedDatabaseFileOperations(directory, operationId),
                store
            ).execute(persisted)
            if (!recovered.isComplete) {
                throw IOException("Recovery returned an incomplete move ledger.")
            }
            File(directory, RESULT_FILE).writeText("COMPLETE")
        } catch (failure: Exception) {
            File(directory, ERROR_FILE).writeText(failure.stackTraceToString())
        } finally {
            stopSelf(startId)
        }
    }

    companion object {
        const val ACTION_MOVE_AND_CRASH = "com.medcabine.app.test.MOVE_AND_CRASH"
        const val ACTION_RECOVER = "com.medcabine.app.test.RECOVER"
        const val ACTION_ROOM_VALIDATED_BEFORE_PUBLISH_AND_CRASH =
            "com.medcabine.app.test.ROOM_VALIDATED_BEFORE_PUBLISH_AND_CRASH"
        const val ACTION_PRODUCTION_RESTORE_WORKFLOW_AFTER_COMMIT_AND_CRASH =
            "com.medcabine.app.test.PRODUCTION_RESTORE_WORKFLOW_AFTER_COMMIT_AND_CRASH"
        const val ACTION_PRODUCTION_RESTORE_WORKFLOW_BEFORE_COMMIT_AND_CRASH =
            "com.medcabine.app.test.PRODUCTION_RESTORE_WORKFLOW_BEFORE_COMMIT_AND_CRASH"
        const val ACTION_VERIFY_PRODUCTION_RESTORE_STARTUP =
            "com.medcabine.app.test.VERIFY_PRODUCTION_RESTORE_STARTUP"
        const val ACTION_ROOM_BACKED_ROLLBACK_DURING_MOVE_AND_CRASH =
            "com.medcabine.app.test.ROOM_BACKED_ROLLBACK_DURING_MOVE_AND_CRASH"
        const val ACTION_RESTORE_TRANSACTION_AND_CRASH = "com.medcabine.app.test.RESTORE_TRANSACTION_AND_CRASH"
        const val ACTION_RESTORE_TRANSACTION_AFTER_DIRECTORY_FSYNC_AND_CRASH =
            "com.medcabine.app.test.RESTORE_TRANSACTION_AFTER_DIRECTORY_FSYNC_AND_CRASH"
        const val ACTION_RESTORE_TRANSACTION_AFTER_ORIGINAL_MOVED_JOURNAL_AND_CRASH =
            "com.medcabine.app.test.RESTORE_TRANSACTION_AFTER_ORIGINAL_MOVED_JOURNAL_AND_CRASH"
        const val ACTION_RESTORE_TRANSACTION_AFTER_RESTORE_INSTALLED_JOURNAL_AND_CRASH =
            "com.medcabine.app.test.RESTORE_TRANSACTION_AFTER_RESTORE_INSTALLED_JOURNAL_AND_CRASH"
        const val ACTION_RESTORE_TRANSACTION_AFTER_ROLLBACK_STARTED_JOURNAL_AND_CRASH =
            "com.medcabine.app.test.RESTORE_TRANSACTION_AFTER_ROLLBACK_STARTED_JOURNAL_AND_CRASH"
        const val ACTION_RESTORE_TRANSACTION_DURING_ROLLBACK_MOVE_AND_CRASH =
            "com.medcabine.app.test.RESTORE_TRANSACTION_DURING_ROLLBACK_MOVE_AND_CRASH"
        const val EXTRA_OPERATION_ID = "operation_id"
        const val EXTRA_CRASH_AFTER_MEMBER = "crash_after_member"
        const val EXTRA_INSTRUMENTATION_PID = "instrumentation_pid"
        const val PID_FILE = "probe.pid"
        const val RESULT_FILE = "recovery-result.txt"
        const val ROOM_VALIDATED_FILE = "room-validated-before-publish.txt"
        const val ERROR_FILE = "recovery-error.txt"
    }
}
