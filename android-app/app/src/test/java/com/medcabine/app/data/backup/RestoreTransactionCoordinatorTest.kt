package com.medcabine.app.data.backup

import com.medcabine.app.data.local.DatabaseReplacementOutcome
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreTransactionCoordinatorTest {
    private class MemoryJournal : RestoreJournalPersistence {
        var value: RestoreJournalRecord? = null
        var failNextWriteWithoutDurability = false
        override fun read(): RestoreJournalRecord? = value
        override fun write(record: RestoreJournalRecord) {
            value = record
            if (failNextWriteWithoutDurability) {
                failNextWriteWithoutDurability = false
                throw DurablePersistenceWriteException(
                    "Injected journal directory-fsync failure.",
                    durabilityConfirmed = false,
                    cause = IOException("Injected failure after atomic rename, before directory fsync.")
                )
            }
        }

        override fun clearTerminal(record: RestoreJournalRecord) {
            if (value != record || record.phase !in setOf(
                    RestoreJournalPhase.COMMITTED,
                    RestoreJournalPhase.ROLLED_BACK
                )
            ) throw IOException("Unexpected terminal journal retirement.")
            value = null
        }
    }

    private class MemoryLedger : DatabaseFileMoveLedgerPersistence {
        var value: DatabaseFileMoveLedger? = null
        override fun read(): DatabaseFileMoveLedger? = value
        override fun write(ledger: DatabaseFileMoveLedger) {
            value = ledger
        }
    }

    private data class Fixture(
        val directory: File,
        val journal: MemoryJournal,
        val ledgers: Map<String, MemoryLedger>
    ) {
        fun coordinator(
            validate: suspend (String) -> Unit = {},
            fileOperationsFactory: ((String) -> DatabaseFileOperations)? = null,
            retireTerminalArtifacts: suspend (RestoreJournalRecord, String) -> Unit = { _, _ -> },
            clock: () -> Long = { 1_800_000_000_000L }
        ) = RestoreTransactionCoordinator(
            journalPersistence = journal,
            fileOperationsFactory = fileOperationsFactory ?: { operationId ->
                ScopedDatabaseFileOperations(directory, operationId, directorySync = {})
            },
            ledgerPersistenceFactory = { operationId ->
                ledgers.getValue(operationId)
            },
            validateDatabase = validate,
            retireTerminalArtifacts = retireTerminalArtifacts,
            clock = clock
        )

        fun write(name: String, bytes: ByteArray) {
            File(directory, name).writeBytes(bytes)
        }

        fun read(name: String): ByteArray = File(directory, name).readBytes()
        fun exists(name: String): Boolean = File(directory, name).isFile
        fun cleanup() {
            directory.deleteRecursively()
        }
    }

    private fun fixture(): Fixture {
        val directory = Files.createTempDirectory("med-cabine-restore-coordinator-").toFile()
        val operationId = OPERATION_ID
        val journal = MemoryJournal()
        val record = RestoreJournalRecord(
            operationId = operationId,
            phase = RestoreJournalPhase.PREPARED,
            createdAtEpochMillis = 1_800_000_000_000L,
            stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId),
            rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
        )
        val ledgers = listOf(
            record.originalMoveOperationId,
            record.installMoveOperationId,
            record.failedInstallMoveOperationId,
            record.rollbackMoveOperationId
        ).associateWith { MemoryLedger() }
        return Fixture(directory, journal, ledgers)
    }

    @Test
    fun doesNotMoveDatabaseWhenPreparedJournalRenameIsVisibleButNotDirectorySynced() = runBlocking {
        val f = fixture()
        try {
            val record = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            val original = byteArrayOf(91, 92, 93)
            val candidate = byteArrayOf(81, 82, 83)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, original)
            f.write(record.stagedDatabaseName, candidate)
            f.journal.failNextWriteWithoutDurability = true

            var observedFailure: IOException? = null
            try {
                f.coordinator().installStagedCandidate(OPERATION_ID)
            } catch (failure: IOException) {
                observedFailure = failure
            }
            assertTrue("An unconfirmed journal directory fsync must block restore.", observedFailure != null)

            assertEquals(RestoreJournalPhase.PREPARED, f.journal.value?.phase)
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(original))
            assertTrue(f.read(record.stagedDatabaseName).contentEquals(candidate))
            assertFalse(f.exists(record.rollbackDatabaseName))
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun installsCandidateAndCommitsOnlyAfterSessionValidationHook() = runBlocking {
        val f = fixture()
        try {
            val record = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, byteArrayOf(1, 2, 3))
            f.write(record.stagedDatabaseName, byteArrayOf(7, 8, 9))
            val coordinator = f.coordinator()

            val outcome = coordinator.installStagedCandidate(OPERATION_ID)

            assertEquals(DatabaseReplacementOutcome.Installed, outcome)
            assertEquals(RestoreJournalPhase.RESTORE_INSTALLED, f.journal.value?.phase)
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(byteArrayOf(7, 8, 9)))
            assertTrue(f.read(record.rollbackDatabaseName).contentEquals(byteArrayOf(1, 2, 3)))

            coordinator.commitAfterSessionValidation(outcome)

            assertEquals(RestoreJournalPhase.COMMITTED, f.journal.value?.phase)
            assertTrue(f.exists(record.rollbackDatabaseName))
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun candidateValidationFailureStagesFailedCandidateAndRestoresOriginal() = runBlocking {
        val f = fixture()
        try {
            val record = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            val original = byteArrayOf(1, 3, 5, 7)
            val candidate = byteArrayOf(2, 4, 6, 8)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, original)
            f.write(record.stagedDatabaseName, candidate)
            var validations = 0
            val coordinator = f.coordinator(validate = {
                validations++
                if (validations == 1) throw IOException("Injected candidate validation failure.")
            })

            val outcome = coordinator.installStagedCandidate(OPERATION_ID)

            assertTrue(outcome is DatabaseReplacementOutcome.RolledBack)
            assertEquals(2, validations)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, f.journal.value?.phase)
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(original))
            assertTrue(f.read(record.stagedDatabaseName).contentEquals(candidate))
            assertFalse(f.exists(record.rollbackDatabaseName))

            coordinator.commitAfterSessionValidation(outcome)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, f.journal.value?.phase)
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun installMoveFailureBeforeAtomicRenameRestoresOriginalAndPreservesCandidate() = runBlocking {
        val f = fixture()
        try {
            val record = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            val original = byteArrayOf(11, 12, 13, 14)
            val candidate = byteArrayOf(21, 22, 23, 24)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, original)
            f.write(record.stagedDatabaseName, candidate)

            val injected = AtomicBoolean(false)
            var validations = 0
            val coordinator = f.coordinator(
                validate = { validations++ },
                fileOperationsFactory = { operationId ->
                    val delegate = ScopedDatabaseFileOperations(directory = f.directory, operationId = operationId, directorySync = {})
                    object : DatabaseFileOperations {
                        override fun inspect(databaseName: String): DatabaseFileSet.Snapshot =
                            delegate.inspect(databaseName)

                        override fun moveAtomically(
                            member: DatabaseFileSet.Member,
                            sourceDatabaseName: String,
                            destinationDatabaseName: String
                        ) {
                            if (sourceDatabaseName == record.stagedDatabaseName &&
                                injected.compareAndSet(false, true)
                            ) {
                                throw IOException("Injected install failure before atomic rename.")
                            }
                            delegate.moveAtomically(member, sourceDatabaseName, destinationDatabaseName)
                        }

                        override fun syncDirectory() = delegate.syncDirectory()
                    }
                }
            )

            val outcome = coordinator.installStagedCandidate(OPERATION_ID)

            assertTrue(injected.get())
            assertTrue(outcome is DatabaseReplacementOutcome.RolledBack)
            assertEquals(1, validations)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, f.journal.value?.phase)
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(original))
            assertTrue(f.read(record.stagedDatabaseName).contentEquals(candidate))
            assertFalse(f.exists(record.rollbackDatabaseName))

            coordinator.commitAfterSessionValidation(outcome)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, f.journal.value?.phase)
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun installDirectorySyncFailureAfterAtomicRenameRestoresOriginalAndPreservesCandidate() = runBlocking {
        val f = fixture()
        try {
            val record = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            val original = byteArrayOf(31, 32, 33, 34)
            val candidate = byteArrayOf(41, 42, 43, 44)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, original)
            f.write(record.stagedDatabaseName, candidate)

            val candidateRenameOccurred = AtomicBoolean(false)
            val failFirstCandidateDirectorySync = AtomicBoolean(true)
            val coordinator = f.coordinator(
                fileOperationsFactory = { operationId ->
                    val delegate = ScopedDatabaseFileOperations(
                        directory = f.directory,
                        operationId = operationId,
                        directorySync = {}
                    )
                    object : DatabaseFileOperations {
                        override fun inspect(databaseName: String): DatabaseFileSet.Snapshot =
                            delegate.inspect(databaseName)

                        override fun moveAtomically(
                            member: DatabaseFileSet.Member,
                            sourceDatabaseName: String,
                            destinationDatabaseName: String
                        ) {
                            delegate.moveAtomically(member, sourceDatabaseName, destinationDatabaseName)
                            if (sourceDatabaseName == record.stagedDatabaseName) {
                                candidateRenameOccurred.set(true)
                            }
                        }

                        override fun syncDirectory() {
                            if (candidateRenameOccurred.get() &&
                                failFirstCandidateDirectorySync.compareAndSet(true, false)
                            ) {
                                throw IOException("Injected directory fsync failure after candidate rename.")
                            }
                            delegate.syncDirectory()
                        }
                    }
                }
            )

            val outcome = coordinator.installStagedCandidate(OPERATION_ID)

            assertTrue(candidateRenameOccurred.get())
            assertFalse(failFirstCandidateDirectorySync.get())
            assertTrue(outcome is DatabaseReplacementOutcome.RolledBack)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, f.journal.value?.phase)
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(original))
            assertTrue(f.read(record.stagedDatabaseName).contentEquals(candidate))
            assertFalse(f.exists(record.rollbackDatabaseName))

            coordinator.commitAfterSessionValidation(outcome)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, f.journal.value?.phase)
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun cancellationDuringCandidateValidationCompletesAndValidatesRollbackBeforeRethrowing() = runBlocking {
        val f = fixture()
        try {
            val record = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            val original = byteArrayOf(51, 52, 53, 54)
            val candidate = byteArrayOf(61, 62, 63, 64)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, original)
            f.write(record.stagedDatabaseName, candidate)
            var validations = 0
            val coordinator = f.coordinator(validate = {
                validations++
                if (validations == 1) {
                    throw CancellationException("Injected cancellation during candidate validation.")
                }
            })

            var cancellationRethrown = false
            try {
                coordinator.installStagedCandidate(OPERATION_ID)
            } catch (cancelled: CancellationException) {
                cancellationRethrown = true
                assertEquals("Injected cancellation during candidate validation.", cancelled.message)
            }

            assertTrue("Coroutine cancellation must be rethrown after rollback.", cancellationRethrown)
            assertEquals("Candidate and restored-original validation must both run.", 2, validations)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, f.journal.value?.phase)
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(original))
            assertTrue(f.read(record.stagedDatabaseName).contentEquals(candidate))
            assertFalse(f.exists(record.rollbackDatabaseName))
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun allowsSecondRestoreOnlyAfterPriorTerminalDatabaseIsValidatedAndArtifactsRetired() = runBlocking {
        val f = fixture()
        try {
            val previousId = "123e4567-e89b-42d3-a456-426614174001"
            val previous = RestoreJournalRecord(
                operationId = previousId,
                phase = RestoreJournalPhase.COMMITTED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(previousId),
                rollbackDatabaseName = "med-cabine-rollback-$previousId.db"
            )
            f.journal.value = previous
            val next = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_001L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            val original = byteArrayOf(31, 32, 33)
            val candidate = byteArrayOf(41, 42, 43)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, original)
            f.write(next.stagedDatabaseName, candidate)
            var liveValidationCount = 0
            var retiredRecord: RestoreJournalRecord? = null
            var preservedOperationId: String? = null
            val coordinator = f.coordinator(
                validate = { databaseName ->
                    assertEquals(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, databaseName)
                    liveValidationCount++
                },
                retireTerminalArtifacts = { record, nextOperationId ->
                    retiredRecord = record
                    preservedOperationId = nextOperationId
                },
                clock = { next.createdAtEpochMillis }
            )

            val outcome = coordinator.installStagedCandidate(OPERATION_ID)

            assertEquals(previous, retiredRecord)
            assertEquals(OPERATION_ID, preservedOperationId)
            // The prior committed DB is validated before its artifacts are retired,
            // then the newly installed candidate is independently validated.
            assertEquals(2, liveValidationCount)
            assertEquals(next.copy(phase = RestoreJournalPhase.RESTORE_INSTALLED), f.journal.value)
            assertEquals(DatabaseReplacementOutcome.Installed, outcome)
            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(candidate))
            assertTrue(f.read(next.rollbackDatabaseName).contentEquals(original))
            coordinator.commitAfterSessionValidation(outcome)
            assertEquals(RestoreJournalPhase.COMMITTED, f.journal.value?.phase)
        } finally {
            f.cleanup()
        }
    }

    @Test
    fun refusesToStartWhenJournalAlreadyExistsWithoutChangingAnyDatabaseFile() {
        val f = fixture()
        try {
            val record = RestoreJournalRecord(
                operationId = OPERATION_ID,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = 1_800_000_000_000L,
                stagedDatabaseName = ValidatedRestoreDatabaseStager.stagedDatabaseName(OPERATION_ID),
                rollbackDatabaseName = "med-cabine-rollback-$OPERATION_ID.db"
            )
            f.journal.value = record
            val original = byteArrayOf(9, 8, 7)
            f.write(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, original)
            f.write(record.stagedDatabaseName, byteArrayOf(6, 5, 4))

            try {
                runBlocking { f.coordinator().installStagedCandidate(OPERATION_ID) }
                throw AssertionError("Expected an existing journal to block a new restore.")
            } catch (_: IOException) {
                // Expected fail-closed behavior.
            }

            assertTrue(f.read(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).contentEquals(original))
            assertTrue(f.read(record.stagedDatabaseName).contentEquals(byteArrayOf(6, 5, 4)))
            assertEquals(record, f.journal.value)
        } finally {
            f.cleanup()
        }
    }

    companion object {
        private const val OPERATION_ID = "123e4567-e89b-42d3-a456-426614174000"
    }
}
