package com.medcabine.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.MainActivity
import com.medcabine.app.MedCabineApplication
import com.medcabine.app.data.local.MedCabineDatabaseSession
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Production-boundary restore acceptance tests for replacement and failed input reads. */
@RunWith(AndroidJUnit4::class)
class RestoreWorkflowAcceptanceBatchTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun productionRestoreReplacesLiveStateWithTheExactBackupSnapshot() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val sessionBefore = application.databaseSessionController.currentSession()
        val timestamp = 1_800_000_000_000L
        val backupWorkspace = workspace("restore-snapshot-${UUID.randomUUID()}", "Workspace in backup", timestamp)
        val postSnapshotWorkspace = workspace("restore-late-${UUID.randomUUID()}", "Added after backup", timestamp + 1L)
        val source = Uri.parse("content://restore-acceptance/replacement-${UUID.randomUUID()}")

        try {
            sessionBefore.database.workspaceDao().insert(backupWorkspace)
            val bytes = createArchive(sessionBefore, timestamp)
            sessionBefore.database.workspaceDao().insert(postSnapshotWorkspace)
            assertNotNull(sessionBefore.database.workspaceDao().getById(postSnapshotWorkspace.id))

            val input = TrackingInputStore(source, bytes)
            val outcome = RestoreWorkflow.from(context, application, input).restore(source)

            assertEquals(com.medcabine.app.data.local.DatabaseReplacementOutcome.Installed, outcome)
            val restored = application.databaseSessionController.currentSession()
            assertEquals(sessionBefore.generation + 1L, restored.generation)
            assertNotNull(restored.database.workspaceDao().getById(backupWorkspace.id))
            assertEquals(
                "Restore must replace, not merge, records created after the backup snapshot.",
                null,
                restored.database.workspaceDao().getById(postSnapshotWorkspace.id)
            )
            assertEquals("ok", restored.database.readString("PRAGMA integrity_check"))
            assertEquals(1, input.openCount.get())
            assertEquals(1, input.closedCount.get())
            assertTrue(bytes.contentEquals(input.originalBytes))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun productionInputReadFailureClosesStreamAndKeepsCurrentRoomSessionPublished() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val original = application.databaseSessionController.currentSession()
        val originalWorkspaceCount = original.database.workspaceDao().countActive()
        val source = Uri.parse("content://restore-acceptance/read-failure-${UUID.randomUUID()}")
        val input = FailingInputStore(source)
        try {
            var rejected = false
            try {
                RestoreWorkflow.from(context, application, input).restore(source)
            } catch (_: Exception) {
                rejected = true
            }

            assertTrue("A document read failure must reject the restore.", rejected)
            assertSame(
                "A failed import must not replace or republish the active Room session.",
                original,
                application.databaseSessionController.currentSession()
            )
            assertEquals(original.generation, application.databaseSessionController.currentSession().generation)
            assertEquals(originalWorkspaceCount, original.database.workspaceDao().countActive())
            assertEquals("ok", original.database.readString("PRAGMA integrity_check"))
            assertEquals(1, input.openCount.get())
            assertEquals("The importer must close a stream even when reading throws.", 1, input.closedCount.get())
        } finally {
            scenario.close()
        }
    }

    private suspend fun createArchive(
        session: MedCabineDatabaseSession,
        timestamp: Long
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val service = BackupArchiveService(
            snapshotter = RoomOwnedSqliteSnapshotter(session.database, context),
            operationGate = session.operationGate,
            schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
            appVersion = "1.0.0"
        )
        service.writeArchive(output, timestamp)
        return output.toByteArray()
    }

    private fun workspace(id: String, name: String, timestamp: Long) = WorkspaceEntity(
        id = id,
        name = name,
        iconKey = "wallet",
        colorKey = "green",
        currencyCode = "DZD",
        createdAt = timestamp,
        updatedAt = timestamp
    )

    private class TrackingInputStore(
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

    private class FailingInputStore(
        private val expectedUri: Uri
    ) : BackupInputDocumentStore {
        val openCount = AtomicInteger()
        val closedCount = AtomicInteger()

        override fun openInputStream(uri: Uri): InputStream {
            assertEquals(expectedUri, uri)
            openCount.incrementAndGet()
            return object : InputStream() {
                override fun read(): Int = throw IOException("Simulated SAF document read failure")
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    throw IOException("Simulated SAF document read failure")
                override fun close() {
                    closedCount.incrementAndGet()
                }
            }
        }
    }
}
