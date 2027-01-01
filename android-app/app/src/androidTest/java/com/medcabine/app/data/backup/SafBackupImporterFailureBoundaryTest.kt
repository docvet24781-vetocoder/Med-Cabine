package com.medcabine.app.data.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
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

    private class FailureBoundaryInputStore(
        private val open: () -> InputStream
    ) : BackupInputDocumentStore {
        var sourceDeleted: Boolean = false
        override fun openInputStream(uri: Uri): InputStream = open()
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
}
