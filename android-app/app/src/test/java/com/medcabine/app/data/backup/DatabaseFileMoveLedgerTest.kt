package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class DatabaseFileMoveLedgerTest {
    private fun directory(): File = Files.createTempDirectory("med-cabine-move-ledger-").toFile()
    private fun ledger(directory: File, suffixes: List<String> = listOf("", "-wal", "-journal")): DatabaseFileMoveLedger {
        suffixes.forEach { File(directory, "live.db$it").writeBytes(byteArrayOf(1, 2, 3)) }
        val snapshot = DatabaseFileSet.inDirectory(directory, "live.db").inspect()
        return DatabaseFileMoveLedger.fromSnapshot(UUID.randomUUID().toString(), "live.db", "rollback.db", snapshot)
    }

    @Test
    fun createsStableLedgerForEveryMemberAndTracksAbsentSidecars() {
        val directory = directory()
        try {
            val result = ledger(directory)
            assertEquals(DatabaseFileSet.Member.entries, result.entries.map { it.member })
            assertEquals(DatabaseFileMoveLedger.Status.PENDING, result.entries[0].status)
            assertEquals(DatabaseFileMoveLedger.Status.PENDING, result.entries[1].status)
            assertEquals(DatabaseFileMoveLedger.Status.ABSENT, result.entries[2].status)
            assertFalse(result.isComplete)
            assertEquals("rollback.db-wal", result.destinationName(DatabaseFileSet.Member.WRITE_AHEAD_LOG))
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun recordsIntentBeforeMemberCanBeMarkedMoved() {
        val directory = directory()
        try {
            val initial = ledger(directory)
            val intent = initial.beginMove(DatabaseFileSet.Member.DATABASE)
            assertEquals(DatabaseFileMoveLedger.Status.MOVE_INTENT, intent.entries[0].status)
            assertEquals(DatabaseFileMoveLedger.Status.PENDING, initial.entries[0].status)
            assertThrows(IllegalStateException::class.java) {
                initial.markMoved(DatabaseFileSet.Member.DATABASE)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun completesOnlyAfterIntentWasRecorded() {
        val directory = directory()
        try {
            val result = ledger(directory)
                .beginMove(DatabaseFileSet.Member.DATABASE)
                .markMoved(DatabaseFileSet.Member.DATABASE)
            assertEquals(DatabaseFileMoveLedger.Status.MOVED, result.entries[0].status)
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun reconcilesIntentWhenRenameNeverOccurred() {
        val directory = directory()
        try {
            val intent = ledger(directory).beginMove(DatabaseFileSet.Member.DATABASE)
            val recovered = intent.reconcile(DatabaseFileSet.Member.DATABASE, true, false)
            assertEquals(DatabaseFileMoveLedger.Status.PENDING, recovered.entries[0].status)
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun reconcilesIntentWhenRenameOccurredBeforeCompletionWasPersisted() {
        val directory = directory()
        try {
            val intent = ledger(directory).beginMove(DatabaseFileSet.Member.DATABASE)
            val recovered = intent.reconcile(DatabaseFileSet.Member.DATABASE, false, true)
            assertEquals(DatabaseFileMoveLedger.Status.MOVED, recovered.entries[0].status)
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun rejectsBothPresentAndBothMissingForMoveIntent() {
        val directory = directory()
        try {
            val intent = ledger(directory).beginMove(DatabaseFileSet.Member.DATABASE)
            assertThrows(IOException::class.java) {
                intent.reconcile(DatabaseFileSet.Member.DATABASE, true, true)
            }
            assertThrows(IOException::class.java) {
                intent.reconcile(DatabaseFileSet.Member.DATABASE, false, false)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun absentMemberMustRemainAbsentOnBothSides() {
        val directory = directory()
        try {
            val initial = ledger(directory)
            val absent = initial.reconcile(DatabaseFileSet.Member.SHARED_MEMORY, false, false)
            assertEquals(DatabaseFileMoveLedger.Status.ABSENT, absent.entries[2].status)
            assertThrows(IOException::class.java) {
                initial.reconcile(DatabaseFileSet.Member.SHARED_MEMORY, false, true)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun rejectsSidecarOnlyInventoryWithoutMainDatabase() {
        val directory = directory()
        try {
            File(directory, "live.db-wal").writeBytes(byteArrayOf(1))
            val snapshot = DatabaseFileSet.inDirectory(directory, "live.db").inspect()
            assertThrows(IllegalArgumentException::class.java) {
                DatabaseFileMoveLedger.fromSnapshot(UUID.randomUUID().toString(), "live.db", "rollback.db", snapshot)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun rejectsIncompleteOrReorderedMemberLedger() {
        val directory = directory()
        try {
            val valid = ledger(directory)
            assertThrows(IllegalArgumentException::class.java) {
                valid.copy(entries = valid.entries.dropLast(1))
            }
            assertThrows(IllegalArgumentException::class.java) {
                valid.copy(entries = valid.entries.reversed())
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun rejectsWindowsStylePathSeparatorsInDatabaseNames() {
        val directory = directory()
        try {
            val valid = ledger(directory)
            val invalidName = "folder" + 92.toChar() + "live.db"
            assertThrows(IllegalArgumentException::class.java) {
                valid.copy(sourceDatabaseName = invalidName)
            }
            assertThrows(IllegalArgumentException::class.java) {
                valid.copy(destinationDatabaseName = invalidName)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun completionRequiresEveryPresentMemberToBeMoved() {
        val directory = directory()
        try {
            var result = ledger(directory, listOf("", "-wal"))
            result = result.beginMove(DatabaseFileSet.Member.DATABASE)
                .markMoved(DatabaseFileSet.Member.DATABASE)
            assertFalse(result.isComplete)
            result = result.beginMove(DatabaseFileSet.Member.WRITE_AHEAD_LOG)
                .markMoved(DatabaseFileSet.Member.WRITE_AHEAD_LOG)
            assertTrue(result.isComplete)
        } finally { directory.deleteRecursively() }
    }
}
