package com.medcabine.app.data.backup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class RestoreLedgerRecoveryPlannerTest {
    private val journal = RestoreJournalRecord(
        operationId = "123e4567-e89b-42d3-a456-426614174000",
        phase = RestoreJournalPhase.ROLLBACK_STARTED,
        createdAtEpochMillis = 1800000000000L,
        stagedDatabaseName = "med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db",
        rollbackDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db"
    )

    @Test fun missingOriginalMoveLedgerPreservesAllFiles() {
        assertAction(RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, emptyList())
    }

    @Test fun unreconciledMoveIntentPreservesAllFiles() {
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVE_INTENT)
        assertAction(RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, listOf(original))
    }

    @Test fun installedCandidateMustBeStagedBeforeOriginalRollback() {
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)
        val install = ledger(RestoreMoveLeg.STAGED_TO_LIVE, DatabaseFileMoveLedger.Status.MOVED)
        assertAction(
            RestoreLedgerRecoveryAction.STAGE_FAILED_INSTALL_DATABASE,
            listOf(original, install)
        )
    }

    @Test fun incompleteFailedInstallMoveMustBeResumed() {
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)
        val install = ledger(RestoreMoveLeg.STAGED_TO_LIVE, DatabaseFileMoveLedger.Status.MOVED)
        val failedInstall = ledger(
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
            DatabaseFileMoveLedger.Status.PENDING
        )
        assertAction(
            RestoreLedgerRecoveryAction.STAGE_FAILED_INSTALL_DATABASE,
            listOf(original, install, failedInstall)
        )
    }

    @Test fun untouchedInstallAllowsOriginalRollback() {
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)
        val install = ledger(RestoreMoveLeg.STAGED_TO_LIVE, DatabaseFileMoveLedger.Status.PENDING)
        assertAction(
            RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE,
            listOf(original, install)
        )
    }

    @Test fun incompleteRollbackMoveMustBeResumed() {
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)
        val rollback = ledger(RestoreMoveLeg.ROLLBACK_TO_LIVE, DatabaseFileMoveLedger.Status.PENDING)
        assertAction(
            RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE,
            listOf(original, rollback)
        )
    }

    @Test fun completeRollbackRequiresDurableRolledBackJournalTransition() {
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)
        val rollback = ledger(RestoreMoveLeg.ROLLBACK_TO_LIVE, DatabaseFileMoveLedger.Status.MOVED)
        assertAction(
            RestoreLedgerRecoveryAction.PERSIST_ROLLED_BACK_PHASE,
            listOf(original, rollback)
        )
    }

    @Test fun failedInstallStagedPhaseRejectsMissingFailedInstallLedger() {
        val stagedJournal = journal.copy(phase = RestoreJournalPhase.FAILED_INSTALL_STAGED)
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)
        val install = ledger(RestoreMoveLeg.STAGED_TO_LIVE, DatabaseFileMoveLedger.Status.MOVED)
        val result = RestoreLedgerRecoveryPlanner.decideReconciled(stagedJournal, listOf(original, install))
        assertEquals(RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.action)
    }

    @Test fun ledgerWithWrongOperationIdentityFailsClosed() {
        val original = ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)
            .copy(operationId = "123e4567-e89b-42d3-a456-426614174099")
        assertAction(RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, listOf(original))
    }

    private fun assertAction(
        expected: RestoreLedgerRecoveryAction,
        ledgers: Collection<DatabaseFileMoveLedger>
    ) {
        assertEquals(expected, RestoreLedgerRecoveryPlanner.decideReconciled(journal, ledgers).action)
    }

    private fun ledger(
        leg: RestoreMoveLeg,
        databaseStatus: DatabaseFileMoveLedger.Status
    ): DatabaseFileMoveLedger {
        val (source, destination, operationId) = when (leg) {
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> Triple(
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                journal.rollbackDatabaseName,
                journal.originalMoveOperationId
            )
            RestoreMoveLeg.STAGED_TO_LIVE -> Triple(
                journal.stagedDatabaseName,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                journal.installMoveOperationId
            )
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> Triple(
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                journal.stagedDatabaseName,
                journal.failedInstallMoveOperationId
            )
            RestoreMoveLeg.ROLLBACK_TO_LIVE -> Triple(
                journal.rollbackDatabaseName,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                journal.rollbackMoveOperationId
            )
        }
        val snapshot = DatabaseFileSet.Snapshot(
            databaseName = source,
            entries = DatabaseFileSet.Member.entries.map { member ->
                DatabaseFileSet.Entry(
                    member = member,
                    file = File("/test/" + source + member.suffix),
                    presence = if (member == DatabaseFileSet.Member.DATABASE) {
                        DatabaseFileSet.Presence.REGULAR_FILE
                    } else {
                        DatabaseFileSet.Presence.ABSENT
                    }
                )
            }
        )
        return DatabaseFileMoveLedger.fromSnapshot(
            operationId = operationId,
            sourceDatabaseName = source,
            destinationDatabaseName = destination,
            snapshot = snapshot
        ).copy(entries = DatabaseFileSet.Member.entries.map { member ->
            DatabaseFileMoveLedger.Entry(
                member,
                if (member == DatabaseFileSet.Member.DATABASE) databaseStatus
                else DatabaseFileMoveLedger.Status.ABSENT
            )
        })
    }
}
