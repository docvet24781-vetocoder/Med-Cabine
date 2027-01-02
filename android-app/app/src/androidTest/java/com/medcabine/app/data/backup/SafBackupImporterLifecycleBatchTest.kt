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
import java.security.MessageDigest
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * End-to-end SAF import lifecycle scenarios. These tests verify the real importer,
 * archive validation, stream ownership, staging retention, and cleanup together.
 */
@RunWith(AndroidJUnit4::class)
class SafBackupImporterLifecycleBatchTest {
    private val source = Uri.parse("content://backup-test/import-lifecycle")

    @Test
    fun successfulImportOwnsValidatedDatabaseUntilCloseAndNeverMutatesSource() = runBlocking {
        val root = Files.createTempDirectory("saf-import-lifecycle-success").toFile()
        val database = ByteArray(48 * 1024).also { Random(101).nextBytes(it) }
        val input = TrackingInputStream(archiveFor(database))
        val store = TrackingStore(input)
        val imported = SafBackupImporter(store, root, 7).importFromDocument(source)
        val ownedDirectory = imported.backup.databaseFile.parentFile!!

        try {
            assertEquals(source, store.openedUri)
            assertEquals(1, store.openCount)
            assertTrue("The importer must close its owned SAF stream.", input.closed)
            assertEquals(7, imported.backup.metadata.schemaVersion)
            assertEquals("0.1.0", imported.backup.metadata.appVersion)
            assertArrayEquals(database, imported.backup.databaseFile.readBytes())
            assertTrue("The validated database must remain available to restore preflight.", ownedDirectory.isDirectory)
            assertEquals(1, root.listFiles().orEmpty().size)
        } finally {
            imported.close()
        }

        assertFalse("Closing the imported backup must remove its owned staging directory.", ownedDirectory.exists())
        assertTrue("The source document is read-only and must not be deleted.", !store.sourceDeleted)
        assertEquals(0, root.listFiles().orEmpty().size)
        root.deleteRecursively()
        Unit
    }

    @Test
    fun unsupportedFutureSchemaClosesSourceAndRemovesExtractedStaging() = runBlocking {
        val root = Files.createTempDirectory("saf-import-future-schema").toFile()
        val input = TrackingInputStream(archiveFor("future schema database".toByteArray(), schemaVersion = 8))
        val store = TrackingStore(input)

        try {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { SafBackupImporter(store, root, 7).importFromDocument(source) }
            }
            assertTrue("The opened source stream must be closed after schema rejection.", input.closed)
            assertEquals(source, store.openedUri)
            assertEquals("The extracted archive must not leak after schema rejection.", 0, root.listFiles().orEmpty().size)
            assertFalse("The selected SAF document must remain untouched.", store.sourceDeleted)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun checksumMismatchClosesSourceAndRemovesUntrustedDatabase() = runBlocking {
        val root = Files.createTempDirectory("saf-import-checksum-mismatch").toFile()
        val input = TrackingInputStream(
            archiveFor(
                database = "untrusted database payload".toByteArray(),
                manifestDigest = "0".repeat(64)
            )
        )
        val store = TrackingStore(input)

        try {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { SafBackupImporter(store, root, 7).importFromDocument(source) }
            }
            assertTrue("The source stream must close after integrity validation fails.", input.closed)
            assertEquals("Untrusted staged database files must be removed.", 0, root.listFiles().orEmpty().size)
            assertFalse("The original SAF document must remain untouched.", store.sourceDeleted)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun cancellationDuringPartialDatabaseReadClosesSourceAndRemovesPrivateStaging() = runBlocking {
        val root = Files.createTempDirectory("saf-import-cancelled-read").toFile()
        val database = ByteArray(512 * 1024).also { Random(2027).nextBytes(it) }
        val input = CancellingInputStream(archiveFor(database), cancelAfterBytes = 8 * 1024)
        val store = TrackingStore(input)

        try {
            assertThrows(CancellationException::class.java) {
                runBlocking { SafBackupImporter(store, root, 7).importFromDocument(source) }
            }
            assertTrue("Cancellation must still close the owned SAF input stream.", input.closed)
            assertEquals(source, store.openedUri)
            assertEquals(
                "Cancellation during extraction must not leave partial database or operation directories.",
                0,
                root.listFiles().orEmpty().size
            )
            assertFalse("Cancellation must never delete the selected source document.", store.sourceDeleted)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun archiveFor(
        database: ByteArray,
        schemaVersion: Int = 7,
        manifestDigest: String = sha256(database)
    ): ByteArray {
        val manifest = listOf(
            "formatVersion=1",
            "schemaVersion=$schemaVersion",
            "appVersion=0.1.0",
            "createdAtEpochMillis=1800000000000",
            "databaseSha256=$manifestDigest"
        ).joinToString("\n", postfix = "\n")
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.properties"))
                zip.write(manifest.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("database.sqlite"))
                zip.write(database)
                zip.closeEntry()
            }
        }.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private class TrackingStore(
        private val input: InputStream
    ) : BackupInputDocumentStore {
        var openedUri: Uri? = null
            private set
        var openCount: Int = 0
            private set
        var sourceDeleted: Boolean = false

        override fun openInputStream(uri: Uri): InputStream {
            openedUri = uri
            openCount++
            return input
        }
    }

    private open class TrackingInputStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed: Boolean = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private class CancellingInputStream(
        bytes: ByteArray,
        private val cancelAfterBytes: Int
    ) : InputStream() {
        private val delegate = ByteArrayInputStream(bytes)
        private var consumed = 0
        var closed: Boolean = false
            private set

        override fun read(): Int {
            if (consumed >= cancelAfterBytes) throw CancellationException("Injected import cancellation.")
            val value = delegate.read()
            if (value >= 0) consumed++
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (consumed >= cancelAfterBytes) throw CancellationException("Injected import cancellation.")
            val count = delegate.read(buffer, offset, minOf(length, cancelAfterBytes - consumed))
            if (count > 0) consumed += count
            return count
        }

        override fun close() {
            closed = true
            delegate.close()
        }
    }
}
