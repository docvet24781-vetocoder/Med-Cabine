package com.medcabine.app.data.backup

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class DatabaseFileSetTest {
    private fun temporaryDirectory(): File = Files.createTempDirectory("med-cabine-file-set-").toFile()

    @Test
    fun enumeratesDatabaseAndAllKnownSidecarsInStableOrder() {
        val directory = temporaryDirectory()
        try {
            val snapshot = DatabaseFileSet.inDirectory(directory, "med-cabine.db").inspect()
            assertEquals(
                listOf(
                    DatabaseFileSet.Member.DATABASE,
                    DatabaseFileSet.Member.WRITE_AHEAD_LOG,
                    DatabaseFileSet.Member.SHARED_MEMORY,
                    DatabaseFileSet.Member.ROLLBACK_JOURNAL,
                    DatabaseFileSet.Member.LOCK_MARKER
                ),
                snapshot.entries.map { it.member }
            )
            assertTrue(snapshot.isEmpty)
            assertTrue(snapshot.isSafe)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun detectsOnlyMainDatabaseWithoutInventingMissingSidecars() {
        val directory = temporaryDirectory()
        try {
            File(directory, "med-cabine.db").writeBytes(byteArrayOf(1, 2, 3))
            val snapshot = DatabaseFileSet.inDirectory(directory, "med-cabine.db").inspect()
            assertEquals(1, snapshot.presentFiles.size)
            assertEquals(DatabaseFileSet.Member.DATABASE, snapshot.entries.first { it.presence == DatabaseFileSet.Presence.REGULAR_FILE }.member)
            assertEquals(4, snapshot.missingMembers.size)
            assertTrue(snapshot.isSafe)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun treatsEverySidecarAsPartOfTheSameFileSet() {
        val directory = temporaryDirectory()
        try {
            listOf("", "-wal", "-shm", "-journal", ".lck").forEach { suffix ->
                File(directory, "med-cabine.db$suffix").writeBytes(byteArrayOf(7))
            }
            val snapshot = DatabaseFileSet.inDirectory(directory, "med-cabine.db").inspect()
            assertEquals(5, snapshot.presentFiles.size)
            assertTrue(snapshot.missingMembers.isEmpty())
            assertTrue(snapshot.isSafe)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun flagsDirectoryAtSidecarPathAsInvalidInsteadOfTreatingItAsAbsent() {
        val directory = temporaryDirectory()
        try {
            File(directory, "med-cabine.db-wal").mkdir()
            val snapshot = DatabaseFileSet.inDirectory(directory, "med-cabine.db").inspect()
            assertEquals(listOf(DatabaseFileSet.Member.WRITE_AHEAD_LOG), snapshot.invalidMembers)
            assertFalse(snapshot.isSafe)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun flagsSymlinkedDatabaseMemberAsInvalid() {
        val directory = temporaryDirectory()
        val outside = Files.createTempFile("med-cabine-outside-", ".db")
        try {
            Files.createSymbolicLink(directory.toPath().resolve("med-cabine.db-wal"), outside)
            val snapshot = DatabaseFileSet.inDirectory(directory, "med-cabine.db").inspect()
            assertEquals(listOf(DatabaseFileSet.Member.WRITE_AHEAD_LOG), snapshot.invalidMembers)
            assertFalse(snapshot.isSafe)
        } finally {
            directory.deleteRecursively()
            Files.deleteIfExists(outside)
        }
    }

    @Test
    fun rejectsPathTraversalAndSeparatorsInDatabaseName() {
        val directory = temporaryDirectory()
        try {
            assertThrows(IllegalArgumentException::class.java) {
                DatabaseFileSet.inDirectory(directory, "../med-cabine.db")
            }
            assertThrows(IllegalArgumentException::class.java) {
                DatabaseFileSet.inDirectory(directory, "nested/med-cabine.db")
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun inspectionDoesNotCreateMoveOrDeleteFiles() {
        val directory = temporaryDirectory()
        try {
            val database = File(directory, "med-cabine.db").apply { writeText("sentinel") }
            val before = database.readBytes()
            DatabaseFileSet.fromDatabaseFile(database).inspect()
            assertTrue(database.isFile)
            assertEquals(before.toList(), database.readBytes().toList())
            assertFalse(File(directory, "med-cabine.db-wal").exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun refusesToInspectMissingDatabaseDirectory() {
        val parent = temporaryDirectory()
        try {
            val missing = File(parent, "not-created")
            assertThrows(java.io.IOException::class.java) {
                DatabaseFileSet.inDirectory(missing, "med-cabine.db").inspect()
            }
            assertFalse(missing.exists())
        } finally {
            parent.deleteRecursively()
        }
    }
}
