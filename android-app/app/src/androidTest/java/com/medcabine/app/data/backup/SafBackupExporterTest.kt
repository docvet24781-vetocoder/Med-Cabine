package com.medcabine.app.data.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

@RunWith(AndroidJUnit4::class)
class SafBackupExporterTest {
    private val destination = Uri.parse("content://backup-test/new-document")
    private val metadata = BackupMetadata(
        formatVersion = 1,
        schemaVersion = 7,
        appVersion = "0.1.0",
        createdAtEpochMillis = 1_800_000_000_000L,
        databaseSha256 = "a".repeat(64)
    )

    @Test
    fun successfulExportClosesOwnedStreamAndKeepsDocument() = runBlocking {
        val store = FakeDocumentStore()
        val exporter = SafBackupExporter(store) { output, timestamp ->
            assertEquals(1_800_000_000_000L, timestamp)
            output.write(byteArrayOf(1, 2, 3))
            metadata
        }

        assertEquals(metadata, exporter.exportToNewDocument(destination, metadata.createdAtEpochMillis))
        assertTrue(store.output.wasClosed)
        assertEquals(byteArrayOf(1, 2, 3).toList(), store.output.toByteArray().toList())
        assertFalse(store.deleted)
    }

    @Test
    fun archiveWriteFailureClosesStreamAndDeletesPartialDocument() = runBlocking {
        val store = FakeDocumentStore()
        val exporter = SafBackupExporter(store) { _, _ ->
            throw IOException("Injected archive write failure.")
        }

        assertThrows(IOException::class.java) {
            runBlocking { exporter.exportToNewDocument(destination, metadata.createdAtEpochMillis) }
        }
        assertTrue(store.output.wasClosed)
        assertTrue(store.deleted)
    }

    @Test
    fun cancellationClosesStreamAndDeletesPartialDocument() = runBlocking {
        val store = FakeDocumentStore()
        val exporter = SafBackupExporter(store) { _, _ ->
            throw CancellationException("Injected export cancellation.")
        }

        assertThrows(CancellationException::class.java) {
            runBlocking { exporter.exportToNewDocument(destination, metadata.createdAtEpochMillis) }
        }
        assertTrue(store.output.wasClosed)
        assertTrue(store.deleted)
    }

    @Test
    fun unavailableDocumentStreamIsReportedAndNewDocumentIsDeleted() = runBlocking {
        val store = FakeDocumentStore(openFails = true)
        val exporter = SafBackupExporter(store) { _, _ -> metadata }

        assertThrows(IOException::class.java) {
            runBlocking { exporter.exportToNewDocument(destination, metadata.createdAtEpochMillis) }
        }
        assertTrue(store.deleted)
    }

    private class FakeDocumentStore(
        private val openFails: Boolean = false
    ) : BackupDocumentStore {
        val output = CloseTrackingOutputStream()
        var deleted: Boolean = false
            private set

        override fun openOutputStream(uri: Uri): OutputStream? =
            if (openFails) null else output

        override fun deleteDocument(uri: Uri) {
            assertEquals(destination, uri)
            deleted = true
        }
    }

    private class CloseTrackingOutputStream : ByteArrayOutputStream() {
        var wasClosed: Boolean = false
            private set

        override fun close() {
            wasClosed = true
            super.close()
        }
    }
}
