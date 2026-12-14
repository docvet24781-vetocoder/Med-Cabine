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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end process-death test for the production restore workflow.
 *
 * Every production restore collaborator is bound to an operation-scoped Context whose
 * Room directory is distinct from the application's real database directory.
 */
@RunWith(AndroidJUnit4::class)
class ProductionRestoreWorkflowProcessDeathTest {
    private val context
        get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun processDeathAfterDurableCommittedJournalBeforeSessionPublicationRecoversValidatedLiveDatabase() {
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
        val committedFile = File(isolated.noBackupFilesDir, "production-workflow-committed.txt")
        val errorFile = File(isolated.noBackupFilesDir, "production-workflow-error.txt")

        try {
            assertNotEquals(
                "The isolated Room database path must never resolve to the application's live database.",
                realDatabasePath,
                isolatedDatabasePath
            )
            assertTrue("The isolated database path must stay under its operation-owned root.",
                isolatedDatabasePath.parentFile.canonicalFile.parentFile == root)
            assertTrue("Restore journal and archive staging must stay under the same operation-owned root.",
                isolated.noBackupFilesDir.canonicalFile.parentFile == root)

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
                    appVersion = "process-death-test"
                )
                FileOutputStream(archive).use { output ->
                    runBlocking { archiveService.writeArchive(output, 1_800_000_000_000L) }
                }
            } finally {
                source.close()
            }
            assertTrue("The production archive must be non-empty.", archive.isFile && archive.length() > 0L)

            context.startService(
                Intent(context, MoveRecoveryProbeService::class.java)
                    .setAction(MoveRecoveryProbeService.ACTION_PRODUCTION_RESTORE_WORKFLOW_AFTER_COMMIT_AND_CRASH)
                    .putExtra(MoveRecoveryProbeService.EXTRA_OPERATION_ID, operationId)
                    .putExtra(MoveRecoveryProbeService.EXTRA_INSTRUMENTATION_PID, Process.myPid())
            )

            awaitCondition("Production restore helper did not reach its checkpoint: ${errorFile.takeIf { it.exists() }?.readText()}") {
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
            awaitCondition("Production restore helper did not die after COMMITTED persistence.") {
                activityManager.runningAppProcesses.orEmpty().none { it.pid == helperPid }
            }
            assertTrue("The helper must record its durable COMMITTED checkpoint.", committedFile.isFile)
            val checkpoint = committedFile.readLines()
            assertEquals(operationId, checkpoint.getOrNull(0))
            assertEquals(RestoreJournalPhase.COMMITTED.name, checkpoint.getOrNull(1))
            assertEquals(helperPid.toString(), checkpoint.getOrNull(2))
            assertFalse("The helper must not report an error.", errorFile.exists())

            val databaseDirectory = isolated.databaseDirectory()
            val journal = RestoreJournalStore(databaseDirectory).read()
            assertEquals(operationId, journal?.operationId)
            assertEquals(RestoreJournalPhase.COMMITTED, journal?.phase)
            val rollbackName = checkNotNull(journal).rollbackDatabaseName
            assertTrue(
                "The original database must remain preserved in its operation-scoped rollback file.",
                File(databaseDirectory, rollbackName).isFile
            )
            assertFalse(
                "The installed candidate must no longer remain in staging after the move.",
                File(databaseDirectory, journal.stagedDatabaseName).exists()
            )

            // Run the real Android startup inspector in the instrumentation process after
            // the helper has died. COMMITTED is accepted only after independent Room checks.
            val decision = runBlocking {
                AndroidRestoreStartupInspector(databaseDirectory) { name ->
                    RestoreDatabaseIntegrityValidator.validate(isolated, databaseDirectory, name)
                }.inspect()
            }
            assertEquals(
                RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE,
                decision.journalDecision?.action
            )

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
