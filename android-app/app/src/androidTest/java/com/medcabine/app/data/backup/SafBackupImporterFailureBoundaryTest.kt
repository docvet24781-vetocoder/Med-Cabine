package com.medcabine.app.data.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class SafBackupImporterFailureBoundaryTest {
    private val source = Uri.parse("content://backup-test/failure-boundary-document")

    @Test
    fun inputReadFailureClosesStreamAndRemovesPartialPrivateStaging() {
        val root = Files.createTempDirectory("saf-import-read-failure").toFile()
        val input = ReadFailingInputStream()
        val store = FailureBoundaryInputStore { input }
        val importer = SafBackupImporter(store, root, 7)

        try {
            assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { importer.importFromDocument(source) }
            }
            assertTrue("Importer must close an opened input after read failure", input.wasClosed)
            assertEquals("Partial private staging must be removed", 0, root.listFiles().orEmpty().size)
            assertFalse("The selected source document must remain untouched", store.sourceDeleted)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun nonDirectoryStagingRootClosesInputAndPreservesConfiguredFile() {
        val parent = Files.createTempDirectory("saf-import-invalid-root").toFile()
        val rootFile = File(parent, "not-a-directory").apply { writeText("keep-me") }
        val input = TrackingFailureInputStream()
        val store = FailureBoundaryInputStore { input }
        val importer = SafBackupImporter(store, rootFile, 7)

        try {
            assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { importer.importFromDocument(source) }
            }
            assertTrue("Input must close when staging-root validation fails", input.wasClosed)
            assertTrue(rootFile.isFile)
            assertEquals("keep-me", rootFile.readText())
            assertFalse(store.sourceDeleted)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun stagingRootCreationFailureClosesInputAndPreservesBlockingParentFile() {
        val parent = Files.createTempDirectory("saf-import-root-create-failure").toFile()
        val blockingParent = File(parent, "parent-file").apply { writeText("preserve-parent") }
        val root = File(blockingParent, "staging")
        val input = TrackingFailureInputStream()
        val store = FailureBoundaryInputStore { input }
        val importer = SafBackupImporter(store, root, 7)

        try {
            val actual = assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { importer.importFromDocument(source) }
            }
            assertTrue("Input must close when the staging root cannot be created.", input.wasClosed)
            assertTrue("The blocking parent must remain a regular file.", blockingParent.isFile)
            assertEquals("preserve-parent", blockingParent.readText())
            assertFalse("The impossible staging root must not be created.", root.exists())
            assertFalse("The original SAF document must remain untouched.", store.sourceDeleted)
            assertTrue("The creation failure should be reported.", actual.message.orEmpty().contains("create"))
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun nullInputStreamDoesNotCreateStagingDirectoryOrTouchSource() {
        val parent = Files.createTempDirectory("saf-import-null-input").toFile()
        val root = File(parent, "staging")
        val store = FailureBoundaryInputStore { null }
        val importer = SafBackupImporter(store, root, 7)

        try {
            val actual = assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { importer.importFromDocument(source) }
            }
            assertTrue(
                "A null SAF stream must produce the documented open failure.",
                actual.message.orEmpty().contains("could not be opened")
            )
            assertFalse("A null input must not create the staging root.", root.exists())
            assertFalse("The original SAF document must remain untouched.", store.sourceDeleted)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun inputOpenFailureDoesNotCreateStagingDirectoryOrTouchSource() {
        val parent = Files.createTempDirectory("saf-import-open-failure").toFile()
        val root = File(parent, "staging")
        val expected = IOException("Injected SAF open failure.")
        val store = FailureBoundaryInputStore { throw expected }
        val importer = SafBackupImporter(store, root, 7)

        try {
            val actual = assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { importer.importFromDocument(source) }
            }
            assertTrue("Original open failure must be propagated", actual === expected)
            assertFalse(root.exists())
            assertFalse(store.sourceDeleted)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun inputCloseFailureAfterSuccessfulExtractionRemovesPrivateStagingAndPropagatesCloseError() {
        val root = Files.createTempDirectory("saf-import-close-failure").toFile()
        val expected = IOException("Injected SAF input close failure.")
        val input = CloseFailingInputStream(archiveFor(byteArrayOf(4, 2, 4, 2)), expected)
        val store = FailureBoundaryInputStore { input }
        val importer = SafBackupImporter(store, root, 7)

        try {
            val actual = assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { importer.importFromDocument(source) }
            }
            assertSame("The original close failure must be propagated", expected, actual)
            assertTrue("The input stream close must be attempted", input.wasClosed)
            assertEquals("No extracted staging directory may leak when close fails", 0, root.listFiles().orEmpty().size)
            assertFalse("The original SAF document must remain untouched", store.sourceDeleted)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun validationFailureRemainsPrimaryWhenInputCloseAlsoFailsAndStagingIsCleaned() {
        val root = Files.createTempDirectory("saf-import-validation-and-close-failure").toFile()
        val closeFailure = IOException("Injected SAF input close failure after invalid archive.")
        val input = CloseFailingInputStream(byteArrayOf(0, 1, 2, 3), closeFailure)
        val store = FailureBoundaryInputStore { input }
        val importer = SafBackupImporter(store, root, 7)

        try {
            val actual = assertThrows(IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking { importer.importFromDocument(source) }
            }
            assertTrue("The invalid archive validation error must remain primary.", actual !== closeFailure)
            assertTrue(
                "The input close failure must be retained as a suppressed exception.",
                actual.suppressed.any { it === closeFailure }
            )
            assertTrue("The input stream close must be attempted.", input.wasClosed)
            assertEquals("Failed import staging must be removed.", 0, root.listFiles().orEmpty().size)
            assertFalse("The original SAF document must remain untouched.", store.sourceDeleted)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun archiveFor(database: ByteArray): ByteArray {
        val databaseFile = File.createTempFile("saf-import-close-fixture", ".db")
        return try {
            databaseFile.writeBytes(database)
            ByteArrayOutputStream().also { output ->
                BackupArchiveCodec.create(
                    databaseSnapshot = databaseFile,
                    destination = output,
                    schemaVersion = 7,
                    appVersion = "0.1.0",
                    createdAtEpochMillis = 1_800_000_000_000L
                )
            }.toByteArray()
        } finally {
            databaseFile.delete()
        }
    }

    private class FailureBoundaryInputStore(
        private val open: () -> InputStream?
    ) : BackupInputDocumentStore {
        var sourceDeleted: Boolean = false
        override fun openInputStream(uri: Uri): InputStream? = open()
    }

    private open class TrackingFailureInputStream : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
        var wasClosed: Boolean = false
            private set

        override fun close() {
            wasClosed = true
            super.close()
        }
    }

    private class ReadFailingInputStream : TrackingFailureInputStream() {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            throw IOException("Injected SAF input read failure.")
        }
    }

    private class CloseFailingInputStream(
        bytes: ByteArray,
        private val closeFailure: IOException
    ) : ByteArrayInputStream(bytes) {
        var wasClosed: Boolean = false
            private set

        override fun close() {
            wasClosed = true
            throw closeFailure
        }
    }
}
