package com.medcabine.app.data.backup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedRestoreRecoveryPlannerTest {
    private val operationId = "123e4567-e89b-42d3-a456-426614174000"
    private val journal = journal(RestoreJournalPhase.ROLLBACK_STARTED)
    private val originalLedger = ledger(
        journal,
        RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
        DatabaseFileMoveLedger.Status.MOVED
    )

    @Test fun noJournalUsesOrdinaryJournalLayoutRoute() {
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(null))
        assertEquals(UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT, result.route)
        assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, result.journalDecision?.action)
        assertNull(result.ledgerDecision)
    }

    @Test fun nonRollbackPhaseDelegatesToJournalLayoutPlanner() {
        val prepared = journal(RestoreJournalPhase.PREPARED)
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(prepared, live = true))
        assertEquals(UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT, result.route)
        assertEquals(RestoreRecoveryAction.ABORT_PREPARED_RESTORE, result.journalDecision?.action)
        assertNull(result.ledgerDecision)
    }

    @Test fun rollbackWithoutDurableEvidencePreservesFiles() {
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(journal, rollback = true))
        assertEquals(UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.route)
        assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.journalDecision?.action)
    }

    @Test fun rollbackUsesDurableLedgerPlanner() {
        val evidence = evidence(journal, originalLedger)
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(journal, rollback = true), evidence)
        assertEquals(UnifiedRestoreRecoveryDecision.Route.DURABLE_MOVE_LEDGERS, result.route)
        assertNull(result.journalDecision)
        assertEquals(RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE, result.ledgerDecision?.action)
    }

    @Test fun mismatchedOperationEvidencePreservesFiles() {
        val evidence = evidence(journal, originalLedger)
        val other = journal(RestoreJournalPhase.ROLLBACK_STARTED, "123e4567-e89b-42d3-a456-426614174001")
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(other, rollback = true), evidence)
        assertEquals(UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.route)
        assertEquals(
            RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
            result.ledgerDecision?.action
        )
    }

    @Test fun failedInstallStagedPhaseAlsoRequiresLedgerEvidence() {
        val failed = journal(RestoreJournalPhase.FAILED_INSTALL_STAGED)
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(failed, rollback = true), evidence(failed, originalLedger(failed)))
        assertEquals(UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.route)
        assertEquals(
            RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
            result.ledgerDecision?.action
        )
    }

    @Test fun unexpectedLedgerEvidenceForNonRollbackPhaseIsRejected() {
        val prepared = journal(RestoreJournalPhase.PREPARED)
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(prepared), evidence(prepared))
        assertEquals(UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.route)
        assertEquals(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.journalDecision?.action)
    }

    @Test fun missingOriginalLedgerInEvidenceFailsClosed() {
        val result = UnifiedRestoreRecoveryPlanner.decide(snapshot(journal, rollback = true), evidence(journal))
        assertEquals(UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.route)
        assertEquals(
            RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
            result.ledgerDecision?.action
        )
        assertTrue(result.ledgerDecision?.reason?.isNotBlank() == true)
        assertNotNull(result.ledgerDecision)
    }

    private fun snapshot(
        record: RestoreJournalRecord?,
        live: Boolean = false,
        staged: Boolean = false,
        rollback: Boolean = false
    ) = RestoreRecoverySnapshot(record, live, staged, rollback)

    private fun evidence(
        record: RestoreJournalRecord,
        ledger: DatabaseFileMoveLedger? = null
    ) = PersistedRestoreMoveLedgers(
        record.operationId,
        if (ledger == null) emptyMap() else mapOf(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to ledger)
    )

    private fun journal(
        phase: RestoreJournalPhase,
        id: String = operationId
    ) = RestoreJournalRecord(
        operationId = id,
        phase = phase,
        createdAtEpochMillis = 1800000000000L,
        stagedDatabaseName = "med-cabine-restore-$id.db",
        rollbackDatabaseName = "med-cabine-rollback-$id.db"
    )

    private fun originalLedger(record: RestoreJournalRecord) =
        ledger(record, RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVED)

    private fun ledger(
        record: RestoreJournalRecord,
        leg: RestoreMoveLeg,
        status: DatabaseFileMoveLedger.Status
    ): DatabaseFileMoveLedger {
        val (source, destination, id) = when (leg) {
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> Triple(
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                record.rollbackDatabaseName,
                record.originalMoveOperationId
            )
            RestoreMoveLeg.STAGED_TO_LIVE -> Triple(
                record.stagedDatabaseName,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                record.installMoveOperationId
            )
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> Triple(
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                record.stagedDatabaseName,
                record.failedInstallMoveOperationId
            )
            RestoreMoveLeg.ROLLBACK_TO_LIVE -> Triple(
                record.rollbackDatabaseName,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                record.rollbackMoveOperationId
            )
        }
        val sourceSnapshot = DatabaseFileSet.Snapshot(
            source,
            DatabaseFileSet.Member.entries.map { member ->
                DatabaseFileSet.Entry(
                    member,
                    File("/test/$source${member.suffix}"),
                    if (member == DatabaseFileSet.Member.DATABASE) DatabaseFileSet.Presence.REGULAR_FILE
                    else DatabaseFileSet.Presence.ABSENT
                )
            }
        )
        return DatabaseFileMoveLedger.fromSnapshot(id, source, destination, sourceSnapshot)
            .copy(entries = DatabaseFileSet.Member.entries.map { member ->
                DatabaseFileMoveLedger.Entry(
                    member,
                    if (member == DatabaseFileSet.Member.DATABASE) status
                    else DatabaseFileMoveLedger.Status.ABSENT
                )
            })
    }
}
