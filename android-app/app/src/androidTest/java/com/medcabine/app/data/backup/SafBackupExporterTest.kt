package com.medcabine.app.data.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val store = FakeDocumentStore(destination)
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
    fun archiveWriteFailureClosesStreamAndDeletesPartialDocument() {
        val store = FakeDocumentStore(destination)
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
    fun cancellationClosesStreamAndDeletesPartialDocument() {
        val store = FakeDocumentStore(destination)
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
    fun unavailableDocumentStreamIsReportedAndNewDocumentIsDeleted() {
        val store = FakeDocumentStore(destination, openFails = true)
        val exporter = SafBackupExporter(store) { _, _ -> metadata }

        assertThrows(IOException::class.java) {
            runBlocking { exporter.exportToNewDocument(destination, metadata.createdAtEpochMillis) }
        }
        assertTrue(store.deleted)
    }

    private class FakeDocumentStore(
        private val expectedDestination: Uri,
        private val openFails: Boolean = false
    ) : BackupDocumentStore {
        val output = CloseTrackingOutputStream()
        var deleted: Boolean = false
            private set

        override fun openOutputStream(uri: Uri): OutputStream? {
            assertEquals(expectedDestination, uri)
            return if (openFails) null else output
        }

        override fun deleteDocument(uri: Uri) {
            assertEquals(expectedDestination, uri)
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

/** Additional fault-injection scenarios kept separate from the baseline CI count contract. */
@RunWith(AndroidJUnit4::class)
class SafBackupExporterFailureBoundaryTest {
    private val destination = Uri.parse("content://backup-test/new-document")
    private val metadata = BackupMetadata(
        formatVersion = 1,
        schemaVersion = 7,
        appVersion = "0.1.0",
        createdAtEpochMillis = 1_800_000_000_000L,
        databaseSha256 = "a".repeat(64)
    )

    @Test
    fun invalidTimestampIsRejectedBeforeOpeningOrDeletingDocument() {
        val store = TrackingDocumentStore(destination)
        val exporter = SafBackupExporter(store) { _, _ -> metadata }

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { exporter.exportToNewDocument(destination, 0L) }
        }

        assertEquals(0, store.openCount)
        assertFalse(store.deleted)
    }

    @Test
    fun outputCloseFailureDeletesPartialDocumentAndPropagatesCloseError() {
        val closeFailure = IOException("Injected output close failure.")
        val output = CloseFailingOutputStream(closeFailure)
        val store = TrackingDocumentStore(destination, output)
        val exporter = SafBackupExporter(store) { destinationStream, _ ->
            destinationStream.write(byteArrayOf(4, 5, 6))
            metadata
        }

        val thrown = assertThrows(IOException::class.java) {
            runBlocking { exporter.exportToNewDocument(destination, metadata.createdAtEpochMillis) }
        }

        assertTrue(store.deleted)
        assertTrue(thrown === closeFailure)
        assertEquals(1, thrown.suppressed.size)
        assertEquals(2, output.closeAttempts)
    }

    @Test
    fun documentDeletionFailureIsSuppressedWithoutReplacingOriginalWriteFailure() {
        val writeFailure = IOException("Original archive write failure.")
        val deleteFailure = IOException("Injected SAF deletion failure.")
        val store = TrackingDocumentStore(destination, deleteFailure = deleteFailure)
        val exporter = SafBackupExporter(store) { _, _ -> throw writeFailure }

        val thrown = assertThrows(IOException::class.java) {
            runBlocking { exporter.exportToNewDocument(destination, metadata.createdAtEpochMillis) }
        }

        assertTrue(thrown === writeFailure)
        assertEquals(1, thrown.suppressed.size)
        assertTrue(thrown.suppressed.single() === deleteFailure)
    }

    private class TrackingDocumentStore(
        private val expectedDestination: Uri,
        private val output: OutputStream = ByteArrayOutputStream(),
        private val deleteFailure: IOException? = null
    ) : BackupDocumentStore {
        var openCount = 0
            private set
        var deleted = false
            private set

        override fun openOutputStream(uri: Uri): OutputStream {
            assertEquals(expectedDestination, uri)
            openCount++
            return output
        }

        override fun deleteDocument(uri: Uri) {
            assertEquals(expectedDestination, uri)
            deleteFailure?.let { throw it }
            deleted = true
        }
    }

    private class CloseFailingOutputStream(
        private val firstFailure: IOException
    ) : ByteArrayOutputStream() {
        var closeAttempts = 0
            private set

        override fun close() {
            closeAttempts++
            if (closeAttempts == 1) throw firstFailure
            throw IOException("Distinct retry close failure.")
        }
    }
}
