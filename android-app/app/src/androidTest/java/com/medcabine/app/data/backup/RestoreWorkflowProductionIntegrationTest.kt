package com.medcabine.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.MainActivity
import com.medcabine.app.MedCabineApplication
import com.medcabine.app.data.local.DatabaseReplacementOutcome
import com.medcabine.app.data.readString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreWorkflowProductionIntegrationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun productionWorkflowRestoresThroughRoomAndSupportsTwoConsecutiveRestores() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val source = Uri.parse("content://restore-integration/backup")
        val originalSession = application.databaseSessionController.currentSession()
        val originalWorkspaceCount = originalSession.database.workspaceDao().countActive()
        val importRoot = java.io.File(context.noBackupFilesDir, "backup-imports")
        val importEntriesBefore = importRoot.listFiles().orEmpty().map { it.name }.toSet()
        val archive = ByteArrayOutputStream()
        val archiveBytes: ByteArray
        val inputStore: TrackingInputDocumentStore

        try {
            val archiveService = BackupArchiveService(
                snapshotter = RoomOwnedSqliteSnapshotter(originalSession.database, context),
                operationGate = originalSession.operationGate,
                schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                appVersion = "0.1.0"
            )
            archiveService.writeArchive(archive, 1_800_000_000_000L)
            archiveBytes = archive.toByteArray()
            assertTrue("The production Room snapshot must produce a non-empty backup.", archiveBytes.isNotEmpty())
            inputStore = TrackingInputDocumentStore(source, archiveBytes)

            val workflow = RestoreWorkflow.from(context, application, inputStore)

            val firstOutcome = workflow.restore(source)
            assertEquals(DatabaseReplacementOutcome.Installed, firstOutcome)

            val firstRestoredSession = application.databaseSessionController.currentSession()
            assertEquals(originalSession.generation + 1L, firstRestoredSession.generation)
            assertEquals(originalWorkspaceCount, firstRestoredSession.database.workspaceDao().countActive())
            assertEquals("ok", firstRestoredSession.database.readString("PRAGMA integrity_check"))

            val secondOutcome = workflow.restore(source)
            assertEquals(DatabaseReplacementOutcome.Installed, secondOutcome)

            val secondRestoredSession = application.databaseSessionController.currentSession()
            assertEquals(firstRestoredSession.generation + 1L, secondRestoredSession.generation)
            assertEquals(originalWorkspaceCount, secondRestoredSession.database.workspaceDao().countActive())
            assertEquals("ok", secondRestoredSession.database.readString("PRAGMA integrity_check"))
            assertEquals(2, inputStore.openCount.get())
            assertEquals("Every SAF input stream must be closed by the importer.", 2, inputStore.closedCount.get())
            assertTrue("The archive bytes supplied by the read-only document boundary must remain unchanged.",
                archiveBytes.contentEquals(inputStore.originalBytes))
            assertEquals(
                "Imported archive staging directories must be retired after both successful restores.",
                importEntriesBefore,
                importRoot.listFiles().orEmpty().map { it.name }.toSet()
            )

            val databaseDirectory = context.getDatabasePath("med-cabine.db").parentFile!!
            val terminalJournal = RestoreJournalStore(databaseDirectory).read()
            assertNotNull("The successful second restore must retain its durable terminal journal.", terminalJournal)
            assertEquals(RestoreJournalPhase.COMMITTED, terminalJournal?.phase)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun malformedArchiveFailsBeforeQuiescenceAndLeavesLiveRoomSessionUntouched() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val source = Uri.parse("content://restore-integration/malformed-backup")
        val originalSession = application.databaseSessionController.currentSession()
        val originalWorkspaceCount = originalSession.database.workspaceDao().countActive()
        val malformedBytes = ByteArray(128) { (it * 31).toByte() }
        val inputStore = TrackingInputDocumentStore(source, malformedBytes)

        try {
            val workflow = RestoreWorkflow.from(context, application, inputStore)
            var rejected = false
            try {
                workflow.restore(source)
            } catch (_: Exception) {
                rejected = true
            }

            assertTrue("A malformed backup must be rejected during import/preflight.", rejected)
            val currentSession = application.databaseSessionController.currentSession()
            assertEquals("A rejected backup must not publish a new Room session.",
                originalSession.generation, currentSession.generation)
            assertTrue("The original Room session must remain the active instance.",
                originalSession === currentSession)
            assertEquals(originalWorkspaceCount, currentSession.database.workspaceDao().countActive())
            assertEquals("ok", currentSession.database.readString("PRAGMA integrity_check"))
            assertEquals("The importer must open the selected SAF stream once.", 1, inputStore.openCount.get())
            assertEquals("The importer must close its stream after malformed input.", 1, inputStore.closedCount.get())
            assertTrue("The caller-owned malformed document bytes must remain unchanged.",
                malformedBytes.contentEquals(inputStore.originalBytes))
        } finally {
            scenario.close()
        }
    }

    private class TrackingInputDocumentStore(
        private val expectedUri: Uri,
        bytes: ByteArray
    ) : BackupInputDocumentStore {
        val originalBytes = bytes.copyOf()
        val openCount = AtomicInteger()
        val closedCount = AtomicInteger()

        override fun openInputStream(uri: Uri): InputStream {
            assertEquals(expectedUri, uri)
            openCount.incrementAndGet()
            return object : ByteArrayInputStream(originalBytes) {
                override fun close() {
                    closedCount.incrementAndGet()
                    super.close()
                }
            }
        }
    }
}
