package com.medcabine.app.data.backup

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android filesystem adapter for the pure startup recovery gate.
 *
 * This adapter runs before DatabaseSessionController.currentSession(). It may complete
 * only journal-authorized rollback moves through durable move ledgers; all other
 * ambiguous layouts remain fail-closed and preserve every candidate.
 */
internal class AndroidRestoreStartupInspector(
    private val databaseDirectory: File,
    private val validateDatabase: suspend (String) -> Unit
) {
    suspend fun inspect(): UnifiedRestoreRecoveryDecision = withContext(Dispatchers.IO) {
        try {
            inspectOnIoDispatcher()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            UnifiedRestoreRecoveryDecision.preserve(
                "Startup restore recovery could not be completed safely; preserve every remaining database candidate. " +
                    (failure.message?.takeIf(String::isNotBlank) ?: failure.javaClass.simpleName)
            )
        }
    }

    private suspend fun inspectOnIoDispatcher(): UnifiedRestoreRecoveryDecision {
        if (!databaseDirectory.exists() && !databaseDirectory.mkdirs()) {
            throw IOException("The private database directory could not be created for first startup.")
        }
        if (!databaseDirectory.isDirectory || java.nio.file.Files.isSymbolicLink(databaseDirectory.toPath())) {
            throw IOException("The private database directory is unsafe.")
        }

        val journalStore = RestoreJournalStore(databaseDirectory)
        var journal = journalStore.read()
        if (File(databaseDirectory, RestoreJournalStore.TEMPORARY_FILE_NAME).exists()) {
            throw IOException("An uncommitted restore journal temporary file requires manual review.")
        }
        if (journal != null) {
            journal = recoverRollbackBeforeRoom(journalStore, journal)
        }

        if (journal == null) {
            val candidates = databaseDirectory.listFiles().orEmpty().filter { file ->
                file.name.startsWith(STAGED_PREFIX) ||
                    file.name.startsWith(ROLLBACK_PREFIX) ||
                    file.name.startsWith(LEDGER_PREFIX)
            }
            if (candidates.isNotEmpty()) {
                // The legacy snapshot carries candidate-presence flags; the gate will
                // route this to PRESERVE_FILES_AND_REQUIRE_REVIEW without opening Room.
                val hasStaged = candidates.any { it.name.startsWith(STAGED_PREFIX) }
                val hasRollback = candidates.any { it.name.startsWith(ROLLBACK_PREFIX) } ||
                    candidates.any { it.name.startsWith(LEDGER_PREFIX) }
                return RestoreStartupRecoveryGate.inspect(
                    readSnapshot = {
                        val live = inspectSet(LIVE_DATABASE_NAME)
                        RestoreRecoverySnapshot(
                            journal = null,
                            liveDatabaseExists = mainFileExists(live),
                            stagedDatabaseExists = hasStaged,
                            rollbackDatabaseExists = hasRollback
                        )
                    },
                    reconcileRollback = { error("No journal exists; rollback reconciliation is forbidden.") }
                )
            }
        }

        val activeJournal = journal
        val live = inspectSet(LIVE_DATABASE_NAME)
        val stagedName = activeJournal?.stagedDatabaseName ?: DEFAULT_STAGED_NAME
        val rollbackName = activeJournal?.rollbackDatabaseName ?: DEFAULT_ROLLBACK_NAME
        val terminalJournal = activeJournal?.phase in setOf(
            RestoreJournalPhase.COMMITTED,
            RestoreJournalPhase.ROLLED_BACK
        )
        // Terminal cleanup may have stopped after deleting the main file but before
        // deleting its sidecars. Those owned regular files are safe to finish retiring
        // on the next restore request; they must not block normal startup.
        val staged = inspectSet(stagedName, allowPartialSidecars = terminalJournal)
        val rollback = inspectSet(rollbackName, allowPartialSidecars = terminalJournal)

        if (activeJournal == null) {
            return RestoreStartupRecoveryGate.inspect(
                readSnapshot = {
                    RestoreRecoverySnapshot(
                        journal = null,
                        liveDatabaseExists = mainFileExists(live),
                        stagedDatabaseExists = mainFileExists(staged),
                        rollbackDatabaseExists = mainFileExists(rollback)
                    )
                },
                reconcileRollback = { error("No journal exists; rollback reconciliation is forbidden.") }
            )
        }

        rejectUnexpectedRestoreArtifacts(activeJournal)
        val decision = RestoreStartupRecoveryGate.inspect(
            readSnapshot = {
                RestoreRecoverySnapshot(
                    journal = activeJournal,
                    liveDatabaseExists = mainFileExists(live),
                    stagedDatabaseExists = mainFileExists(staged),
                    rollbackDatabaseExists = mainFileExists(rollback)
                )
            },
            reconcileRollback = { record ->
                // Re-read the journal and every endpoint immediately before ledger
                // reconciliation. Never reuse the earlier startup-layout snapshots as
                // evidence for a later filesystem decision.
                if (journalStore.read() != record ||
                    File(databaseDirectory, RestoreJournalStore.TEMPORARY_FILE_NAME).exists()
                ) {
                    throw IOException("Restore journal changed during startup inspection.")
                }
                val freshLive = inspectSet(LIVE_DATABASE_NAME)
                val freshStaged = inspectSet(record.stagedDatabaseName)
                val freshRollback = inspectSet(record.rollbackDatabaseName)
                rejectUnexpectedRestoreArtifacts(record)
                val stores = mapOf(
                    RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to DatabaseFileMoveLedgerStore(
                        databaseDirectory, record.originalMoveOperationId
                    ),
                    RestoreMoveLeg.STAGED_TO_LIVE to DatabaseFileMoveLedgerStore(
                        databaseDirectory, record.installMoveOperationId
                    ),
                    RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to DatabaseFileMoveLedgerStore(
                        databaseDirectory, record.failedInstallMoveOperationId
                    ),
                    RestoreMoveLeg.ROLLBACK_TO_LIVE to DatabaseFileMoveLedgerStore(
                        databaseDirectory, record.rollbackMoveOperationId
                    )
                )
                val inventories = mapOf(
                    RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to RestoreMoveLedgerReconciler.Endpoints(freshLive, freshRollback),
                    RestoreMoveLeg.STAGED_TO_LIVE to RestoreMoveLedgerReconciler.Endpoints(freshStaged, freshLive),
                    RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to RestoreMoveLedgerReconciler.Endpoints(freshLive, freshStaged),
                    RestoreMoveLeg.ROLLBACK_TO_LIVE to RestoreMoveLedgerReconciler.Endpoints(freshRollback, freshLive)
                )
                RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(record, stores, inventories)
            }
        )
        val terminalAction = decision.journalDecision?.action
        if (terminalAction == RestoreRecoveryAction.FINALIZE_COMMITTED_RESTORE ||
            terminalAction == RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE
        ) {
            try {
                // A terminal journal is not permission to trust the live path. Reopen
                // it independently through production Room before normal startup. Keep
                // the journal and all rollback/failed-candidate artifacts for retention.
                validateDatabase(LIVE_DATABASE_NAME)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                return UnifiedRestoreRecoveryDecision.preserve(
                    "Terminal restore database failed independent Room validation; preserve every candidate. " +
                        (failure.message?.takeIf(String::isNotBlank) ?: failure.javaClass.simpleName)
                )
            }
        }
        return decision
    }

    /**
     * Complete only the bounded, journal-authorized rollback sequence before Room opens.
     * Each executor invocation performs at most one move leg and durably advances the
     * journal. Re-inspection is mandatory between legs; no candidate is deleted.
     */
    private fun recoverRollbackBeforeRoom(
        journalStore: RestoreJournalStore,
        initialJournal: RestoreJournalRecord
    ): RestoreJournalRecord {
        var current = initialJournal
        repeat(MAX_ROLLBACK_RECOVERY_STEPS) {
            if (current.phase != RestoreJournalPhase.ROLLBACK_STARTED &&
                current.phase != RestoreJournalPhase.FAILED_INSTALL_STAGED
            ) {
                return current
            }

            rejectUnexpectedRestoreArtifacts(current)
            val stores = mapOf(
                RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to DatabaseFileMoveLedgerStore(
                    databaseDirectory, current.originalMoveOperationId
                ),
                RestoreMoveLeg.STAGED_TO_LIVE to DatabaseFileMoveLedgerStore(
                    databaseDirectory, current.installMoveOperationId
                ),
                RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to DatabaseFileMoveLedgerStore(
                    databaseDirectory, current.failedInstallMoveOperationId
                ),
                RestoreMoveLeg.ROLLBACK_TO_LIVE to DatabaseFileMoveLedgerStore(
                    databaseDirectory, current.rollbackMoveOperationId
                )
            )
            val executor = RestoreLedgerRecoveryExecutor(
                journalPersistence = journalStore,
                moveStores = stores,
                fileOperations = ScopedDatabaseFileOperations(databaseDirectory, current.operationId)
            )
            val result = executor.recover(current)
            if (result.decision.action == RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW) {
                throw IOException(result.decision.reason)
            }
            if (result.journal == current) {
                throw IOException("Rollback recovery did not durably advance the journal; preserve every candidate.")
            }
            current = result.journal
        }

        if (current.phase == RestoreJournalPhase.ROLLBACK_STARTED ||
            current.phase == RestoreJournalPhase.FAILED_INSTALL_STAGED
        ) {
            throw IOException("Rollback recovery exceeded its bounded step count; preserve every candidate.")
        }
        return current
    }

    private fun inspectSet(
        databaseName: String,
        allowPartialSidecars: Boolean = false
    ): DatabaseFileSet.Snapshot {
        val snapshot = DatabaseFileSet.inDirectory(databaseDirectory, databaseName).inspect()
        if (!snapshot.isSafe) throw IOException("Database file set '$databaseName' contains an unsafe filesystem member.")
        val main = snapshot.entries.single { it.member == DatabaseFileSet.Member.DATABASE }
        if (!allowPartialSidecars &&
            main.presence != DatabaseFileSet.Presence.REGULAR_FILE && !snapshot.isEmpty
        ) {
            throw IOException("Database file set '$databaseName' contains sidecars without its main database.")
        }
        return snapshot
    }

    private fun mainFileExists(snapshot: DatabaseFileSet.Snapshot): Boolean =
        snapshot.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.presence ==
            DatabaseFileSet.Presence.REGULAR_FILE

    private fun rejectUnexpectedRestoreArtifacts(journal: RestoreJournalRecord) {
        val ledgerOperationIds = setOf(
            journal.originalMoveOperationId,
            journal.installMoveOperationId,
            journal.failedInstallMoveOperationId,
            journal.rollbackMoveOperationId
        )
        val expectedLedgerNames = ledgerOperationIds.map(DatabaseFileMoveLedgerStore::fileName).toSet()
        val expectedLedgerTemporaryNames = if (journal.phase in setOf(
                RestoreJournalPhase.COMMITTED,
                RestoreJournalPhase.ROLLED_BACK
            )
        ) ledgerOperationIds.map(DatabaseFileMoveLedgerStore::temporaryFileName).toSet() else emptySet()
        val artifacts = databaseDirectory.listFiles().orEmpty()
        for (file in artifacts) {
            if (file.name.startsWith(STAGED_PREFIX) && !belongsTo(file.name, journal.stagedDatabaseName)) {
                throw IOException("An unrelated staged restore candidate exists.")
            }
            if (file.name.startsWith(ROLLBACK_PREFIX) && !belongsTo(file.name, journal.rollbackDatabaseName)) {
                throw IOException("An unrelated rollback candidate exists.")
            }
            if (file.name.startsWith(LEDGER_PREFIX) &&
                file.name !in expectedLedgerNames && file.name !in expectedLedgerTemporaryNames
            ) {
                throw IOException("An unexpected or incomplete move-ledger artifact exists.")
            }
        }
    }

    private fun belongsTo(fileName: String, databaseName: String): Boolean =
        fileName == databaseName || DatabaseFileSet.Member.entries.any {
            fileName == databaseName + it.suffix
        }

    companion object {
        private const val LIVE_DATABASE_NAME = "med-cabine.db"
        private const val STAGED_PREFIX = "med-cabine-restore-"
        private const val ROLLBACK_PREFIX = "med-cabine-rollback-"
        private const val LEDGER_PREFIX = "database-move-"
        private const val DEFAULT_STAGED_NAME = "med-cabine-restore-no-journal.db"
        private const val DEFAULT_ROLLBACK_NAME = "med-cabine-rollback-no-journal.db"
        private const val MAX_ROLLBACK_RECOVERY_STEPS = 3

        fun from(context: Context): AndroidRestoreStartupInspector {
            val databaseFile = context.getDatabasePath(LIVE_DATABASE_NAME)
            val directory = databaseFile.parentFile
                ?: throw IllegalStateException("Application database path has no parent directory.")
            val appContext = context.applicationContext
            return AndroidRestoreStartupInspector(directory) { databaseName ->
                RestoreDatabaseIntegrityValidator.validate(appContext, directory, databaseName)
            }
        }
    }
}
