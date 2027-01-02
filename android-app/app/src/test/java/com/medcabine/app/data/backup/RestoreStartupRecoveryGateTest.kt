package com.medcabine.app.data.backup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreStartupRecoveryGateTest {
    private val id = "123e4567-e89b-42d3-a456-426614174000"

    @Test fun ordinaryStartupDoesNotRequestLedgerReconciliation() {
        var reconciled = false
        val result = RestoreStartupRecoveryGate.inspect(
            readSnapshot = { RestoreRecoverySnapshot(null, true, false, false) },
            reconcileRollback = { reconciled = true; error("must not run") }
        )
        assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, result.journalDecision?.action)
        assertFalse(reconciled)
    }

    @Test fun rollbackPhaseRequiresReconciledDurableEvidence() {
        val journal = journal(RestoreJournalPhase.ROLLBACK_STARTED)
        var received: RestoreJournalRecord? = null
        val result = RestoreStartupRecoveryGate.inspect(
            readSnapshot = { RestoreRecoverySnapshot(journal, false, false, true) },
            reconcileRollback = { received = it; evidence(it) }
        )
        assertEquals(journal, received)
        assertEquals(RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.ledgerDecision?.action)
    }

    @Test fun missingRollbackEvidenceFailsClosed() {
        val journal = journal(RestoreJournalPhase.FAILED_INSTALL_STAGED)
        val result = RestoreStartupRecoveryGate.inspect(
            readSnapshot = { RestoreRecoverySnapshot(journal, false, true, true) },
            reconcileRollback = { throw java.io.IOException("ledger unreadable") }
        )
        assertEquals(UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.route)
        assertTrue(result.journalDecision?.reason?.contains("ledger unreadable") == true)
    }

    @Test fun corruptJournalInspectionFailsClosed() {
        val result = RestoreStartupRecoveryGate.inspect(
            readSnapshot = { throw java.io.IOException("journal checksum mismatch") },
            reconcileRollback = { error("must not run") }
        )
        assertEquals(UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW, result.route)
        assertTrue(result.journalDecision?.reason?.contains("checksum mismatch") == true)
    }

    @Test fun nonRollbackJournalNeverConsumesLedgerEvidence() {
        val journal = journal(RestoreJournalPhase.PREPARED)
        var reconciled = false
        val result = RestoreStartupRecoveryGate.inspect(
            readSnapshot = { RestoreRecoverySnapshot(journal, true, false, false) },
            reconcileRollback = { reconciled = true; evidence(it) }
        )
        assertEquals(RestoreRecoveryAction.ABORT_PREPARED_RESTORE, result.journalDecision?.action)
        assertFalse(reconciled)
    }

    private fun journal(phase: RestoreJournalPhase) = RestoreJournalRecord(
        operationId = id,
        phase = phase,
        createdAtEpochMillis = 1800000000000L,
        stagedDatabaseName = "med-cabine-restore-$id.db",
        rollbackDatabaseName = "med-cabine-rollback-$id.db"
    )

    private fun evidence(record: RestoreJournalRecord) = PersistedRestoreMoveLedgers(
        record.operationId,
        emptyMap()
    )
}
