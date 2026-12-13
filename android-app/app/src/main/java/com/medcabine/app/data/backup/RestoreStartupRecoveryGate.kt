package com.medcabine.app.data.backup

import java.util.concurrent.CancellationException

/**
 * Fail-closed orchestration boundary for process startup.
 *
 * The Android adapter supplies a fresh filesystem snapshot and, only for rollback
 * phases, reconciled durable ledger evidence. This gate never moves or deletes files
 * and never opens Room. Any inspection/reconciliation exception blocks startup.
 */
internal object RestoreStartupRecoveryGate {
    fun inspect(
        readSnapshot: () -> RestoreRecoverySnapshot,
        reconcileRollback: (RestoreJournalRecord) -> PersistedRestoreMoveLedgers
    ): UnifiedRestoreRecoveryDecision {
        return try {
            val snapshot = readSnapshot()
            val journal = snapshot.journal
            val rollbackPhase = journal?.phase == RestoreJournalPhase.ROLLBACK_STARTED ||
                journal?.phase == RestoreJournalPhase.FAILED_INSTALL_STAGED
            val evidence = if (rollbackPhase) {
                reconcileRollback(checkNotNull(journal))
            } else {
                null
            }
            UnifiedRestoreRecoveryPlanner.decide(snapshot, evidence)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            UnifiedRestoreRecoveryDecision.preserve(
                "Startup restore inspection could not be completed safely; preserve all database candidates. " +
                    (failure.message?.takeIf(String::isNotBlank) ?: failure.javaClass.simpleName)
            )
        }
    }
}
