package com.medcabine.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SafBackupExportFailureIntegrationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()
    private val databaseNames = mutableListOf<String>()
    private val destination = Uri.parse("content://backup-test/failing-integration-document")

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun archiveOutputFailureDeletesSafDocumentAndCleansRoomSnapshot() = runBlocking {
        val databaseName = "saf-export-write-failure-${UUID.randomUUID()}.db"
            .also(databaseNames::add)
        val database = MedCabineDatabaseFactory.create(context, databaseName)
        val directory = context.getDatabasePath(databaseName).parentFile!!
        val snapshotsBefore = snapshotFiles(directory)
        val output = FailingOutputStream()
        val store = TrackingDocumentStore(destination, output)
        val service = archiveService(database)

        try {
            val exporter = SafBackupExporter(store) { stream, timestamp ->
                service.writeArchive(stream, timestamp)
            }

            val failure = org.junit.Assert.assertThrows(IOException::class.java) {
                runBlocking { exporter.exportToNewDocument(destination, 1_800_000_000_000L) }
            }

            assertEquals("Injected archive output failure.", failure.message)
            assertTrue("SAF output stream must be closed after write failure", output.closed)
            assertTrue("Incomplete SAF document must be deleted", store.deleted)
            assertEquals("Room snapshot and SQLite sidecars must be cleaned", snapshotsBefore, snapshotFiles(directory))
        } finally {
            database.close()
        }
    }

    @Test
    fun snapshotCreationFailureDeletesOpenedSafDocumentAndPartialSnapshot() = runBlocking {
        val databaseName = "saf-export-snapshot-failure-${UUID.randomUUID()}.db"
            .also(databaseNames::add)
        val database = MedCabineDatabaseFactory.create(context, databaseName)
        val directory = context.getDatabasePath(databaseName).parentFile!!
        val snapshotsBefore = snapshotFiles(directory)
        val output = TrackingOutputStream()
        val store = TrackingDocumentStore(destination, output)
        val snapshotter = RoomOwnedSqliteSnapshotter(database, context).apply {
            afterVacuumIntoForTest = { throw IOException("Injected post-snapshot validation boundary failure.") }
        }
        val service = BackupArchiveService(
            snapshotter = snapshotter,
            operationGate = DatabaseOperationGate(1L),
            schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
            appVersion = "0.1.0"
        )

        try {
            val exporter = SafBackupExporter(store) { stream, timestamp ->
                service.writeArchive(stream, timestamp)
            }

            val failure = org.junit.Assert.assertThrows(IOException::class.java) {
                runBlocking { exporter.exportToNewDocument(destination, 1_800_000_000_000L) }
            }

            assertEquals("Injected post-snapshot validation boundary failure.", failure.message)
            assertTrue("Opened SAF stream must be closed after snapshot failure", output.closed)
            assertTrue("Opened incomplete SAF document must be deleted", store.deleted)
            assertEquals("Failed Room snapshot and sidecars must be removed", snapshotsBefore, snapshotFiles(directory))
        } finally {
            database.close()
        }
    }

    private fun archiveService(database: com.medcabine.app.data.local.MedCabineDatabase) =
        BackupArchiveService(
            snapshotter = RoomOwnedSqliteSnapshotter(database, context),
            operationGate = DatabaseOperationGate(1L),
            schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
            appVersion = "0.1.0"
        )

    private fun snapshotFiles(directory: File): Set<String> =
        directory.listFiles()
            .orEmpty()
            .filter { it.name.startsWith("med-cabine-snapshot-") }
            .map { it.name }
            .toSet()

    private class TrackingDocumentStore(
        private val expectedDestination: Uri,
        private val output: OutputStream
    ) : BackupDocumentStore {
        var deleted = false
            private set

        override fun openOutputStream(uri: Uri): OutputStream {
            assertEquals(expectedDestination, uri)
            return output
        }

        override fun deleteDocument(uri: Uri) {
            assertEquals(expectedDestination, uri)
            deleted = true
        }
    }

    private open class TrackingOutputStream : ByteArrayOutputStream() {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private class FailingOutputStream : TrackingOutputStream() {
        override fun write(value: Int) {
            throw IOException("Injected archive output failure.")
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            throw IOException("Injected archive output failure.")
        }
    }
}
