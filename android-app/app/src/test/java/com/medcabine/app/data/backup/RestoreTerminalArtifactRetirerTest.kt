package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreTerminalArtifactRetirerTest {
    private fun record(
        operationId: String = "123e4567-e89b-42d3-a456-426614174000",
        phase: RestoreJournalPhase = RestoreJournalPhase.COMMITTED
    ) = RestoreJournalRecord(
        operationId = operationId,
        phase = phase,
        createdAtEpochMillis = 1_800_000_000_000L,
        stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId),
        rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
    )

    @Test
    fun removesOnlyPreviousTerminalArtifactsAndPreservesLiveDatabase() {
        val directory = Files.createTempDirectory("restore-terminal-retirement-").toFile()
        try {
            val journal = record()
            val liveBytes = byteArrayOf(1, 2, 3, 4)
            File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).writeBytes(liveBytes)
            File(directory, journal.stagedDatabaseName).writeBytes(byteArrayOf(5, 6))
            File(directory, journal.rollbackDatabaseName).writeBytes(byteArrayOf(7, 8))
            val ledgerNames = listOf(
                journal.originalMoveOperationId,
                journal.installMoveOperationId,
                journal.failedInstallMoveOperationId,
                journal.rollbackMoveOperationId
            ).map(DatabaseFileMoveLedgerStore::fileName)
            ledgerNames.forEachIndexed { index, name ->
                File(directory, name).writeBytes(byteArrayOf(index.toByte()))
            }
            var syncCount = 0

            RestoreTerminalArtifactRetirer(directory) { syncCount++ }.retire(journal)

            assertArrayEquals(liveBytes, File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).readBytes())
            assertFalse(File(directory, journal.stagedDatabaseName).exists())
            assertFalse(File(directory, journal.rollbackDatabaseName).exists())
            ledgerNames.forEach { assertFalse(File(directory, it).exists()) }
            assertTrue("Directory fsync must follow artifact deletion.", syncCount == 1)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun refusesUnrelatedCandidateWithoutDeletingAnyFiles() {
        val directory = Files.createTempDirectory("restore-terminal-unrelated-").toFile()
        try {
            val journal = record()
            val live = File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).apply { writeBytes(byteArrayOf(1)) }
            val unrelated = File(directory, "med-cabine-restore-123e4567-e89b-42d3-a456-426614174099.db")
                .apply { writeBytes(byteArrayOf(9)) }

            var observed: IOException? = null
            try {
                RestoreTerminalArtifactRetirer(directory) {}.retire(journal)
            } catch (failure: IOException) {
                observed = failure
            }

            assertTrue("Unrelated candidates must block terminal retirement.", observed != null)
            assertTrue(live.isFile)
            assertTrue(unrelated.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun refusesIncompleteMoveLedgerTemporaryFile() {
        val directory = Files.createTempDirectory("restore-terminal-ledger-temp-").toFile()
        try {
            val journal = record()
            val live = File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).apply { writeBytes(byteArrayOf(1)) }
            val temporary = File(
                directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(journal.originalMoveOperationId)
            ).apply { writeBytes(byteArrayOf(2)) }

            var observed: IOException? = null
            try {
                RestoreTerminalArtifactRetirer(directory) {}.retire(journal)
            } catch (failure: IOException) {
                observed = failure
            }

            assertTrue(observed != null)
            assertTrue(live.isFile)
            assertTrue(temporary.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun refusesTerminalArtifactsWhenTheyConflictWithTheRecordedPhase() {
        val directory = Files.createTempDirectory("restore-terminal-layout-").toFile()
        try {
            val rolledBack = record(phase = RestoreJournalPhase.ROLLED_BACK)
            val live = File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).apply { writeBytes(byteArrayOf(1)) }
            val unexpectedRollback = File(directory, rolledBack.rollbackDatabaseName).apply { writeBytes(byteArrayOf(2)) }

            var observed: IOException? = null
            try {
                RestoreTerminalArtifactRetirer(directory) {}.retire(rolledBack)
            } catch (failure: IOException) {
                observed = failure
            }

            assertTrue("A ROLLED_BACK journal must not discard a remaining rollback database.", observed != null)
            assertTrue(live.isFile)
            assertTrue(unexpectedRollback.isFile)
        } finally {
            directory.deleteRecursively()
        }

        val committedDirectory = Files.createTempDirectory("restore-terminal-committed-layout-").toFile()
        try {
            val committed = record(phase = RestoreJournalPhase.COMMITTED)
            val live = File(committedDirectory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
                .apply { writeBytes(byteArrayOf(3)) }
            val unexpectedStaged = File(committedDirectory, committed.stagedDatabaseName)
                .apply { writeBytes(byteArrayOf(4)) }

            var observed: IOException? = null
            try {
                RestoreTerminalArtifactRetirer(committedDirectory) {}.retire(committed)
            } catch (failure: IOException) {
                observed = failure
            }

            assertTrue("A COMMITTED journal must not discard an unexpected staged candidate.", observed != null)
            assertTrue(live.isFile)
            assertTrue(unexpectedStaged.isFile)
        } finally {
            committedDirectory.deleteRecursively()
        }
    }

    @Test
    fun resumesCleanupAfterProcessStoppedMidwayThroughDatabaseAndLedgerDeletion() {
        val directory = Files.createTempDirectory("restore-terminal-resume-").toFile()
        try {
            val journal = record()
            val live = File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
                .apply { writeBytes(byteArrayOf(1, 2, 3)) }
            // Simulate the state after a previous cleanup deleted the main DB files
            // but the process stopped before removing their remaining sidecars.
            val stagedSidecar = File(directory, journal.stagedDatabaseName + "-wal")
                .apply { writeBytes(byteArrayOf(4, 5)) }
            val rollbackSidecar = File(directory, journal.rollbackDatabaseName + "-shm")
                .apply { writeBytes(byteArrayOf(6, 7)) }
            val ledgerTemporary = File(
                directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(journal.originalMoveOperationId)
            ).apply { writeBytes(byteArrayOf(8, 9)) }

            var syncCount = 0
            RestoreTerminalArtifactRetirer(directory) { syncCount++ }.retire(journal)

            assertTrue(live.isFile)
            assertFalse(stagedSidecar.exists())
            assertFalse(rollbackSidecar.exists())
            assertFalse(ledgerTemporary.exists())
            assertTrue(syncCount == 1)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun refusesNonTerminalJournal() {
        val directory = Files.createTempDirectory("restore-terminal-phase-").toFile()
        try {
            var observed: IOException? = null
            try {
                RestoreTerminalArtifactRetirer(directory) {}.retire(record(phase = RestoreJournalPhase.PREPARED))
            } catch (failure: IOException) {
                observed = failure
            }
            assertTrue(observed != null)
        } finally {
            directory.deleteRecursively()
        }
    }
}
