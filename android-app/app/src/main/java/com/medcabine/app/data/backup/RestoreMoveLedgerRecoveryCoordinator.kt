package com.medcabine.app.data.backup

import java.io.IOException

/**
 * Reconciles all four restore move ledgers against one fresh, internally consistent
 * inventory and durably persists every changed ledger before exposing recovery evidence.
 *
 * This coordinator never moves or deletes files. A successful result is the only
 * supported input to the ledger-aware recovery planner.
 */
internal object RestoreMoveLedgerRecoveryCoordinator {
    @Throws(IOException::class)
    fun reconcileAndPersist(
        journal: RestoreJournalRecord,
        stores: Map<RestoreMoveLeg, DatabaseFileMoveLedgerPersistence>,
        inventories: Map<RestoreMoveLeg, RestoreMoveLedgerReconciler.Endpoints>
    ): PersistedRestoreMoveLedgers {
        if (stores.keys != RestoreMoveLeg.entries.toSet()) {
            throw IOException("Recovery requires one durable ledger store for every declared move leg.")
        }

        val before = linkedMapOf<RestoreMoveLeg, DatabaseFileMoveLedger>()
        for (leg in RestoreMoveLeg.entries) {
            stores.getValue(leg).read()?.let { before[leg] = it }
        }
        RestoreMoveLedgerSet.validate(journal, before.values)

        val reconciled = RestoreMoveLedgerReconciler.reconcile(journal, before.values, inventories)
        for (leg in RestoreMoveLeg.entries) {
            val next = reconciled[leg]
            if (next != null && before[leg] != next) {
                persistAndVerify(stores.getValue(leg), next)
            }
        }

        // Re-read every store, including stores that were previously empty. This catches
        // uncertain writes and unexpected concurrent/stale ledger creation before a
        // caller is allowed to make a recovery decision.
        val verified = linkedMapOf<RestoreMoveLeg, DatabaseFileMoveLedger>()
        for (leg in RestoreMoveLeg.entries) {
            val actual = stores.getValue(leg).read()
            val expected = reconciled[leg]
            if (actual != expected) {
                throw IOException("Durable move-ledger state could not be verified for $leg.")
            }
            if (actual != null) verified[leg] = actual
        }

        RestoreMoveLedgerSet.validate(journal, verified.values)
        if (verified.values.any { ledger ->
                ledger.entries.any { it.status == DatabaseFileMoveLedger.Status.MOVE_INTENT }
            }
        ) {
            throw IOException("A move intent remains unresolved; recovery must preserve every candidate.")
        }

        return PersistedRestoreMoveLedgers(journal.operationId, verified)
    }

    private fun persistAndVerify(
        store: DatabaseFileMoveLedgerPersistence,
        next: DatabaseFileMoveLedger
    ) {
        try {
            store.write(next)
        } catch (writeFailure: Exception) {
            val actual = try {
                store.read()
            } catch (readFailure: Exception) {
                writeFailure.addSuppressed(readFailure)
                throw IOException("Move-ledger write outcome is uncertain and reread failed.", writeFailure)
            }
            if (actual == next &&
                writeFailure is DurablePersistenceWriteException &&
                writeFailure.durabilityConfirmed
            ) return
            throw IOException(
                if (actual == next) {
                    "Move ledger is readable, but directory fsync was not confirmed; recovery evidence is not durable."
                } else {
                    "Move-ledger write was not confirmed by rereading durable state."
                },
                writeFailure
            )
        }
    }
}

/**
 * Immutable evidence that all declared ledgers were reread, reconciled against the
 * supplied inventories, and durably verified. The planner also checks the restore ID.
 */
internal class PersistedRestoreMoveLedgers internal constructor(
    val restoreOperationId: String,
    ledgers: Map<RestoreMoveLeg, DatabaseFileMoveLedger>
) {
    private val byLeg = ledgers.toMap()
    val ledgers: Collection<DatabaseFileMoveLedger>
        get() = byLeg.values.toList()
}
