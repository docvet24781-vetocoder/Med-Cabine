package com.medcabine.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseFileMoveLedgerStoreTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private data class Fixture(
        val directory: File,
        val operationId: String,
        val ledger: DatabaseFileMoveLedger
    ) {
        fun store(
            injector: DatabaseFileMoveLedgerStoreFaultInjector =
                DatabaseFileMoveLedgerStoreFaultInjector.NONE
        ) = DatabaseFileMoveLedgerStore(directory, operationId, injector, directorySync = {})
    }

    private fun fixture(): Fixture {
        val directory = File(context.noBackupFilesDir, "move-ledger-test-${UUID.randomUUID()}")
        check(directory.mkdirs())
        val operationId = UUID.randomUUID().toString()
        File(directory, "med-cabine.db").writeBytes(byteArrayOf(1, 3, 5))
        val snapshot = DatabaseFileSet.inDirectory(directory, "med-cabine.db").inspect()
        val ledger = DatabaseFileMoveLedger.fromSnapshot(
            operationId,
            "med-cabine.db",
            "med-cabine-rollback-$operationId.db",
            snapshot
        )
        return Fixture(directory, operationId, ledger)
    }

    @Test
    fun persistsAndReadsLedgerAcrossStoreInstances(): Unit {
        val fixture = fixture()
        try {
            fixture.store().write(fixture.ledger)
            assertEquals(fixture.ledger, fixture.store().read())
            assertFalse(File(fixture.directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(fixture.operationId)).exists())
        } finally {
            fixture.directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsLedgerBoundToAnotherOperation(): Unit {
        val fixture = fixture()
        try {
            val other = fixture.ledger.copy(operationId = UUID.randomUUID().toString())
            assertThrows(IOException::class.java) { fixture.store().write(other) }
            assertEquals(null, fixture.store().read())
        } finally {
            fixture.directory.deleteRecursively()
        }
    }

    @Test
    fun preservesPreviousCommittedLedgerWhenFailureOccursBeforeRename(): Unit {
        val fixture = fixture()
        try {
            fixture.store().write(fixture.ledger)
            val next = fixture.ledger.beginMove(DatabaseFileSet.Member.DATABASE)
            val failing = fixture.store { checkpoint ->
                if (checkpoint == DatabaseFileMoveLedgerStoreCheckpoint.AFTER_TEMPORARY_FILE_FSYNC) {
                    throw IOException("injected before rename")
                }
            }

            assertThrows(IOException::class.java) { failing.write(next) }
            assertEquals(fixture.ledger, fixture.store().read())
            assertTrue(File(fixture.directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(fixture.operationId)).isFile)
        } finally {
            fixture.directory.deleteRecursively()
        }
    }

    @Test
    fun rereadsNewCommittedLedgerAfterFailureImmediatelyAfterRename(): Unit {
        val fixture = fixture()
        try {
            val next = fixture.ledger.beginMove(DatabaseFileSet.Member.DATABASE)
            val failing = fixture.store { checkpoint ->
                if (checkpoint == DatabaseFileMoveLedgerStoreCheckpoint.AFTER_ATOMIC_RENAME) {
                    throw IOException("injected after rename")
                }
            }

            val failure = assertThrows(DurablePersistenceWriteException::class.java) { failing.write(next) }
            assertFalse(failure.durabilityConfirmed)
            assertEquals(next, fixture.store().read())
            assertFalse(File(fixture.directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(fixture.operationId)).exists())
        } finally {
            fixture.directory.deleteRecursively()
        }
    }

    @Test
    fun failureBeforeTemporaryWriteLeavesNoCommittedOrTemporaryLedger(): Unit {
        val fixture = fixture()
        try {
            val failing = fixture.store { checkpoint ->
                if (checkpoint == DatabaseFileMoveLedgerStoreCheckpoint.BEFORE_TEMPORARY_WRITE) {
                    throw IOException("injected before temporary write")
                }
            }

            assertThrows(IOException::class.java) { failing.write(fixture.ledger) }
            assertEquals(null, fixture.store().read())
            assertFalse(File(fixture.directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(fixture.operationId)).exists())
        } finally {
            fixture.directory.deleteRecursively()
        }
    }

    @Test
    fun failureAfterDirectoryFsyncLeavesTheNewLedgerCommittedAndReadable(): Unit {
        val fixture = fixture()
        try {
            val next = fixture.ledger.beginMove(DatabaseFileSet.Member.DATABASE)
            val failing = fixture.store { checkpoint ->
                if (checkpoint == DatabaseFileMoveLedgerStoreCheckpoint.AFTER_DIRECTORY_FSYNC) {
                    throw IOException("injected after directory fsync")
                }
            }

            val failure = assertThrows(DurablePersistenceWriteException::class.java) { failing.write(next) }
            assertTrue(failure.durabilityConfirmed)
            assertEquals(next, fixture.store().read())
            assertFalse(File(fixture.directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(fixture.operationId)).exists())
        } finally {
            fixture.directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsCorruptCommittedLedgerAndPreservesIt(): Unit {
        val fixture = fixture()
        try {
            fixture.store().write(fixture.ledger)
            val file = File(fixture.directory,
                DatabaseFileMoveLedgerStore.fileName(fixture.operationId))
            file.writeText("formatVersion=999\n")
            assertThrows(IOException::class.java) { fixture.store().read() }
            assertTrue(file.isFile)
        } finally {
            fixture.directory.deleteRecursively()
        }
    }
}
