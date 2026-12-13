package com.medcabine.app.data.backup

import java.io.IOException

/**
 * Reconciles each durable move ledger against fresh inventories of both endpoints.
 *
 * This is deliberately read-only: it returns corrected in-memory ledger snapshots but
 * never persists them, moves files, or authorizes cleanup. The caller must durably write
 * every changed ledger before taking any subsequent recovery action.
 */
internal object RestoreMoveLedgerReconciler {
    data class Endpoints(
        val source: DatabaseFileSet.Snapshot,
        val destination: DatabaseFileSet.Snapshot
    )

    fun reconcile(
        journal: RestoreJournalRecord,
        persistedLedgers: Collection<DatabaseFileMoveLedger>,
        inventories: Map<RestoreMoveLeg, Endpoints>
    ): Map<RestoreMoveLeg, DatabaseFileMoveLedger> {
        if (inventories.keys != RestoreMoveLeg.entries.toSet()) {
            throw IOException("Recovery requires fresh source and destination inventories for all four move legs.")
        }

        val bindings = expectedBindings(journal)
        val validated = RestoreMoveLedgerSet.validate(journal, persistedLedgers)
        val reconciled = linkedMapOf<RestoreMoveLeg, DatabaseFileMoveLedger>()
        val observedInventories = linkedMapOf<String, DatabaseFileSet.Snapshot>()

        for (leg in RestoreMoveLeg.entries) {
            val binding = bindings.getValue(leg)
            val endpoints = inventories.getValue(leg)
            val source = endpoints.source
            val destination = endpoints.destination

            if (source.databaseName != binding.source ||
                destination.databaseName != binding.destination ||
                !hasCompleteMemberSet(source) || !hasCompleteMemberSet(destination) ||
                !source.isSafe || !destination.isSafe
            ) {
                throw IOException("Move-leg inventory is unsafe or does not match its journal-declared endpoints.")
            }
            for (snapshot in listOf(source, destination)) {
                val previous = observedInventories.putIfAbsent(snapshot.databaseName, snapshot)
                if (previous != null && previous != snapshot) {
                    throw IOException("The same database endpoint produced inconsistent inventories across move legs.")
                }
            }

            val ledger = validated[leg]
            if (ledger == null) {
                // The rollback name is unique to this restore and starts empty. For
                // other legs, the destination may legitimately contain a database
                // owned by an earlier phase (not by this move). Phase-aware planning
                // must interpret those files; this reconciler must not invent a ledger.
                if (leg == RestoreMoveLeg.ORIGINAL_TO_ROLLBACK && !destination.isEmpty) {
                    throw IOException("Restore rollback destination contains files but its original-move ledger is missing.")
                }
                continue
            }

            // Keep the non-null invariant explicit: the validated ledger is known to
            // exist after the null branch above, and every reconciliation returns a ledger.
            var next: DatabaseFileMoveLedger = ledger
            for (member in DatabaseFileSet.Member.entries) {
                val sourcePresence = presence(source, member)
                val destinationPresence = presence(destination, member)
                if (sourcePresence == DatabaseFileSet.Presence.INVALID ||
                    destinationPresence == DatabaseFileSet.Presence.INVALID
                ) {
                    throw IOException("Invalid filesystem member encountered during move-ledger reconciliation.")
                }
                next = next.reconcile(
                    member = member,
                    sourceExists = sourcePresence == DatabaseFileSet.Presence.REGULAR_FILE,
                    destinationExists = destinationPresence == DatabaseFileSet.Presence.REGULAR_FILE
                )
            }
            reconciled[leg] = next
        }
        return reconciled.toMap()
    }

    private fun hasCompleteMemberSet(snapshot: DatabaseFileSet.Snapshot): Boolean =
        snapshot.entries.map { it.member } == DatabaseFileSet.Member.entries

    private fun presence(
        snapshot: DatabaseFileSet.Snapshot,
        member: DatabaseFileSet.Member
    ): DatabaseFileSet.Presence = snapshot.entries.single { it.member == member }.presence

    private fun expectedBindings(
        journal: RestoreJournalRecord
    ): Map<RestoreMoveLeg, Binding> = mapOf(
        RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to Binding(
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
            journal.rollbackDatabaseName
        ),
        RestoreMoveLeg.STAGED_TO_LIVE to Binding(
            journal.stagedDatabaseName,
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
        ),
        RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to Binding(
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
            journal.stagedDatabaseName
        ),
        RestoreMoveLeg.ROLLBACK_TO_LIVE to Binding(
            journal.rollbackDatabaseName,
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
        )
    )

    private data class Binding(val source: String, val destination: String)
}
