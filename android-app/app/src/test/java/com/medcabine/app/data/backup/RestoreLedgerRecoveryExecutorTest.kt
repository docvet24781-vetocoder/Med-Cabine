package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class RestoreLedgerRecoveryExecutorTest {
    private class MemoryJournalStore(
        var value: RestoreJournalRecord
    ) : RestoreJournalPersistence {
        var failBeforeWrite = false
        private var cleared = false
        override fun read(): RestoreJournalRecord? = if (cleared) null else value
        override fun write(record: RestoreJournalRecord) {
            if (failBeforeWrite) {
                failBeforeWrite = false
                throw IOException("injected journal write failure")
            }
            value = record
            cleared = false
        }
        override fun clearTerminal(record: RestoreJournalRecord) {
            if (read() != record || record.phase !in setOf(
                    RestoreJournalPhase.COMMITTED,
                    RestoreJournalPhase.ROLLED_BACK
                )
            ) throw IOException("Unexpected terminal journal retirement.")
            cleared = true
        }
    }

    private class MemoryLedgerStore(
        var value: DatabaseFileMoveLedger? = null
    ) : DatabaseFileMoveLedgerPersistence {
        override fun read(): DatabaseFileMoveLedger? = value
        override fun write(ledger: DatabaseFileMoveLedger) {
            value = ledger
        }
    }

    private data class Fixture(
        val directory: File,
        val journal: MemoryJournalStore,
        val stores: Map<RestoreMoveLeg, MemoryLedgerStore>,
        val operations: DatabaseFileOperations
    ) {
        fun executor() = RestoreLedgerRecoveryExecutor(journal, stores, operations)
        fun write(name: String, bytes: ByteArray) {
            File(directory, name).writeBytes(bytes)
        }
        fun read(name: String): ByteArray = File(directory, name).readBytes()
        fun exists(name: String): Boolean = File(directory, name).isFile
        fun cleanup() = directory.deleteRecursively()
    }

    private fun fixture(): Fixture {
        val directory = Files.createTempDirectory("med-cabine-restore-ledger-executor-").toFile()
        val journal = RestoreJournalRecord(
            operationId = "123e4567-e89b-42d3-a456-426614174000",
            phase = RestoreJournalPhase.ROLLBACK_STARTED,
            createdAtEpochMillis = 1800000000000L,
            stagedDatabaseName = "med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db",
            rollbackDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db"
        )
        val operations = ScopedDatabaseFileOperations(
            directory = directory,
            operationId = journal.operationId,
            directorySync = {}
        )
        val stores = RestoreMoveLeg.entries.associateWith { MemoryLedgerStore() }
        return Fixture(directory, MemoryJournalStore(journal), stores, operations)
    }

    private fun ledger(
        journal: RestoreJournalRecord,
        leg: RestoreMoveLeg,
        sourceName: String,
        destinationName: String
    ): DatabaseFileMoveLedger {
        val snapshot = DatabaseFileSet.Snapshot(
            sourceName,
            DatabaseFileSet.Member.entries.map { member ->
                DatabaseFileSet.Entry(
                    member,
                    File("/fixture/$sourceName${member.suffix}"),
                    if (member == DatabaseFileSet.Member.DATABASE) {
                        DatabaseFileSet.Presence.REGULAR_FILE
                    } else DatabaseFileSet.Presence.ABSENT
                )
            }
        )
        val operationId = when (leg) {
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> journal.originalMoveOperationId
            RestoreMoveLeg.STAGED_TO_LIVE -> journal.installMoveOperationId
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> journal.failedInstallMoveOperationId
            RestoreMoveLeg.ROLLBACK_TO_LIVE -> journal.rollbackMoveOperationId
        }
        return DatabaseFileMoveLedger.fromSnapshot(
            operationId,
            sourceName,
            destinationName,
            snapshot
        ).copy(entries = DatabaseFileSet.Member.entries.map { member ->
            DatabaseFileMoveLedger.Entry(
                member,
                if (member == DatabaseFileSet.Member.DATABASE) {
                    DatabaseFileMoveLedger.Status.MOVED
                } else DatabaseFileMoveLedger.Status.ABSENT
            )
        })
    }

    @Test
    fun stagesFailedInstalledCandidateAndPersistsPhaseBeforeReturning() {
        val f = fixture()
        try {
            val journal = f.journal.value
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, byteArrayOf(2, 2, 2))
            f.write(journal.rollbackDatabaseName, byteArrayOf(1, 1, 1))
            f.stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).value = ledger(
                journal, RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, journal.rollbackDatabaseName
            )
            f.stores.getValue(RestoreMoveLeg.STAGED_TO_LIVE).value = ledger(
                journal, RestoreMoveLeg.STAGED_TO_LIVE,
                journal.stagedDatabaseName, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            )

            val result = f.executor().recover(journal)

            assertEquals(RestoreLedgerRecoveryAction.STAGE_FAILED_INSTALL_DATABASE, result.decision.action)
            assertEquals(RestoreJournalPhase.FAILED_INSTALL_STAGED, result.journal.phase)
            assertEquals(result.journal, f.journal.value)
            assertFalse(f.exists(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME))
            assertTrue(f.exists(journal.stagedDatabaseName))
            assertTrue(f.exists(journal.rollbackDatabaseName))
            assertTrue(f.read(journal.stagedDatabaseName).contentEquals(byteArrayOf(2, 2, 2)))
            assertTrue(f.read(journal.rollbackDatabaseName).contentEquals(byteArrayOf(1, 1, 1)))
            assertTrue(f.stores.getValue(RestoreMoveLeg.FAILED_INSTALL_TO_STAGING).value!!.isComplete)
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun restoresOriginalOnlyAfterFailedCandidateIsSafelyStaged() {
        val f = fixture()
        try {
            val initial = f.journal.value
            val stagedPhase = initial.copy(phase = RestoreJournalPhase.FAILED_INSTALL_STAGED)
            f.journal.value = stagedPhase
            f.write(journalName(initial), byteArrayOf(1, 1, 1))
            f.write(initial.stagedDatabaseName, byteArrayOf(2, 2, 2))
            f.stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).value = ledger(
                initial, RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, initial.rollbackDatabaseName
            )
            f.stores.getValue(RestoreMoveLeg.STAGED_TO_LIVE).value = ledger(
                initial, RestoreMoveLeg.STAGED_TO_LIVE,
                initial.stagedDatabaseName, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            )
            f.stores.getValue(RestoreMoveLeg.FAILED_INSTALL_TO_STAGING).value = ledger(
                initial, RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, initial.stagedDatabaseName
            )

            val result = f.executor().recover(stagedPhase)

            assertEquals(RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE, result.decision.action)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, result.journal.phase)
            assertEquals(result.journal, f.journal.value)
            assertTrue(f.exists(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME))
            assertFalse(f.exists(initial.rollbackDatabaseName))
            assertTrue(f.exists(initial.stagedDatabaseName))
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(byteArrayOf(1, 1, 1)))
            assertTrue(f.read(initial.stagedDatabaseName).contentEquals(byteArrayOf(2, 2, 2)))
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun journalFailureAfterStagingLeavesRecoverableStateAndNeverDeletesCandidates() {
        val f = fixture()
        try {
            val journal = f.journal.value
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, byteArrayOf(2, 2, 2))
            f.write(journal.rollbackDatabaseName, byteArrayOf(1, 1, 1))
            f.stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).value = ledger(
                journal, RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, journal.rollbackDatabaseName
            )
            f.stores.getValue(RestoreMoveLeg.STAGED_TO_LIVE).value = ledger(
                journal, RestoreMoveLeg.STAGED_TO_LIVE,
                journal.stagedDatabaseName, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            )
            f.journal.failBeforeWrite = true

            assertThrows(IOException::class.java) { f.executor().recover(journal) }

            assertEquals(RestoreJournalPhase.ROLLBACK_STARTED, f.journal.value.phase)
            assertFalse(f.exists(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME))
            assertTrue(f.exists(journal.stagedDatabaseName))
            assertTrue(f.exists(journal.rollbackDatabaseName))
            assertTrue(f.stores.getValue(RestoreMoveLeg.FAILED_INSTALL_TO_STAGING).value!!.isComplete)

            val resumed = f.executor().recover(journal)
            assertEquals(RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE, resumed.decision.action)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, resumed.journal.phase)
            assertTrue(f.exists(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME))
            assertTrue(f.exists(journal.stagedDatabaseName))
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun refusesStaleJournalBeforeAnyFileMutation() {
        val f = fixture()
        try {
            val expected = f.journal.value
            f.journal.value = expected.copy(phase = RestoreJournalPhase.FAILED_INSTALL_STAGED)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, byteArrayOf(9))
            assertThrows(IOException::class.java) { f.executor().recover(expected) }
            assertTrue(f.exists(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME))
            assertFalse(f.exists(expected.stagedDatabaseName))
        } finally {
            f.cleanup()
        }
    }

    private fun journalName(journal: RestoreJournalRecord) = journal.rollbackDatabaseName
}
