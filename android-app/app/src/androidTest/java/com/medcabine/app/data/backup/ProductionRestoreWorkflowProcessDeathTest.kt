package com.medcabine.app.data.backup

import android.app.ActivityManager
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readString
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end process-death coverage for the production restore workflow.
 *
 * Every production restore collaborator is bound to an operation-scoped Context whose
 * Room directory is distinct from the application's real database directory.
 */
@RunWith(AndroidJUnit4::class)
class ProductionRestoreWorkflowProcessDeathTest {
    private val context
        get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun processDeathDuringRoomBackedRollbackMoveRecoversOriginalDatabase() = runBlocking {
        val operationId = UUID.randomUUID().toString()
        val isolated = IsolatedRestoreProbeContext(context, operationId)
        val root = isolated.rootDirectory()
        val directory = isolated.databaseDirectory()
        val realDatabasePath = context.getDatabasePath(MedCabineDatabaseFactory.DATABASE_NAME).canonicalFile
        val appInventoryBefore = databaseInventory(realDatabasePath)
        val originalWorkspace = workspace("rollback-original-$operationId", "Original Room workspace")
        val failedCandidateWorkspace = workspace("rollback-candidate-$operationId", "Failed candidate workspace")
        val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        val noBackup = isolated.noBackupFilesDir
        val pidFile = File(noBackup, "room-backed-rollback-probe.pid")
        val checkpointFile = File(noBackup, "room-backed-rollback-checkpoint.txt")
        val errorFile = File(noBackup, "room-backed-rollback-error.txt")

        try {
            assertNotEquals(realDatabasePath, isolated.getDatabasePath(MedCabineDatabaseFactory.DATABASE_NAME).canonicalFile)
            val original = MedCabineDatabaseFactory.create(isolated)
            try {
                original.workspaceDao().insert(originalWorkspace)
            } finally {
                original.close()
            }
            val candidate = MedCabineDatabaseFactory.create(isolated, stagedName)
            try {
                candidate.workspaceDao().insert(failedCandidateWorkspace)
            } finally {
                candidate.close()
            }
            assertTrue("The original Room database must be created inside the isolated namespace.",
                isolated.getDatabasePath(MedCabineDatabaseFactory.DATABASE_NAME).isFile)
            assertTrue("The staged Room database must be created inside the isolated namespace.",
                isolated.getDatabasePath(stagedName).isFile)

            context.startService(
                Intent(context, MoveRecoveryProbeService::class.java)
                    .setAction(MoveRecoveryProbeService.ACTION_ROOM_BACKED_ROLLBACK_DURING_MOVE_AND_CRASH)
                    .putExtra(MoveRecoveryProbeService.EXTRA_OPERATION_ID, operationId)
                    .putExtra(MoveRecoveryProbeService.EXTRA_INSTRUMENTATION_PID, Process.myPid())
            )
            awaitCondition("Room-backed rollback helper did not publish its PID: ${errorFile.takeIf { it.exists() }?.readText()}") {
                pidFile.isFile || errorFile.isFile
            }
            assertTrue("Room-backed rollback helper failed: ${errorFile.takeIf { it.exists() }?.readText()}", pidFile.isFile)
            val helperPid = pidFile.readText().trim().toInt()
            assertTrue(helperPid > 0)
            assertNotEquals(Process.myPid(), helperPid)
            val activityManager = context.getSystemService(ActivityManager::class.java)
            awaitCondition("Room-backed rollback helper did not die at the atomic-move checkpoint.") {
                activityManager.runningAppProcesses.orEmpty().none { it.pid == helperPid }
            }
            assertFalse(
                "The debug helper must not restart and replay the interrupted rollback.",
                activityManager.runningAppProcesses.orEmpty().any {
                    it.processName == "${context.packageName}:move_recovery_probe"
                }
            )

            assertFalse("Helper must not report an error: ${errorFile.takeIf { it.exists() }?.readText()}", errorFile.exists())
            val checkpoint = checkpointFile.readLines()
            assertEquals(operationId, checkpoint.getOrNull(0))
            assertEquals(RestoreJournalPhase.FAILED_INSTALL_STAGED.name, checkpoint.getOrNull(1))
            assertEquals(helperPid.toString(), checkpoint.getOrNull(2))
            assertEquals(DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE.name, checkpoint.getOrNull(3))

            val journalStore = RestoreJournalStore(directory)
            val interruptedJournal = checkNotNull(journalStore.read())
            assertEquals(operationId, interruptedJournal.operationId)
            assertEquals(RestoreJournalPhase.FAILED_INSTALL_STAGED, interruptedJournal.phase)
            val rollbackLedger = checkNotNull(
                DatabaseFileMoveLedgerStore(directory, interruptedJournal.rollbackMoveOperationId).read()
            )
            assertEquals(
                DatabaseFileMoveLedger.Status.MOVE_INTENT,
                rollbackLedger.entries.first().status
            )

            // The interrupted move is reconciled from the real on-disk Room database
            // file sets. Re-run the production ledger recovery executor until terminal.
            val stores = mapOf(
                RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to DatabaseFileMoveLedgerStore(directory, interruptedJournal.originalMoveOperationId),
                RestoreMoveLeg.STAGED_TO_LIVE to DatabaseFileMoveLedgerStore(directory, interruptedJournal.installMoveOperationId),
                RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to DatabaseFileMoveLedgerStore(directory, interruptedJournal.failedInstallMoveOperationId),
                RestoreMoveLeg.ROLLBACK_TO_LIVE to DatabaseFileMoveLedgerStore(directory, interruptedJournal.rollbackMoveOperationId)
            )
            val executor = RestoreLedgerRecoveryExecutor(
                journalPersistence = journalStore,
                moveStores = stores,
                fileOperations = ScopedDatabaseFileOperations(directory, operationId)
            )
            var current = interruptedJournal
            repeat(3) {
                if (current.phase != RestoreJournalPhase.ROLLED_BACK) {
                    val recovered = executor.recover(current)
                    assertNotEquals(current, recovered.journal)
                    current = recovered.journal
                }
            }
            assertEquals(RestoreJournalPhase.ROLLED_BACK, current.phase)
            assertEquals(current, journalStore.read())

            RestoreDatabaseIntegrityValidator.validate(
                isolated,
                directory,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            )
            val reopenedOriginal = MedCabineDatabaseFactory.create(isolated)
            try {
                assertEquals("ok", reopenedOriginal.readString("PRAGMA integrity_check"))
                assertEquals(originalWorkspace, reopenedOriginal.workspaceDao().getById(originalWorkspace.id))
                assertEquals(null, reopenedOriginal.workspaceDao().getById(failedCandidateWorkspace.id))
            } finally {
                reopenedOriginal.close()
            }

            // Preserve the rejected candidate for diagnosis; it must remain a valid,
            // independently reopenable Room database in the operation's staging slot.
            RestoreDatabaseIntegrityValidator.validate(isolated, directory, stagedName)
            val preservedCandidate = MedCabineDatabaseFactory.create(isolated, stagedName)
            try {
                assertEquals(
                    failedCandidateWorkspace,
                    preservedCandidate.workspaceDao().getById(failedCandidateWorkspace.id)
                )
            } finally {
                preservedCandidate.close()
            }

            var startupValidationCalls = 0
            val startup = AndroidRestoreStartupInspector(directory) { databaseName ->
                startupValidationCalls++
                RestoreDatabaseIntegrityValidator.validate(isolated, directory, databaseName)
            }.inspect()
            assertEquals(RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE, startup.journalDecision?.action)
            assertEquals(1, startupValidationCalls)
            assertTrue(
                "Rollback-to-live ledger must be complete after recovery.",
                checkNotNull(DatabaseFileMoveLedgerStore(directory, current.rollbackMoveOperationId).read()).isComplete
            )
            assertEquals(
                "The real application database and sidecars must remain unchanged.",
                appInventoryBefore,
                databaseInventory(realDatabasePath)
            )
        } finally {
            val canonicalRoot = root.canonicalFile
            val allowedParent = context.noBackupFilesDir.canonicalFile
            if (canonicalRoot.parentFile == allowedParent &&
                canonicalRoot.name == "restore-workflow-probe-$operationId"
            ) {
                canonicalRoot.deleteRecursively()
            }
        }
    }

    @Test
    fun processDeathAfterDurableCommittedJournalBeforeSessionPublicationRecoversValidatedLiveDatabase() =
        runScenario(crashBeforeCommit = false)

    @Test
    fun processDeathAfterRoomValidationBeforeCommittedJournalKeepsStartupFailClosed() =
        runScenario(crashBeforeCommit = true)

    private fun runScenario(crashBeforeCommit: Boolean) {
        val operationId = UUID.randomUUID().toString()
        val isolated = IsolatedRestoreProbeContext(context, operationId)
        val root = isolated.rootDirectory()
        val realDatabasePath = context.getDatabasePath(MedCabineDatabaseFactory.DATABASE_NAME).canonicalFile
        assertFalse("A new operation must not reuse an earlier probe directory.", root.exists())
        val isolatedDatabasePath = isolated.getDatabasePath(MedCabineDatabaseFactory.DATABASE_NAME).canonicalFile
        val originalAppDatabaseInventory = databaseInventory(realDatabasePath)
        val oldWorkspace = workspace("before-restore-$operationId", "Original workspace")
        val restoredWorkspace = workspace("after-restore-$operationId", "Restored workspace")
        val sourceDatabaseName = "restore-source-$operationId.db"
        val archive = File(isolated.noBackupFilesDir, "source-archive-$operationId.bin")
        val pidFile = File(isolated.noBackupFilesDir, "production-workflow-probe.pid")
        val checkpointFile = File(isolated.noBackupFilesDir, "production-workflow-checkpoint.txt")
        val errorFile = File(isolated.noBackupFilesDir, "production-workflow-error.txt")
        val expectedPhase = if (crashBeforeCommit) {
            RestoreJournalPhase.RESTORE_INSTALLED
        } else {
            RestoreJournalPhase.COMMITTED
        }

        try {
            assertNotEquals(
                "The isolated Room database path must never resolve to the application's live database.",
                realDatabasePath,
                isolatedDatabasePath
            )
            assertTrue(
                "The isolated database path must stay under its operation-owned root.",
                isolatedDatabasePath.parentFile.canonicalFile.parentFile == root
            )
            assertTrue(
                "Restore journal and archive staging must stay under the same operation-owned root.",
                isolated.noBackupFilesDir.canonicalFile.parentFile == root
            )

            val original = MedCabineDatabaseFactory.create(isolated)
            try {
                runBlocking { original.workspaceDao().insert(oldWorkspace) }
            } finally {
                original.close()
            }

            val source = MedCabineDatabaseFactory.create(isolated, sourceDatabaseName)
            try {
                runBlocking { source.workspaceDao().insert(restoredWorkspace) }
                val archiveService = BackupArchiveService(
                    snapshotter = RoomOwnedSqliteSnapshotter(source, isolated),
                    operationGate = DatabaseOperationGate(1L),
                    schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                    appVersion = "1.0.0"
                )
                FileOutputStream(archive).use { output ->
                    runBlocking { archiveService.writeArchive(output, 1_800_000_000_000L) }
                }
            } finally {
                source.close()
            }
            assertTrue("The production archive must be non-empty.", archive.isFile && archive.length() > 0L)

            val action = if (crashBeforeCommit) {
                MoveRecoveryProbeService.ACTION_PRODUCTION_RESTORE_WORKFLOW_BEFORE_COMMIT_AND_CRASH
            } else {
                MoveRecoveryProbeService.ACTION_PRODUCTION_RESTORE_WORKFLOW_AFTER_COMMIT_AND_CRASH
            }
            context.startService(
                Intent(context, MoveRecoveryProbeService::class.java)
                    .setAction(action)
                    .putExtra(MoveRecoveryProbeService.EXTRA_OPERATION_ID, operationId)
                    .putExtra(MoveRecoveryProbeService.EXTRA_INSTRUMENTATION_PID, Process.myPid())
            )

            awaitCondition(
                "Production restore helper did not reach its checkpoint: ${errorFile.takeIf { it.exists() }?.readText()}"
            ) {
                pidFile.isFile || errorFile.isFile
            }
            assertTrue(
                "Production restore helper failed: ${errorFile.takeIf { it.exists() }?.readText()}",
                pidFile.isFile
            )
            val helperPid = pidFile.readText().trim().toInt()
            assertTrue(helperPid > 0)
            assertNotEquals(Process.myPid(), helperPid)

            val activityManager = context.getSystemService(ActivityManager::class.java)
            awaitCondition("Production restore helper did not die at the expected journal checkpoint.") {
                activityManager.runningAppProcesses.orEmpty().none { it.pid == helperPid }
            }
            assertFalse(
                "The debug helper process must not be recreated and replay the destructive restore.",
                activityManager.runningAppProcesses.orEmpty().any {
                    it.processName == "${context.packageName}:move_recovery_probe"
                }
            )
            assertTrue("The helper must record its journal checkpoint.", checkpointFile.isFile)
            val checkpoint = checkpointFile.readLines()
            assertEquals(operationId, checkpoint.getOrNull(0))
            assertEquals(expectedPhase.name, checkpoint.getOrNull(1))
            assertEquals(helperPid.toString(), checkpoint.getOrNull(2))
            assertFalse("The helper must not report an error.", errorFile.exists())

            val databaseDirectory = isolated.databaseDirectory()
            val journal = RestoreJournalStore(databaseDirectory).read()
            assertEquals(operationId, journal?.operationId)
            assertEquals(expectedPhase, journal?.phase)
            val activeJournal = checkNotNull(journal)
            val rollbackFile = File(databaseDirectory, activeJournal.rollbackDatabaseName)
            val liveFile = File(databaseDirectory, MedCabineDatabaseFactory.DATABASE_NAME)
            val stagedFile = File(databaseDirectory, activeJournal.stagedDatabaseName)
            assertTrue(
                "The original database must remain preserved in its operation-scoped rollback file.",
                rollbackFile.isFile
            )
            assertTrue("The installed candidate must remain at the live path.", liveFile.isFile)
            assertFalse("The installed candidate must no longer remain in staging.", stagedFile.exists())

            // The production startup inspector must distinguish the two sides of the
            // Room-validation/COMMITTED boundary and preserve all candidates when commit
            // was not durable. MainActivity permits only terminal journal actions.
            val validationCalls = AtomicInteger()
            val decision = runBlocking {
                AndroidRestoreStartupInspector(databaseDirectory) { name ->
                    validationCalls.incrementAndGet()
                    RestoreDatabaseIntegrityValidator.validate(isolated, databaseDirectory, name)
                }.inspect()
            }
            if (crashBeforeCommit) {
                assertEquals(
                    UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT,
                    decision.route
                )
                assertEquals(
                    RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE,
                    decision.journalDecision?.action
                )
                assertEquals(
                    "A non-terminal RESTORE_INSTALLED journal must not trigger startup Room access.",
                    0,
                    validationCalls.get()
                )
                assertFalse(
                    "A non-terminal action is not one of the safe terminal startup actions.",
                    decision.journalDecision?.action in setOf(
                        RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE,
                        RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE
                    )
                )
                assertTrue("The rollback copy must remain untouched while startup is blocked.", rollbackFile.isFile)
                assertTrue("The uncommitted installed candidate must remain untouched.", liveFile.isFile)
            } else {
                assertEquals(
                    RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE,
                    decision.journalDecision?.action
                )
                assertEquals("COMMITTED startup must independently validate the live Room database.", 1, validationCalls.get())

                val reopened = MedCabineDatabaseFactory.create(isolated)
                try {
                    runBlocking {
                        assertEquals("ok", reopened.readString("PRAGMA integrity_check"))
                        assertEquals(
                            restoredWorkspace,
                            reopened.workspaceDao().getById(restoredWorkspace.id)
                        )
                        assertEquals(null, reopened.workspaceDao().getById(oldWorkspace.id))
                    }
                } finally {
                    reopened.close()
                }
            }

            assertEquals(
                "The credential-protected application database and all of its sidecars must remain byte-for-byte unchanged.",
                originalAppDatabaseInventory,
                databaseInventory(realDatabasePath)
            )
        } finally {
            // Delete only this test's unique namespace, never Context.deleteDatabase() on
            // the application database and never a shared restore directory.
            val canonicalRoot = root.canonicalFile
            val allowedParent = context.noBackupFilesDir.canonicalFile
            if (canonicalRoot.parentFile == allowedParent &&
                canonicalRoot.name == "restore-workflow-probe-$operationId"
            ) {
                canonicalRoot.deleteRecursively()
            }
        }
    }

    private fun workspace(id: String, name: String) = WorkspaceEntity(
        id = id,
        name = name,
        iconKey = "wallet",
        colorKey = "green",
        currencyCode = "DZD",
        createdAt = 1_800_000_000_000L,
        updatedAt = 1_800_000_000_000L
    )

    private fun databaseInventory(database: File): Map<String, String?> =
        listOf("", "-wal", "-shm", "-journal", ".lck").associateWith { suffix ->
            val file = File(database.absolutePath + suffix)
            if (!file.exists()) null
            else MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { byte -> "%02x".format(byte) }
        }

    private fun awaitCondition(
        failureMessage: String,
        timeoutMillis: Long = 20_000,
        condition: () -> Boolean
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        assertTrue(failureMessage, condition())
    }
}
