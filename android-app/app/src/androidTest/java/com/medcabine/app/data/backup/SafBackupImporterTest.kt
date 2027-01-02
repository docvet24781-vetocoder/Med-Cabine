package com.medcabine.app.data.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class SafBackupImporterTest {
    private val source = Uri.parse("content://backup-test/existing-document")

    @Test
    fun importsValidArchiveAndCloseRemovesOnlyPrivateStagingFiles() {
        runBlocking {
            val root = Files.createTempDirectory("saf-import-success").toFile()
            val archive = archiveFor(byteArrayOf(1, 2, 3, 4))
            val store = TrackingInputStore(archive)
            val importer = SafBackupImporter(store, root, 7)

            val imported = importer.importFromDocument(source)
            try {
                assertEquals(source, store.requestedUri)
                assertTrue(store.input.wasClosed)
                assertEquals(7, imported.backup.metadata.schemaVersion)
                assertArrayEquals(byteArrayOf(1, 2, 3, 4), imported.backup.databaseFile.readBytes())
                assertTrue(imported.backup.databaseFile.isFile)
                assertEquals(1, root.listFiles()!!.size)
            } finally {
                imported.close()
            }

            assertEquals(0, root.listFiles()!!.size)
            root.deleteRecursively()
        }
    }

    @Test
    fun malformedArchiveClosesInputAndDeletesPartialStagingDirectory() {
        val root = Files.createTempDirectory("saf-import-invalid").toFile()
        val store = TrackingInputStore("not-a-zip".toByteArray())
        val importer = SafBackupImporter(store, root, 7)

        assertThrows(Exception::class.java) {
            runBlocking { importer.importFromDocument(source) }
        }
        assertTrue(store.input.wasClosed)
        assertEquals(0, root.listFiles()!!.size)
        root.deleteRecursively()
    }

    @Test
    fun unsupportedSchemaIsRejectedWithoutChangingSourceDocument() {
        val root = Files.createTempDirectory("saf-import-schema").toFile()
        val store = TrackingInputStore(archiveFor(byteArrayOf(9), schemaVersion = 8))
        val importer = SafBackupImporter(store, root, 7)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { importer.importFromDocument(source) }
        }
        assertTrue(store.input.wasClosed)
        assertEquals(0, root.listFiles()!!.size)
        assertFalse(store.sourceDeleted)
        root.deleteRecursively()
    }

    @Test
    fun cancellationClosesInputAndRemovesPartialStagingDirectory() {
        val root = Files.createTempDirectory("saf-import-cancel").toFile()
        val store = TrackingInputStore(byteArrayOf(1, 2, 3), cancelOnRead = true)
        val importer = SafBackupImporter(store, root, 7)

        assertThrows(CancellationException::class.java) {
            runBlocking { importer.importFromDocument(source) }
        }
        assertTrue(store.input.wasClosed)
        assertEquals(0, root.listFiles()!!.size)
        assertFalse(store.sourceDeleted)
        root.deleteRecursively()
    }

    @Test
    fun unavailableInputStreamFailsWithoutCreatingStagingFiles() {
        val root = Files.createTempDirectory("saf-import-unavailable").toFile()
        val importer = SafBackupImporter(
            documentStore = BackupInputDocumentStore { null },
            stagingRoot = root,
            supportedSchemaVersion = 7
        )

        assertThrows(java.io.IOException::class.java) {
            runBlocking { importer.importFromDocument(source) }
        }
        assertEquals(0, root.listFiles()!!.size)
        root.deleteRecursively()
    }

    private fun archiveFor(database: ByteArray, schemaVersion: Int = 7): ByteArray {
        val databaseFile = File.createTempFile("saf-import-fixture", ".db")
        return try {
            databaseFile.writeBytes(database)
            ByteArrayOutputStream().also { output ->
                BackupArchiveCodec.create(
                    databaseSnapshot = databaseFile,
                    destination = output,
                    schemaVersion = schemaVersion,
                    appVersion = "0.1.0",
                    createdAtEpochMillis = 1_800_000_000_000L
                )
            }.toByteArray()
        } finally {
            databaseFile.delete()
        }
    }

    private class TrackingInputStore(
        bytes: ByteArray,
        cancelOnRead: Boolean = false
    ) : BackupInputDocumentStore {
        val input = TrackingInputStream(bytes, cancelOnRead)
        var requestedUri: Uri? = null
        var sourceDeleted = false

        override fun openInputStream(uri: Uri): InputStream {
            requestedUri = uri
            return input
        }
    }

    private class TrackingInputStream(
        bytes: ByteArray,
        private val cancelOnRead: Boolean
    ) : ByteArrayInputStream(bytes) {
        var wasClosed = false
            private set

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (cancelOnRead) throw CancellationException("Injected import cancellation.")
            return super.read(buffer, offset, length)
        }

        override fun close() {
            wasClosed = true
            super.close()
        }
    }
}
