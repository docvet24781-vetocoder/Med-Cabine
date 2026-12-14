package com.medcabine.app.data.backup

import android.content.Context
import androidx.room.useReaderConnection
import com.medcabine.app.data.local.DatabaseReplacementOutcome
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

/**
 * Coordinates the durable forward restore transaction after the candidate has been
 * imported, migrated, validated and staged. It deliberately does not expose UI.
 *
 * The caller must invoke [installStagedCandidate] only from the Room-closed file
 * callback supplied to DatabaseSessionController.replaceAfterQuiescence, then invoke
 * [commitAfterSessionValidation] from that controller's beforePublish hook.
 */
internal class RestoreTransactionCoordinator(
    private val journalPersistence: RestoreJournalPersistence,
    private val fileOperationsFactory: (String) -> DatabaseFileOperations,
    private val ledgerPersistenceFactory: (String) -> DatabaseFileMoveLedgerPersistence,
    private val validateDatabase: suspend (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val transactionMutex = Mutex()

    suspend fun installStagedCandidate(operationId: String): DatabaseReplacementOutcome =
        transactionMutex.withLock {
            withContext(Dispatchers.IO) {
                requireCanonicalOperationId(operationId)
                val journal = prepareJournal(operationId)
                try {
                    executeMove(journal, RestoreMoveLeg.ORIGINAL_TO_ROLLBACK)
                    val originalMoved = persistTransition(journal, RestoreJournalPhase.ORIGINAL_MOVED)

                    executeMove(originalMoved, RestoreMoveLeg.STAGED_TO_LIVE)
                    val installed = persistTransition(originalMoved, RestoreJournalPhase.RESTORE_INSTALLED)

                    // Validate the installed file set independently before the session
                    // controller is allowed to open and publish its production Room graph.
                    validateDatabase(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
                    DatabaseReplacementOutcome.Installed
                } catch (cancelled: CancellationException) {
                    // Cancellation must never interrupt the durable rollback once a restore
                    // transaction has started. Finish and independently validate the original
                    // database in a non-cancellable IO section, then preserve cancellation.
                    try {
                        withContext(NonCancellable + Dispatchers.IO) {
                            rollbackAfterFailure(operationId)
                            validateDatabase(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
                        }
                    } catch (rollbackFailure: Exception) {
                        cancelled.addSuppressed(rollbackFailure)
                        throw IOException(
                            "Restore was cancelled and the original database could not be proven safely restored. Startup must remain blocked.",
                            cancelled
                        )
                    }
                    throw cancelled
                } catch (failure: Exception) {
                    try {
                        rollbackAfterFailure(operationId)
                    } catch (rollbackFailure: Exception) {
                        failure.addSuppressed(rollbackFailure)
                        throw IOException(
                            "Restore failed and the original database could not be proven safely restored. Startup must remain blocked.",
                            failure
                        )
                    }

                    try {
                        validateDatabase(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
                    } catch (validationFailure: Exception) {
                        failure.addSuppressed(validationFailure)
                        throw IOException(
                            "Rollback files were moved, but the original database did not pass independent Room validation. Startup must remain blocked.",
                            failure
                        )
                    }

                    DatabaseReplacementOutcome.RolledBack(
                        "Restore was not completed; the original database was restored and validated. " +
                            (failure.message ?: failure.javaClass.simpleName)
                    )
                }
            }
        }

    /**
     * Called only after DatabaseSessionController has opened and validated the selected
     * Room session, while that session is still unpublished.
     */
    suspend fun commitAfterSessionValidation(outcome: DatabaseReplacementOutcome) =
        transactionMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = journalPersistence.read()
                    ?: throw IOException("Restore journal disappeared before session publication.")
                when (outcome) {
                    DatabaseReplacementOutcome.Installed -> {
                        if (current.phase != RestoreJournalPhase.RESTORE_INSTALLED) {
                            throw IOException("Only a validated RESTORE_INSTALLED transaction can be committed.")
                        }
                        persistTransition(current, RestoreJournalPhase.COMMITTED)
                    }
                    is DatabaseReplacementOutcome.RolledBack -> {
                        if (current.phase != RestoreJournalPhase.ROLLED_BACK) {
                            throw IOException("A rolled-back session cannot be published before ROLLED_BACK is durable.")
                        }
                        if (journalPersistence.read() != current) {
                            throw IOException("Restore journal changed before rolled-back session publication.")
                        }
                    }
                }
            }
        }

    private fun prepareJournal(operationId: String): RestoreJournalRecord {
        if (journalPersistence.read() != null) {
            throw IOException("Another restore journal already exists; refusing to start a new transaction.")
        }

        val operations = fileOperationsFactory(operationId)
        val live = operations.inspect(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
        val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        val staged = operations.inspect(stagedName)
        val rollbackName = "med-cabine-rollback-$operationId.db"
        val rollback = operations.inspect(rollbackName)

        requireMainDatabase(live, "Original live database")
        requireMainDatabase(staged, "Staged restore candidate")
        if (!rollback.isSafe || !rollback.isEmpty) {
            throw IOException("Operation-scoped rollback destination is not empty and safe.")
        }

        val record = RestoreJournalRecord(
            operationId = operationId,
            phase = RestoreJournalPhase.PREPARED,
            createdAtEpochMillis = clock(),
            stagedDatabaseName = stagedName,
            rollbackDatabaseName = rollbackName
        )
        persistAndVerify(record)
        return record
    }

    private fun executeMove(journal: RestoreJournalRecord, leg: RestoreMoveLeg) {
        val (sourceName, destinationName, operationId) = binding(journal, leg)
        val store = ledgerPersistenceFactory(operationId)
        val operations = fileOperationsFactory(journal.operationId)
        val initial = store.read() ?: run {
            val source = operations.inspect(sourceName)
            val destination = operations.inspect(destinationName)
            requireMainDatabase(source, "Move source")
            if (!destination.isSafe || !destination.isEmpty) {
                throw IOException("Move destination is not empty and safe.")
            }
            DatabaseFileMoveLedger.fromSnapshot(
                operationId = operationId,
                sourceDatabaseName = sourceName,
                destinationDatabaseName = destinationName,
                snapshot = source
            )
        }

        if (initial.operationId != operationId ||
            initial.sourceDatabaseName != sourceName ||
            initial.destinationDatabaseName != destinationName
        ) {
            throw IOException("Persisted move ledger does not match the journal's declared move leg.")
        }

        val completed = DatabaseFileMoveExecutor(operations, store).execute(initial)
        if (!completed.isComplete || store.read() != completed) {
            throw IOException("Database move did not reach a verified durable completion state.")
        }
    }

    private fun rollbackAfterFailure(operationId: String): RestoreJournalRecord {
        var current = journalPersistence.read()
            ?: throw IOException("Restore journal is missing after a transaction failure.")
        if (current.operationId != operationId) {
            throw IOException("Restore journal belongs to a different operation.")
        }

        // PREPARED may mean no move started, a move partially completed, or the original
        // move completed just before a crash. Resume from its durable ledger rather than
        // inferring the outcome from the exception or journal phase alone.
        if (current.phase == RestoreJournalPhase.PREPARED) {
            val originalStore = ledgerPersistenceFactory(current.originalMoveOperationId)
            val originalLedger = originalStore.read()
            if (originalLedger == null) {
                val operations = fileOperationsFactory(operationId)
                val live = operations.inspect(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
                val rollback = operations.inspect(current.rollbackDatabaseName)
                requireMainDatabase(live, "Original live database after unstarted PREPARED transaction")
                if (!rollback.isSafe || !rollback.isEmpty) {
                    throw IOException("PREPARED transaction has rollback files but no original-move ledger.")
                }
                current = persistTransition(current, RestoreJournalPhase.ROLLED_BACK)
                return current
            }

            val operations = fileOperationsFactory(operationId)
            val resumed = DatabaseFileMoveExecutor(operations, originalStore).execute(originalLedger)
            if (!resumed.isComplete || originalStore.read() != resumed) {
                throw IOException("Original-to-rollback move could not be completed and verified.")
            }
            current = journalPersistence.read()
                ?: throw IOException("Restore journal disappeared after original move recovery.")
            if (current.phase == RestoreJournalPhase.PREPARED) {
                current = persistTransition(current, RestoreJournalPhase.ORIGINAL_MOVED)
            }
        }

        if (current.phase == RestoreJournalPhase.ORIGINAL_MOVED ||
            current.phase == RestoreJournalPhase.RESTORE_INSTALLED
        ) {
            current = persistTransition(current, RestoreJournalPhase.ROLLBACK_STARTED)
        }

        repeat(MAX_RECOVERY_STEPS) {
            if (current.phase == RestoreJournalPhase.ROLLED_BACK) return current
            if (current.phase != RestoreJournalPhase.ROLLBACK_STARTED &&
                current.phase != RestoreJournalPhase.FAILED_INSTALL_STAGED
            ) {
                throw IOException("Restore transaction entered an unsupported rollback phase.")
            }

            val stores = RestoreMoveLeg.entries.associateWith { leg ->
                ledgerPersistenceFactory(binding(current, leg).operationId)
            }
            val result = RestoreLedgerRecoveryExecutor(
                journalPersistence = journalPersistence,
                moveStores = stores,
                fileOperations = fileOperationsFactory(operationId)
            ).recover(current)

            if (result.decision.action == RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW ||
                result.journal == current
            ) {
                throw IOException(result.decision.reason)
            }
            current = result.journal
        }

        if (current.phase != RestoreJournalPhase.ROLLED_BACK) {
            throw IOException("Rollback did not reach a durable terminal state within its bounded recovery steps.")
        }
        return current
    }

    private fun persistTransition(
        current: RestoreJournalRecord,
        nextPhase: RestoreJournalPhase
    ): RestoreJournalRecord {
        if (journalPersistence.read() != current) {
            throw IOException("Restore journal changed before the requested phase transition.")
        }
        val next = current.transitionTo(nextPhase)
        persistAndVerify(next)
        return next
    }

    private fun persistAndVerify(record: RestoreJournalRecord) {
        try {
            journalPersistence.write(record)
        } catch (writeFailure: Exception) {
            val observed = try {
                journalPersistence.read()
            } catch (readFailure: Exception) {
                writeFailure.addSuppressed(readFailure)
                throw IOException("Restore journal write outcome is uncertain and reread failed.", writeFailure)
            }
            if (observed != record) {
                throw IOException("Restore journal write was not confirmed by rereading durable state.", writeFailure)
            }
        }
        if (journalPersistence.read() != record) {
            throw IOException("Restore journal did not match the requested durable state after writing.")
        }
    }

    private fun binding(
        journal: RestoreJournalRecord,
        leg: RestoreMoveLeg
    ): MoveBinding = when (leg) {
        RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> MoveBinding(
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
            journal.rollbackDatabaseName,
            journal.originalMoveOperationId
        )
        RestoreMoveLeg.STAGED_TO_LIVE -> MoveBinding(
            journal.stagedDatabaseName,
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
            journal.installMoveOperationId
        )
        RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> MoveBinding(
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
            journal.stagedDatabaseName,
            journal.failedInstallMoveOperationId
        )
        RestoreMoveLeg.ROLLBACK_TO_LIVE -> MoveBinding(
            journal.rollbackDatabaseName,
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
            journal.rollbackMoveOperationId
        )
    }

    private fun requireMainDatabase(snapshot: DatabaseFileSet.Snapshot, label: String) {
        if (!snapshot.isSafe ||
            snapshot.entries.map { it.member } != DatabaseFileSet.Member.entries ||
            snapshot.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.presence !=
                DatabaseFileSet.Presence.REGULAR_FILE
        ) {
            throw IOException("$label is missing, unsafe, or has no regular main database file.")
        }
    }

    private fun requireCanonicalOperationId(value: String) {
        val parsed = try {
            UUID.fromString(value)
        } catch (failure: IllegalArgumentException) {
            throw IllegalArgumentException("Restore operation ID must be a UUID.", failure)
        }
        require(parsed.toString() == value) {
            "Restore operation ID must use canonical lowercase UUID form."
        }
    }

    private data class MoveBinding(
        val sourceName: String,
        val destinationName: String,
        val operationId: String
    )

    companion object {
        private const val MAX_RECOVERY_STEPS = 3
        private const val MAX_DATABASE_BYTES = ValidatedRestoreDatabaseStager.MAX_DATABASE_BYTES

        fun from(context: Context): RestoreTransactionCoordinator {
            val appContext = context.applicationContext
            val directory = appContext.getDatabasePath(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
                .parentFile?.canonicalFile
                ?: throw IllegalStateException("Application database directory is unavailable.")

            return RestoreTransactionCoordinator(
                journalPersistence = RestoreJournalStore(directory),
                fileOperationsFactory = { operationId ->
                    ScopedDatabaseFileOperations(directory, operationId)
                },
                ledgerPersistenceFactory = { operationId ->
                    DatabaseFileMoveLedgerStore(directory, operationId)
                },
                validateDatabase = { databaseName ->
                    val databaseFile = File(directory, databaseName)
                    if (!databaseFile.isFile ||
                        Files.isSymbolicLink(databaseFile.toPath()) ||
                        databaseFile.length() !in 1..MAX_DATABASE_BYTES
                    ) {
                        throw IOException("Database candidate is missing, unsafe, or outside the supported size.")
                    }

                    val database = MedCabineDatabaseFactory.create(appContext, databaseName)
                    try {
                        database.useReaderConnection { reader ->
                            reader.usePrepared("PRAGMA integrity_check") { statement ->
                                check(statement.step()) { "Restore candidate integrity check returned no result." }
                                check(statement.getText(0) == "ok") { "Restore candidate failed integrity_check." }
                            }
                            reader.usePrepared("PRAGMA foreign_key_check") { statement ->
                                check(!statement.step()) { "Restore candidate contains a foreign-key violation." }
                            }
                            reader.usePrepared("PRAGMA user_version") { statement ->
                                check(statement.step()) { "Restore candidate has no schema version." }
                                check(statement.getLong(0).toInt() == BackupRestoreValidator.CURRENT_SCHEMA_VERSION) {
                                    "Restore candidate schema version is not current."
                                }
                            }
                        }
                    } finally {
                        database.close()
                    }
                }
            )
        }
    }
}
