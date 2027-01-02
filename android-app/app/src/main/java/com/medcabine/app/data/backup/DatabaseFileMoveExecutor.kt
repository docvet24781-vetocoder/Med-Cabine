package com.medcabine.app.data.backup

import java.io.IOException

/**
 * Executes one database-file-set move using durable write-ahead intent.
 *
 * Ordering is strict: persist intent -> re-inspect -> atomic member rename ->
 * directory fsync -> verify inventory -> persist MOVED. It never deletes files.
 */
internal class DatabaseFileMoveExecutor(
    private val fileOperations: DatabaseFileOperations,
    private val ledgerPersistence: DatabaseFileMoveLedgerPersistence
) {
    @Throws(IOException::class)
    fun execute(initialLedger: DatabaseFileMoveLedger): DatabaseFileMoveLedger =
        synchronized(PROCESS_EXECUTION_LOCK) {
            executeLocked(initialLedger)
        }

    private fun executeLocked(initialLedger: DatabaseFileMoveLedger): DatabaseFileMoveLedger {
        var ledger = ledgerPersistence.read() ?: initialLedger.also(::persistVerified)
        requireSameOperation(ledger, initialLedger)

        for (member in DatabaseFileSet.Member.entries) {
            var inventory = inspectBoth(ledger)
            val sourcePresent = presence(inventory.first, member) == DatabaseFileSet.Presence.REGULAR_FILE
            val destinationPresent = presence(inventory.second, member) == DatabaseFileSet.Presence.REGULAR_FILE

            val reconciled = ledger.reconcile(member, sourcePresent, destinationPresent)
            if (reconciled != ledger) {
                if (reconciled.entries.single { it.member == member }.status ==
                    DatabaseFileMoveLedger.Status.MOVED
                ) {
                    // A prior process may have renamed the member and died before fsync
                    // or before committing MOVED. Make the directory durable first.
                    fileOperations.syncDirectory()
                }
                persistVerified(reconciled)
                ledger = reconciled
            }

            val status = ledger.entries.single { it.member == member }.status
            if (status != DatabaseFileMoveLedger.Status.PENDING) continue

            val intent = ledger.beginMove(member)
            persistVerified(intent)
            ledger = intent

            // Recheck immediately after durable intent and before the irreversible rename.
            inventory = inspectBoth(ledger)
            val sourceState = presence(inventory.first, member)
            val destinationState = presence(inventory.second, member)
            if (sourceState != DatabaseFileSet.Presence.REGULAR_FILE ||
                destinationState != DatabaseFileSet.Presence.ABSENT
            ) {
                throw IOException("Move preconditions changed after intent; preserving all candidates.")
            }

            try {
                fileOperations.moveAtomically(
                    member = member,
                    sourceDatabaseName = ledger.sourceDatabaseName,
                    destinationDatabaseName = ledger.destinationDatabaseName
                )
            } catch (moveFailure: Exception) {
                // The move call may throw after the underlying atomic rename. Never infer
                // the outcome from the exception; inspect both sides and reconcile.
                val afterFailure = try {
                    inspectBoth(ledger)
                } catch (inspectionFailure: Exception) {
                    moveFailure.addSuppressed(inspectionFailure)
                    throw IOException("Move outcome is uncertain; preserve both candidates.", moveFailure)
                }
                val resolved = try {
                    ledger.reconcile(
                        member,
                        presence(afterFailure.first, member) == DatabaseFileSet.Presence.REGULAR_FILE,
                        presence(afterFailure.second, member) == DatabaseFileSet.Presence.REGULAR_FILE
                    )
                } catch (reconcileFailure: Exception) {
                    moveFailure.addSuppressed(reconcileFailure)
                    throw IOException("Move outcome is ambiguous; preserve both candidates.", moveFailure)
                }

                when (resolved.entries.single { it.member == member }.status) {
                    DatabaseFileMoveLedger.Status.PENDING -> {
                        persistVerified(resolved)
                        throw asIoException("Atomic move failed before completion.", moveFailure)
                    }
                    DatabaseFileMoveLedger.Status.MOVED -> {
                        fileOperations.syncDirectory()
                        persistVerified(resolved)
                        ledger = resolved
                    }
                    else -> throw IOException("Unexpected move reconciliation state; preserving candidates.", moveFailure)
                }
                continue
            }

            // A sync failure deliberately leaves durable MOVE_INTENT for restart recovery.
            fileOperations.syncDirectory()
            val afterMove = inspectBoth(ledger)
            if (presence(afterMove.first, member) != DatabaseFileSet.Presence.ABSENT ||
                presence(afterMove.second, member) != DatabaseFileSet.Presence.REGULAR_FILE
            ) {
                throw IOException("Post-move inventory is ambiguous; preserving all candidates.")
            }
            val moved = ledger.markMoved(member)
            persistVerified(moved)
            ledger = moved
        }

        if (!ledger.isComplete) throw IOException("Database file move is incomplete.")
        return ledger
    }

    private fun inspectBoth(
        ledger: DatabaseFileMoveLedger
    ): Pair<DatabaseFileSet.Snapshot, DatabaseFileSet.Snapshot> {
        val source = fileOperations.inspect(ledger.sourceDatabaseName)
        val destination = fileOperations.inspect(ledger.destinationDatabaseName)
        if (source.databaseName != ledger.sourceDatabaseName ||
            destination.databaseName != ledger.destinationDatabaseName ||
            !source.isSafe || !destination.isSafe
        ) throw IOException("Database file inventory is unsafe or mismatched.")
        return source to destination
    }

    private fun presence(
        snapshot: DatabaseFileSet.Snapshot,
        member: DatabaseFileSet.Member
    ): DatabaseFileSet.Presence = snapshot.entries.single { it.member == member }.presence

    private fun requireSameOperation(
        persisted: DatabaseFileMoveLedger,
        requested: DatabaseFileMoveLedger
    ) {
        if (persisted.operationId != requested.operationId ||
            persisted.sourceDatabaseName != requested.sourceDatabaseName ||
            persisted.destinationDatabaseName != requested.destinationDatabaseName
        ) throw IOException("A different move operation is already persisted.")
    }

    /**
     * If write throws, read back the committed ledger. Continue only when the exact
     * desired state is present; never guess whether an atomic rename committed.
     */
    private fun persistVerified(next: DatabaseFileMoveLedger) {
        try {
            ledgerPersistence.write(next)
        } catch (writeFailure: Exception) {
            val committed = try {
                ledgerPersistence.read()
            } catch (readFailure: Exception) {
                writeFailure.addSuppressed(readFailure)
                throw IOException("Move ledger write outcome is uncertain and reread failed.", writeFailure)
            }
            if (committed == next &&
                writeFailure is DurablePersistenceWriteException &&
                writeFailure.durabilityConfirmed
            ) return
            throw IOException(
                if (committed == next) {
                    "Move ledger is readable, but directory fsync was not confirmed; refusing to move database files."
                } else {
                    "Move ledger write was not confirmed by rereading durable state."
                },
                writeFailure
            )
        }
    }

    private fun asIoException(message: String, failure: Exception): IOException =
        if (failure is IOException) failure else IOException(message, failure)

    companion object {
        // Serialize the entire operation, not only an individual rename. This is
        // process-wide protection; it is not a substitute for a multiprocess lock.
        private val PROCESS_EXECUTION_LOCK = Any()
    }
}
