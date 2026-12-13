package com.medcabine.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupArchiveServiceTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun writesRoundTrippableArchiveFromRoomSnapshotAndKeepsCallerStreamOpen() = runBlocking {
        val liveName = "archive-service-live-${UUID.randomUUID()}.db".also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val workspace = WorkspaceEntity(
            id = "archive-service-workspace",
            name = "Archive service workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )
        val databaseDirectory = context.getDatabasePath(liveName).parentFile!!
        val snapshotsBefore = snapshotFiles(databaseDirectory)
        val destination = CloseTrackingOutputStream()
        val stagingDirectory = File(context.cacheDir, "backup-archive-${UUID.randomUUID()}")

        try {
            liveDatabase.workspaceDao().insert(workspace)
            val service = BackupArchiveService(
                snapshotter = RoomOwnedSqliteSnapshotter(liveDatabase, context),
                operationGate = DatabaseOperationGate(1L),
                schemaVersion = 7,
                appVersion = "1.0.0"
            )
            val metadata = service.writeArchive(destination, 1_800_000_000_000L)

            assertFalse("Service must not close the caller-owned stream", destination.wasClosed)
            assertTrue("Archive output must not be empty", destination.size() > 0)
            assertEquals("Temporary snapshot files must be cleaned after archive creation", snapshotsBefore, snapshotFiles(databaseDirectory))

            val validated = BackupArchiveCodec.validateAndExtract(
                source = ByteArrayInputStream(destination.toByteArray()),
                stagingDirectory = stagingDirectory,
                supportedSchemaVersion = 7
            )
            assertEquals(metadata, validated.metadata)
            assertTrue(validated.databaseFile.isFile)

            val restoredName = "archive-roundtrip-${UUID.randomUUID()}.db".also(databaseNames::add)
            val restoredFile = context.getDatabasePath(restoredName)
            validated.databaseFile.copyTo(restoredFile)
            val restoredDatabase = MedCabineDatabaseFactory.create(context, restoredName)
            try {
                assertEquals(workspace, restoredDatabase.workspaceDao().getById(workspace.id))
                assertEquals("ok", restoredDatabase.readString("PRAGMA integrity_check"))
            } finally {
                restoredDatabase.close()
            }
        } finally {
            liveDatabase.close()
            stagingDirectory.deleteRecursively()
        }
    }

    @Test
    fun failedArchiveWriteDeletesTemporarySnapshotAndKeepsCallerStreamOpen() = runBlocking {
        val liveName = "archive-service-failure-${UUID.randomUUID()}.db".also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val workspace = WorkspaceEntity(
            id = "archive-failure-workspace",
            name = "Archive failure workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )
        val databaseDirectory = context.getDatabasePath(liveName).parentFile!!
        val snapshotsBefore = snapshotFiles(databaseDirectory)
        val destination = FailingOutputStream()

        try {
            liveDatabase.workspaceDao().insert(workspace)
            val service = BackupArchiveService(
                snapshotter = RoomOwnedSqliteSnapshotter(liveDatabase, context),
                operationGate = DatabaseOperationGate(1L),
                schemaVersion = 7,
                appVersion = "1.0.0"
            )

            var writeFailed = false
            try {
                service.writeArchive(destination, 1_800_000_000_000L)
            } catch (_: IOException) {
                writeFailed = true
            }

            assertTrue("The injected destination failure must reach the caller", writeFailed)
            assertFalse("Service must not close the caller-owned stream after failure", destination.wasClosed)
            assertEquals(
                "Temporary snapshot and SQLite sidecars must be cleaned after archive failure",
                snapshotsBefore,
                snapshotFiles(databaseDirectory)
            )
            assertEquals(
                "Archive failure must not affect the live Room database",
                workspace,
                liveDatabase.workspaceDao().getById(workspace.id)
            )
        } finally {
            liveDatabase.close()
        }
    }

    @Test
    fun activeBackupSnapshotLeaseBlocksDatabaseQuiescenceUntilRoomAccessFinishes() = runBlocking {
        val liveName = "archive-service-lease-${UUID.randomUUID()}.db".also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val gate = DatabaseOperationGate(1L)
        val snapshotStarted = CompletableDeferred<Unit>()
        val allowSnapshotToContinue = CompletableDeferred<Unit>()
        val snapshotter = RoomOwnedSqliteSnapshotter(liveDatabase, context).apply {
            beforeWriterConnectionForTest = {
                snapshotStarted.complete(Unit)
                allowSnapshotToContinue.await()
            }
        }
        val service = BackupArchiveService(
            snapshotter = snapshotter,
            operationGate = gate,
            schemaVersion = 7,
            appVersion = "1.0.0"
        )
        val export = async {
            service.writeArchive(ByteArrayOutputStream(), 1_800_000_000_000L)
        }

        try {
            withTimeout(5_000) { snapshotStarted.await() }
            assertEquals(1, gate.snapshot().activeOperations)

            val quiescence = async(start = CoroutineStart.UNDISPATCHED) {
                gate.awaitQuiescence()
            }
            assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
            assertFalse("Session replacement must wait while the backup is reading Room", quiescence.isCompleted)

            allowSnapshotToContinue.complete(Unit)
            export.await()
            withTimeout(5_000) { quiescence.await() }

            assertEquals(0, gate.snapshot().activeLeases)
            assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        } finally {
            allowSnapshotToContinue.complete(Unit)
            export.cancel()
            liveDatabase.close()
        }
    }

    private fun snapshotFiles(directory: File): Set<String> =
        directory.listFiles()
            .orEmpty()
            .filter { it.name.startsWith("med-cabine-snapshot-") }
            .map { it.name }
            .toSet()

    private class CloseTrackingOutputStream : ByteArrayOutputStream() {
        var wasClosed: Boolean = false
            private set

        override fun close() {
            wasClosed = true
            super.close()
        }
    }

    private class FailingOutputStream : OutputStream() {
        var wasClosed: Boolean = false
            private set

        override fun write(value: Int) {
            throw IOException("Injected archive destination failure.")
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            throw IOException("Injected archive destination failure.")
        }

        override fun close() {
            wasClosed = true
        }
    }
}
