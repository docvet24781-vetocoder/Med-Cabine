package com.medcabine.app.data.backup

import java.io.IOException

/**
 * Executes only the two rollback actions authorized by reconciled durable evidence.
 *
 * Each call performs one recoverable move leg at most, then persists the matching
 * journal phase. It never opens Room, deletes candidates, or cleans up backup files.
 * Callers must run this on an I/O dispatcher before creating a database session.
 */
internal class RestoreLedgerRecoveryExecutor(
    private val journalPersistence: RestoreJournalPersistence,
    private val moveStores: Map<RestoreMoveLeg, DatabaseFileMoveLedgerPersistence>,
    private val fileOperations: DatabaseFileOperations
) {
    @Throws(IOException::class)
    fun recover(expectedJournal: RestoreJournalRecord): RestoreLedgerRecoveryExecution =
        synchronized(PROCESS_RECOVERY_LOCK) {
            recoverLocked(expectedJournal)
        }

    private fun recoverLocked(
        expectedJournal: RestoreJournalRecord
    ): RestoreLedgerRecoveryExecution {
        val currentJournal = journalPersistence.read()
            ?: throw IOException("No committed restore journal exists; preserve every candidate.")
        if (currentJournal != expectedJournal) {
            throw IOException("Restore journal changed before recovery execution; preserve every candidate.")
        }
        if (currentJournal.phase != RestoreJournalPhase.ROLLBACK_STARTED &&
            currentJournal.phase != RestoreJournalPhase.FAILED_INSTALL_STAGED
        ) {
            throw IOException("Ledger recovery executor only accepts rollback journal phases.")
        }

        val inventory = inspectAllEndpoints(currentJournal)
        val persisted = RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
            currentJournal,
            moveStores,
            inventory
        )
        val decision = RestoreLedgerRecoveryPlanner.decide(currentJournal, persisted)

        val updatedJournal = when (decision.action) {
            RestoreLedgerRecoveryAction.STAGE_FAILED_INSTALL_DATABASE -> {
                executeMove(
                    currentJournal,
                    RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
                    currentJournal.liveDatabaseName(),
                    currentJournal.stagedDatabaseName
                )
                if (currentJournal.phase == RestoreJournalPhase.ROLLBACK_STARTED) {
                    persistJournalTransition(currentJournal, RestoreJournalPhase.FAILED_INSTALL_STAGED)
                } else {
                    currentJournal
                }
            }
            RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE -> {
                executeMove(
                    currentJournal,
                    RestoreMoveLeg.ROLLBACK_TO_LIVE,
                    currentJournal.rollbackDatabaseName,
                    currentJournal.liveDatabaseName()
                )
                persistJournalTransition(currentJournal, RestoreJournalPhase.ROLLED_BACK)
            }
            RestoreLedgerRecoveryAction.PERSIST_ROLLED_BACK_PHASE ->
                persistJournalTransition(currentJournal, RestoreJournalPhase.ROLLED_BACK)
            RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW ->
                currentJournal
        }

        return RestoreLedgerRecoveryExecution(decision, updatedJournal)
    }

    private fun inspectAllEndpoints(
        journal: RestoreJournalRecord
    ): Map<RestoreMoveLeg, RestoreMoveLedgerReconciler.Endpoints> {
        val live = fileOperations.inspect(LIVE_DATABASE_NAME)
        val staged = fileOperations.inspect(journal.stagedDatabaseName)
        val rollback = fileOperations.inspect(journal.rollbackDatabaseName)
        for (snapshot in listOf(live, staged, rollback)) {
            if (!snapshot.isSafe ||
                snapshot.entries.map { it.member } != DatabaseFileSet.Member.entries
            ) {
                throw IOException("A database file-set inventory is unsafe or incomplete.")
            }
        }
        return mapOf(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to
                RestoreMoveLedgerReconciler.Endpoints(live, rollback),
            RestoreMoveLeg.STAGED_TO_LIVE to
                RestoreMoveLedgerReconciler.Endpoints(staged, live),
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to
                RestoreMoveLedgerReconciler.Endpoints(live, staged),
            RestoreMoveLeg.ROLLBACK_TO_LIVE to
                RestoreMoveLedgerReconciler.Endpoints(rollback, live)
        )
    }

    private fun executeMove(
        journal: RestoreJournalRecord,
        leg: RestoreMoveLeg,
        sourceName: String,
        destinationName: String
    ) {
        val latestJournal = journalPersistence.read()
        if (latestJournal != journal) {
            throw IOException("Restore journal changed before a database move; preserve every candidate.")
        }
        val store = moveStores[leg]
            ?: throw IOException("The durable ledger store for $leg is missing.")
        val initialLedger = store.read() ?: run {
            val source = fileOperations.inspect(sourceName)
            val destination = fileOperations.inspect(destinationName)
            if (!source.isSafe || !destination.isSafe || !destination.isEmpty) {
                throw IOException("A new move leg requires a safe source and an empty destination.")
            }
            DatabaseFileMoveLedger.fromSnapshot(
                operationId = operationId(journal, leg),
                sourceDatabaseName = sourceName,
                destinationDatabaseName = destinationName,
                snapshot = source
            )
        }
        if (initialLedger.sourceDatabaseName != sourceName ||
            initialLedger.destinationDatabaseName != destinationName ||
            initialLedger.operationId != operationId(journal, leg)
        ) {
            throw IOException("Persisted move ledger does not match the requested rollback leg.")
        }
        val completed = DatabaseFileMoveExecutor(fileOperations, store).execute(initialLedger)
        if (!completed.isComplete) {
            throw IOException("Database move did not reach a fully durable completion state.")
        }
    }

    private fun persistJournalTransition(
        current: RestoreJournalRecord,
        nextPhase: RestoreJournalPhase
    ): RestoreJournalRecord {
        val next = current.transitionTo(nextPhase)
        try {
            journalPersistence.write(next)
        } catch (writeFailure: Exception) {
            val observed = try {
                journalPersistence.read()
            } catch (readFailure: Exception) {
                writeFailure.addSuppressed(readFailure)
                throw IOException("Journal transition outcome is uncertain and reread failed.", writeFailure)
            }
            if (observed == next &&
                writeFailure is DurablePersistenceWriteException &&
                writeFailure.durabilityConfirmed
            ) return next
            throw IOException(
                if (observed == next) {
                    "Journal transition is readable, but directory fsync was not confirmed; recovery must remain blocked."
                } else {
                    "Journal transition was not confirmed by rereading durable state."
                },
                writeFailure
            )
        }
        if (journalPersistence.read() != next) {
            throw IOException("Journal transition could not be verified after persistence.")
        }
        return next
    }

    private fun operationId(
        journal: RestoreJournalRecord,
        leg: RestoreMoveLeg
    ): String = when (leg) {
        RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> journal.originalMoveOperationId
        RestoreMoveLeg.STAGED_TO_LIVE -> journal.installMoveOperationId
        RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> journal.failedInstallMoveOperationId
        RestoreMoveLeg.ROLLBACK_TO_LIVE -> journal.rollbackMoveOperationId
    }

    private fun RestoreJournalRecord.liveDatabaseName(): String = LIVE_DATABASE_NAME

    companion object {
        private const val LIVE_DATABASE_NAME = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
        private val PROCESS_RECOVERY_LOCK = Any()
    }
}

internal data class RestoreLedgerRecoveryExecution(
    val decision: RestoreLedgerRecoveryDecision,
    val journal: RestoreJournalRecord
)
