package com.medcabine.app.data.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch

/** Concurrency and ownership tests for isolated SAF import staging directories. */
@RunWith(AndroidJUnit4::class)
class SafBackupImporterIsolationTest {
    private val source = Uri.parse("content://backup-test/concurrent-import")

    @Test
    fun concurrentImportsUseIndependentDirectoriesAndClosingOnePreservesTheOther() = runBlocking {
        val root = Files.createTempDirectory("saf-import-concurrent").toFile()
        val firstBytes = byteArrayOf(1, 2, 3, 4)
        val secondBytes = byteArrayOf(5, 6, 7, 8)
        val first = async {
            SafBackupImporter(StaticInputStore(archiveFor(firstBytes)), root, 7)
                .importFromDocument(source)
        }
        val second = async {
            SafBackupImporter(StaticInputStore(archiveFor(secondBytes)), root, 7)
                .importFromDocument(source)
        }
        val importedFirst = first.await()
        val importedSecond = second.await()

        try {
            assertNotEquals(
                "Concurrent imports must never share a staging directory.",
                importedFirst.backup.databaseFile.parentFile,
                importedSecond.backup.databaseFile.parentFile
            )
            assertArrayEquals(firstBytes, importedFirst.backup.databaseFile.readBytes())
            assertArrayEquals(secondBytes, importedSecond.backup.databaseFile.readBytes())
            assertEquals("Both isolated imports must be present.", 2, root.listFiles().orEmpty().size)

            importedFirst.close()
            assertFalse(importedFirst.backup.databaseFile.parentFile!!.exists())
            assertTrue(
                "Closing one import must not remove the other import's staging directory.",
                importedSecond.backup.databaseFile.isFile
            )
            assertArrayEquals(secondBytes, importedSecond.backup.databaseFile.readBytes())
        } finally {
            importedFirst.close()
            importedSecond.close()
            root.deleteRecursively()
        }
        assertEquals(0, root.listFiles().orEmpty().size)
    }

    @Test
    fun closingImportedBackupTwiceIsSafeAndDoesNotTouchSiblingFiles() = runBlocking {
        val root = Files.createTempDirectory("saf-import-close-ownership").toFile()
        val sibling = File(root, "unrelated-owner-file").apply { writeText("preserve") }
        val expectedDatabase = byteArrayOf(9, 8, 7, 6)
        val imported = SafBackupImporter(
            documentStore = StaticInputStore(archiveFor(expectedDatabase)),
            stagingRoot = root,
            supportedSchemaVersion = 7
        ).importFromDocument(source)

        try {
            assertArrayEquals(expectedDatabase, imported.backup.databaseFile.readBytes())
            imported.close()
            imported.close()

            assertFalse("The owned import directory must be removed.", imported.backup.databaseFile.parentFile!!.exists())
            assertTrue("Unowned sibling files must remain untouched.", sibling.isFile)
            assertEquals("preserve", sibling.readText())
            assertEquals(setOf(sibling.name), root.listFiles().orEmpty().map { it.name }.toSet())
        } finally {
            imported.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun concurrentCloseCallsAreSerializedAndAllCompleteSuccessfully() = runBlocking {
        val root = Files.createTempDirectory("saf-import-concurrent-close").toFile()
        val expectedDatabase = byteArrayOf(3, 1, 4, 1, 5)
        val imported = SafBackupImporter(
            documentStore = StaticInputStore(archiveFor(expectedDatabase)),
            stagingRoot = root,
            supportedSchemaVersion = 7
        ).importFromDocument(source)
        val ownedDirectory = imported.backup.databaseFile.parentFile!!
        val start = CountDownLatch(1)

        try {
            assertTrue(ownedDirectory.isDirectory)
            val closers = (1..8).map {
                async(Dispatchers.IO) {
                    start.await()
                    imported.close()
                }
            }
            start.countDown()
            closers.forEach { it.await() }

            assertFalse("Concurrent close must remove the owned directory exactly once.", ownedDirectory.exists())
            assertEquals("No staging files may remain.", 0, root.listFiles().orEmpty().size)
        } finally {
            imported.close()
            root.deleteRecursively()
        }
    }

    private fun archiveFor(database: ByteArray): ByteArray {
        val databaseFile = File.createTempFile("saf-import-isolation-fixture", ".db")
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

    private class StaticInputStore(
        private val bytes: ByteArray
    ) : BackupInputDocumentStore {
        override fun openInputStream(uri: Uri): InputStream = ByteArrayInputStream(bytes)
    }
}
