package com.medcabine.app.data.backup

import android.content.Context
import androidx.room.useReaderConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidRestoreStartupInspectorTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun newDirectory(): File =
        File(context.noBackupFilesDir, "restore-startup-inspector-${UUID.randomUUID()}").apply {
            check(mkdirs())
        }

    @Test
    fun freshInstallWithoutDatabaseOrRestoreArtifactsAllowsNormalStartup() = runBlocking {
        val directory = newDirectory()
        try {
            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, decision.journalDecision?.action)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun missingPrivateDatabaseDirectoryIsCreatedForFreshInstall() = runBlocking {
        val parent = newDirectory()
        val directory = File(parent, "databases")
        try {
            assertTrue(!directory.exists())
            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertTrue(directory.isDirectory)
            assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, decision.journalDecision?.action)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun existingLiveDatabaseWithoutJournalIsNormalStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, "med-cabine.db").writeBytes(byteArrayOf(1, 2, 3))
            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, decision.journalDecision?.action)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun orphanStagedDatabaseWithoutJournalBlocksStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, "med-cabine-restore-orphan.db").writeBytes(byteArrayOf(1))
            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(
                RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.journalDecision?.action
            )
            assertTrue(File(directory, "med-cabine-restore-orphan.db").isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun orphanMoveLedgerWithoutJournalBlocksStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, "database-move-orphan.ledger").writeBytes(byteArrayOf(1))
            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(
                RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.journalDecision?.action
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun uncommittedJournalTemporaryFileBlocksStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).writeText("partial")
            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(
                UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.route
            )
            assertTrue(File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun corruptCommittedJournalBlocksStartupAndIsPreserved() = runBlocking {
        val directory = newDirectory()
        try {
            val journal = File(directory, RestoreJournalStore.JOURNAL_FILE_NAME)
            journal.writeText("formatVersion=999\n")
            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(
                UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.route
            )
            assertTrue(journal.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun interruptedRollbackIsCompletedBeforeRoomStartupAndIsIdempotent() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.ROLLBACK_STARTED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db")
            val rollback = File(directory, journal.rollbackDatabaseName)
            val staged = File(directory, journal.stagedDatabaseName)
            live.writeText("failed-installed-candidate")
            rollback.writeText("original-database")
            RestoreJournalStore(directory).write(journal)

            fun completedLedger(
                legOperationId: String,
                source: String,
                destination: String
            ) = DatabaseFileMoveLedger(
                operationId = legOperationId,
                sourceDatabaseName = source,
                destinationDatabaseName = destination,
                entries = DatabaseFileSet.Member.entries.map { member ->
                    DatabaseFileMoveLedger.Entry(
                        member,
                        if (member == DatabaseFileSet.Member.DATABASE) {
                            DatabaseFileMoveLedger.Status.MOVED
                        } else {
                            DatabaseFileMoveLedger.Status.ABSENT
                        }
                    )
                }
            )

            DatabaseFileMoveLedgerStore(directory, journal.originalMoveOperationId).write(
                completedLedger(
                    journal.originalMoveOperationId,
                    "med-cabine.db",
                    journal.rollbackDatabaseName
                )
            )
            DatabaseFileMoveLedgerStore(directory, journal.installMoveOperationId).write(
                completedLedger(
                    journal.installMoveOperationId,
                    journal.stagedDatabaseName,
                    "med-cabine.db"
                )
            )

            val first = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(
                RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE,
                first.journalDecision?.action
            )
            assertEquals(RestoreJournalPhase.ROLLED_BACK, RestoreJournalStore(directory).read()?.phase)
            assertEquals("original-database", live.readText())
            assertEquals("failed-installed-candidate", staged.readText())
            assertFalse(rollback.exists())

            val second = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(
                RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE,
                second.journalDecision?.action
            )
            assertEquals("original-database", live.readText())
            assertEquals("failed-installed-candidate", staged.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun processRestartAfterFailedCandidateWasStagedRestoresOriginalDatabase() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.FAILED_INSTALL_STAGED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db")
            val rollback = File(directory, journal.rollbackDatabaseName)
            val staged = File(directory, journal.stagedDatabaseName)
            rollback.writeText("original-database")
            staged.writeText("failed-installed-candidate")
            RestoreJournalStore(directory).write(journal)

            fun completedLedger(
                legOperationId: String,
                source: String,
                destination: String
            ) = DatabaseFileMoveLedger(
                operationId = legOperationId,
                sourceDatabaseName = source,
                destinationDatabaseName = destination,
                entries = DatabaseFileSet.Member.entries.map { member ->
                    DatabaseFileMoveLedger.Entry(
                        member,
                        if (member == DatabaseFileSet.Member.DATABASE) {
                            DatabaseFileMoveLedger.Status.MOVED
                        } else {
                            DatabaseFileMoveLedger.Status.ABSENT
                        }
                    )
                }
            )

            DatabaseFileMoveLedgerStore(directory, journal.originalMoveOperationId).write(
                completedLedger(journal.originalMoveOperationId, "med-cabine.db", journal.rollbackDatabaseName)
            )
            DatabaseFileMoveLedgerStore(directory, journal.installMoveOperationId).write(
                completedLedger(journal.installMoveOperationId, journal.stagedDatabaseName, "med-cabine.db")
            )
            DatabaseFileMoveLedgerStore(directory, journal.failedInstallMoveOperationId).write(
                completedLedger(journal.failedInstallMoveOperationId, "med-cabine.db", journal.stagedDatabaseName)
            )

            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()

            assertEquals(
                RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE,
                decision.journalDecision?.action
            )
            assertEquals(RestoreJournalPhase.ROLLED_BACK, RestoreJournalStore(directory).read()?.phase)
            assertTrue(live.isFile)
            assertEquals("original-database", live.readText())
            assertTrue(staged.isFile)
            assertEquals("failed-installed-candidate", staged.readText())
            assertFalse(rollback.exists())

            val repeated = AndroidRestoreStartupInspector(directory) { }.inspect()
            assertEquals(
                RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE,
                repeated.journalDecision?.action
            )
            assertEquals("original-database", live.readText())
            assertEquals("failed-installed-candidate", staged.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun preparedJournalAfterProcessRestartBlocksRoomAndPreservesOriginalAndStagedCandidate() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.PREPARED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db").apply { writeText("original-live") }
            val staged = File(directory, journal.stagedDatabaseName).apply { writeText("staged-candidate") }
            RestoreJournalStore(directory).write(journal)
            var roomValidationCalls = 0

            val decision = AndroidRestoreStartupInspector(directory) {
                roomValidationCalls++
            }.inspect()

            assertEquals(UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT, decision.route)
            assertEquals(RestoreRecoveryAction.ABORT_PREPARED_RESTORE, decision.journalDecision?.action)
            assertEquals(0, roomValidationCalls)
            assertEquals(RestoreJournalPhase.PREPARED, RestoreJournalStore(directory).read()?.phase)
            assertEquals("original-live", live.readText())
            assertEquals("staged-candidate", staged.readText())
            assertFalse(File(directory, journal.rollbackDatabaseName).exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun originalMovedJournalAfterProcessRestartBlocksRoomAndPreservesBothCandidates() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.ORIGINAL_MOVED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val staged = File(directory, journal.stagedDatabaseName).apply { writeText("staged-candidate") }
            val rollback = File(directory, journal.rollbackDatabaseName).apply { writeText("original-rollback") }
            RestoreJournalStore(directory).write(journal)
            var roomValidationCalls = 0

            val decision = AndroidRestoreStartupInspector(directory) {
                roomValidationCalls++
            }.inspect()

            assertEquals(UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT, decision.route)
            assertEquals(RestoreRecoveryAction.VALIDATE_STAGED_DATABASE, decision.journalDecision?.action)
            assertEquals(0, roomValidationCalls)
            assertEquals(RestoreJournalPhase.ORIGINAL_MOVED, RestoreJournalStore(directory).read()?.phase)
            assertEquals("staged-candidate", staged.readText())
            assertEquals("original-rollback", rollback.readText())
            assertFalse(File(directory, "med-cabine.db").exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun restoreInstalledJournalAfterProcessRestartBlocksRoomAndPreservesInstalledAndRollbackFiles() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.RESTORE_INSTALLED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db").apply { writeText("installed-candidate") }
            val rollback = File(directory, journal.rollbackDatabaseName).apply { writeText("original-rollback") }
            RestoreJournalStore(directory).write(journal)
            var roomValidationCalls = 0

            val decision = AndroidRestoreStartupInspector(directory) {
                roomValidationCalls++
            }.inspect()

            assertEquals(UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT, decision.route)
            assertEquals(RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE, decision.journalDecision?.action)
            assertEquals(0, roomValidationCalls)
            assertEquals(RestoreJournalPhase.RESTORE_INSTALLED, RestoreJournalStore(directory).read()?.phase)
            assertEquals("installed-candidate", live.readText())
            assertEquals("original-rollback", rollback.readText())
            assertFalse(File(directory, journal.stagedDatabaseName).exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun committedRestoreRequiresIndependentRoomValidationAndPreservesRollbackArtifacts() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.COMMITTED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db").apply { writeText("committed-live") }
            val rollback = File(directory, journal.rollbackDatabaseName).apply { writeText("original-live") }
            RestoreJournalStore(directory).write(journal)
            var validations = 0

            val decision = AndroidRestoreStartupInspector(directory) {
                assertEquals("med-cabine.db", it)
                validations++
            }.inspect()

            assertEquals(1, validations)
            assertEquals(RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE, decision.journalDecision?.action)
            assertEquals(RestoreJournalPhase.COMMITTED, RestoreJournalStore(directory).read()?.phase)
            assertEquals("committed-live", live.readText())
            assertEquals("original-live", rollback.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun committedRestoreWithFailedRoomValidationBlocksStartupAndPreservesAllCandidates() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.COMMITTED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db").apply { writeText("corrupt-live") }
            val rollback = File(directory, journal.rollbackDatabaseName).apply { writeText("known-good-original") }
            RestoreJournalStore(directory).write(journal)

            val decision = AndroidRestoreStartupInspector(directory) {
                throw IOException("Injected Room validation failure.")
            }.inspect()

            assertEquals(
                UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.route
            )
            assertTrue(live.isFile)
            assertEquals("corrupt-live", live.readText())
            assertTrue(rollback.isFile)
            assertEquals("known-good-original", rollback.readText())
            assertEquals(RestoreJournalPhase.COMMITTED, RestoreJournalStore(directory).read()?.phase)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rolledBackRestoreWithFailedRoomValidationBlocksStartupAndPreservesFailedCandidate() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.ROLLED_BACK,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db").apply { writeText("restored-original") }
            val staged = File(directory, journal.stagedDatabaseName).apply { writeText("failed-candidate") }
            RestoreJournalStore(directory).write(journal)

            val decision = AndroidRestoreStartupInspector(directory) {
                throw IOException("Injected original database validation failure.")
            }.inspect()

            assertEquals(
                UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.route
            )
            assertEquals("restored-original", live.readText())
            assertEquals("failed-candidate", staged.readText())
            assertEquals(RestoreJournalPhase.ROLLED_BACK, RestoreJournalStore(directory).read()?.phase)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun terminalJournalAllowsStartupAfterInterruptedSidecarAndLedgerTemporaryCleanup() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.COMMITTED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db").apply { writeText("validated-live") }
            val stagedSidecar = File(directory, journal.stagedDatabaseName + "-wal")
                .apply { writeText("partial-cleanup") }
            val rollbackSidecar = File(directory, journal.rollbackDatabaseName + "-shm")
                .apply { writeText("partial-cleanup") }
            val ledgerTemporary = File(
                directory,
                DatabaseFileMoveLedgerStore.temporaryFileName(journal.originalMoveOperationId)
            ).apply { writeText("partial-ledger-cleanup") }
            RestoreJournalStore(directory).write(journal)

            var validations = 0
            val decision = AndroidRestoreStartupInspector(directory) {
                assertEquals("med-cabine.db", it)
                validations++
            }.inspect()

            assertEquals(RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE, decision.journalDecision?.action)
            assertEquals(1, validations)
            assertEquals(RestoreJournalPhase.COMMITTED, RestoreJournalStore(directory).read()?.phase)
            assertTrue(live.isFile)
            assertTrue(stagedSidecar.isFile)
            assertTrue(rollbackSidecar.isFile)
            assertTrue(ledgerTemporary.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun productionRoomIntegrityValidatorAcceptsFreshCurrentSchemaDatabase() = runBlocking {
        val databaseName = "restore-validation-" + UUID.randomUUID() + ".db"
        val databaseDirectory = context.getDatabasePath(databaseName).parentFile!!
        val database = com.medcabine.app.data.local.MedCabineDatabaseFactory.create(context, databaseName)
        try {
            database.useReaderConnection { reader ->
                reader.usePrepared("PRAGMA user_version") { statement ->
                    assertTrue(statement.step())
                }
            }
            database.close()
            RestoreDatabaseIntegrityValidator.validate(context, databaseDirectory, databaseName)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun missingOriginalMoveLedgerFailsClosedWithoutChangingCandidates() = runBlocking {
        val directory = newDirectory()
        try {
            val operationId = UUID.randomUUID().toString()
            val journal = RestoreJournalRecord(
                operationId = operationId,
                phase = RestoreJournalPhase.ROLLBACK_STARTED,
                createdAtEpochMillis = System.currentTimeMillis(),
                stagedDatabaseName = "med-cabine-restore-$operationId.db",
                rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
            )
            val live = File(directory, "med-cabine.db").apply { writeText("failed-installed-candidate") }
            val rollback = File(directory, journal.rollbackDatabaseName).apply { writeText("original-database") }
            RestoreJournalStore(directory).write(journal)

            val decision = AndroidRestoreStartupInspector(directory) { }.inspect()

            assertEquals(
                UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.route
            )
            assertEquals(RestoreJournalPhase.ROLLBACK_STARTED, RestoreJournalStore(directory).read()?.phase)
            assertEquals("failed-installed-candidate", live.readText())
            assertEquals("original-database", rollback.readText())
        } finally {
            directory.deleteRecursively()
        }
    }
}
