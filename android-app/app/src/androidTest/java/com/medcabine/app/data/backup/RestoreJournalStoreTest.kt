package com.medcabine.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RestoreJournalStoreTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun newDirectory(): File =
        File(context.noBackupFilesDir, "restore-journal-test-${UUID.randomUUID()}").apply {
            check(mkdirs())
        }

    private fun record(phase: RestoreJournalPhase = RestoreJournalPhase.PREPARED) =
        RestoreJournalRecord(
            operationId = "123e4567-e89b-42d3-a456-426614174000",
            phase = phase,
            createdAtEpochMillis = 1_800_000_000_000L,
            stagedDatabaseName = "med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db",
            rollbackDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db"
        )

    @Test
    fun persistsJournalAcrossStoreInstancesAndFsyncsRename() {
        val directory = newDirectory()
        try {
            val firstStore = RestoreJournalStore(directory)
            firstStore.write(record())

            assertTrue(File(directory, RestoreJournalStore.JOURNAL_FILE_NAME).isFile)
            assertFalse(File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).exists())
            assertEquals(record(), RestoreJournalStore(directory).read())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun atomicallyReplacesPreviousJournalWithNextLegalPhase() {
        val directory = newDirectory()
        try {
            val store = RestoreJournalStore(directory)
            val prepared = record()
            val moved = prepared.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED)
            store.write(prepared)
            store.write(moved)

            assertEquals(moved, RestoreJournalStore(directory).read())
            assertFalse(File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsCorruptCommittedJournalInsteadOfTreatingItAsAbsent() {
        val directory = newDirectory()
        try {
            val journal = File(directory, RestoreJournalStore.JOURNAL_FILE_NAME)
            journal.writeText("formatVersion=999\n")
            assertThrows(IOException::class.java) {
                RestoreJournalStore(directory).read()
            }
            assertTrue("Corrupt journal must be preserved for diagnosis/recovery", journal.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsValidLookingPhaseTamperingUsingChecksum() {
        val directory = newDirectory()
        try {
            val store = RestoreJournalStore(directory)
            store.write(record())
            val journal = File(directory, RestoreJournalStore.JOURNAL_FILE_NAME)
            journal.writeText(journal.readText().replace("phase=PREPARED", "phase=ROLLED_BACK"))

            assertThrows(IOException::class.java) {
                RestoreJournalStore(directory).read()
            }
            assertTrue("Tampered journal must be preserved for diagnosis/recovery", journal.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun ignoresUncommittedTemporaryFileWhenNoJournalExists() {
        val directory = newDirectory()
        try {
            File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).writeText("partial write")
            assertNull(RestoreJournalStore(directory).read())
            assertTrue(File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).isFile)
        } finally {
            directory.deleteRecursively()
        }
    }
}
