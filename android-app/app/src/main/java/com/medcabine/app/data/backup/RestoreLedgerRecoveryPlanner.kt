package com.medcabine.app.data.backup

/**
 * Pure, fail-closed decision model for the two rollback journal phases.
 *
 * Input ledgers must already have been reconciled against fresh inventories and
 * durably persisted by the caller. This planner performs no I/O and never authorizes
 * deletion. It only chooses the next recoverable move or journal transition.
 */
internal object RestoreLedgerRecoveryPlanner {
    /**
     * Production entry point: decisions require evidence returned only after the
     * coordinator has reconciled and reread every durable move-ledger store.
     */
    fun decide(
        journal: RestoreJournalRecord,
        persisted: PersistedRestoreMoveLedgers
    ): RestoreLedgerRecoveryDecision {
        if (journal.operationId != persisted.restoreOperationId) {
            return preserve("Persisted move-ledger evidence belongs to another restore operation.")
        }
        return decideReconciled(journal, persisted.ledgers)
    }

    internal fun decideReconciled(
        journal: RestoreJournalRecord,
        ledgers: Collection<DatabaseFileMoveLedger>
    ): RestoreLedgerRecoveryDecision {
        if (journal.phase != RestoreJournalPhase.ROLLBACK_STARTED &&
            journal.phase != RestoreJournalPhase.FAILED_INSTALL_STAGED
        ) {
            return preserve("Ledger-aware rollback planning is only valid during rollback phases.")
        }

        val validated = runCatching { RestoreMoveLedgerSet.validate(journal, ledgers) }
            .getOrElse { return preserve("Move-ledger identity validation failed; preserve every candidate.") }

        // A MOVE_INTENT is not a reconciled state. Never make a recovery decision
        // until the caller has inspected both endpoints and persisted the result.
        if (ledgers.any { ledger -> ledger.entries.any { it.status == DatabaseFileMoveLedger.Status.MOVE_INTENT } }) {
            return preserve("At least one move intent has not been reconciled and durably persisted.")
        }

        val original = validated[RestoreMoveLeg.ORIGINAL_TO_ROLLBACK]
        if (original == null || !original.isComplete) {
            return preserve("The original database is not proven complete in rollback storage.")
        }

        val install = validated[RestoreMoveLeg.STAGED_TO_LIVE]
        val failedInstall = validated[RestoreMoveLeg.FAILED_INSTALL_TO_STAGING]
        val rollback = validated[RestoreMoveLeg.ROLLBACK_TO_LIVE]

        val installedCandidateMayExist = install?.entries?.any {
            it.status == DatabaseFileMoveLedger.Status.MOVED
        } == true

        if (failedInstall != null && install == null) {
            return preserve("A failed-install move exists without its prerequisite install ledger.")
        }

        if (journal.phase == RestoreJournalPhase.FAILED_INSTALL_STAGED && failedInstall == null) {
            return preserve("Journal says failed install was staged, but its durable move ledger is missing.")
        }

        if (failedInstall != null && !failedInstall.isComplete) {
            return RestoreLedgerRecoveryDecision(
                RestoreLedgerRecoveryAction.STAGE_FAILED_INSTALL_DATABASE,
                "Resume moving the failed installed candidate back to staging before restoring the original."
            )
        }

        if (installedCandidateMayExist && failedInstall == null) {
            return RestoreLedgerRecoveryDecision(
                RestoreLedgerRecoveryAction.STAGE_FAILED_INSTALL_DATABASE,
                "The install ledger proves candidate files reached live storage; create/resume the failed-install move before rollback."
            )
        }

        if (rollback == null || !rollback.isComplete) {
            return RestoreLedgerRecoveryDecision(
                RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE,
                "The original database is safely retained and the rollback-to-live move is absent or incomplete."
            )
        }

        return RestoreLedgerRecoveryDecision(
            RestoreLedgerRecoveryAction.PERSIST_ROLLED_BACK_PHASE,
            "The rollback-to-live ledger proves the original database file set is fully restored; persist ROLLED_BACK before cleanup."
        )
    }

    private fun preserve(reason: String) = RestoreLedgerRecoveryDecision(
        RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
        reason
    )
}

internal data class RestoreLedgerRecoveryDecision(
    val action: RestoreLedgerRecoveryAction,
    val reason: String
)

internal enum class RestoreLedgerRecoveryAction {
    STAGE_FAILED_INSTALL_DATABASE,
    RESTORE_ORIGINAL_DATABASE,
    PERSIST_ROLLED_BACK_PHASE,
    PRESERVE_FILES_AND_REQUIRE_REVIEW
}
