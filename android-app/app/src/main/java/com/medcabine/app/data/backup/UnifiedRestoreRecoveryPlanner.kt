package com.medcabine.app.data.backup

/**
 * Single entry point for restart-recovery decisions.
 *
 * Ordinary phases are decided from the journal plus the inspected file layout.
 * Rollback phases are deliberately routed through durable, reconciled move-ledger
 * evidence; the legacy layout planner must never decide those phases on its own.
 * This is a pure dispatcher: it performs no I/O, moves, or deletion.
 */
internal object UnifiedRestoreRecoveryPlanner {
    fun decide(
        snapshot: RestoreRecoverySnapshot,
        persistedLedgers: PersistedRestoreMoveLedgers? = null
    ): UnifiedRestoreRecoveryDecision {
        val journal = snapshot.journal
        val rollbackPhase = journal?.phase == RestoreJournalPhase.ROLLBACK_STARTED ||
            journal?.phase == RestoreJournalPhase.FAILED_INSTALL_STAGED

        if (!rollbackPhase) {
            if (persistedLedgers != null) {
                return UnifiedRestoreRecoveryDecision.preserve(
                    "Ledger evidence was supplied for a phase that is not ledger-aware; reject the inconsistent recovery input."
                )
            }
            return UnifiedRestoreRecoveryDecision.fromJournal(
                RestoreJournalRecoveryPlanner.decide(snapshot)
            )
        }

        if (persistedLedgers == null) {
            return UnifiedRestoreRecoveryDecision.preserve(
                "Rollback recovery requires reconciled and durably reread evidence for all declared move-ledger stores."
            )
        }

        return UnifiedRestoreRecoveryDecision.fromLedger(
            RestoreLedgerRecoveryPlanner.decide(journal!!, persistedLedgers)
        )
    }
}

internal data class UnifiedRestoreRecoveryDecision(
    val route: Route,
    val journalDecision: RestoreRecoveryDecision?,
    val ledgerDecision: RestoreLedgerRecoveryDecision?
) {
    enum class Route {
        JOURNAL_LAYOUT,
        DURABLE_MOVE_LEDGERS,
        PRESERVE_FILES_AND_REQUIRE_REVIEW
    }

    init {
        require((journalDecision != null) xor (ledgerDecision != null)) {
            "A unified recovery decision must contain exactly one underlying decision."
        }
        require(
            route != Route.JOURNAL_LAYOUT || journalDecision != null
        ) { "Journal-layout route requires a journal decision." }
        require(
            route != Route.DURABLE_MOVE_LEDGERS || ledgerDecision != null
        ) { "Move-ledger route requires a ledger decision." }
        require(
            route != Route.PRESERVE_FILES_AND_REQUIRE_REVIEW ||
                journalDecision?.action == RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW ||
                ledgerDecision?.action == RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW
        ) { "Preserve route must contain a fail-closed decision." }
    }

    companion object {
        fun fromJournal(decision: RestoreRecoveryDecision) =
            UnifiedRestoreRecoveryDecision(
                if (decision.action == RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW) {
                    Route.PRESERVE_FILES_AND_REQUIRE_REVIEW
                } else Route.JOURNAL_LAYOUT,
                journalDecision = decision,
                ledgerDecision = null
            )

        fun fromLedger(decision: RestoreLedgerRecoveryDecision) =
            UnifiedRestoreRecoveryDecision(
                if (decision.action == RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW) {
                    Route.PRESERVE_FILES_AND_REQUIRE_REVIEW
                } else Route.DURABLE_MOVE_LEDGERS,
                journalDecision = null,
                ledgerDecision = decision
            )

        fun preserve(reason: String) = fromJournal(
            RestoreRecoveryDecision(RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, reason)
        )
    }
}
