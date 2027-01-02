package com.medcabine.app.data.backup

import java.io.IOException

/**
 * Validates the identity and direction of every persisted file-move ledger belonging
 * to one restore journal. Missing ledgers are allowed only because a leg may not have
 * started yet; an unknown ID, duplicate ID, or reversed endpoint is never accepted.
 *
 * This is a pure binding layer. It does not infer filesystem state or authorize cleanup.
 */
class RestoreMoveLedgerSet private constructor(
    private val ledgers: Map<RestoreMoveLeg, DatabaseFileMoveLedger>
) {
    operator fun get(leg: RestoreMoveLeg): DatabaseFileMoveLedger? = ledgers[leg]

    val presentLegs: Set<RestoreMoveLeg>
        get() = ledgers.keys

    companion object {
        fun validate(
            journal: RestoreJournalRecord,
            persistedLedgers: Collection<DatabaseFileMoveLedger>
        ): RestoreMoveLedgerSet {
            val expected = mapOf(
                journal.originalMoveOperationId to Expected(
                    RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
                    ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                    journal.rollbackDatabaseName
                ),
                journal.installMoveOperationId to Expected(
                    RestoreMoveLeg.STAGED_TO_LIVE,
                    journal.stagedDatabaseName,
                    ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
                ),
                journal.failedInstallMoveOperationId to Expected(
                    RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
                    ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                    journal.stagedDatabaseName
                ),
                journal.rollbackMoveOperationId to Expected(
                    RestoreMoveLeg.ROLLBACK_TO_LIVE,
                    journal.rollbackDatabaseName,
                    ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
                )
            )
            if (persistedLedgers.map { it.operationId }.toSet().size != persistedLedgers.size) {
                throw IOException("Restore contains duplicate move-ledger operation IDs.")
            }
            val validated = linkedMapOf<RestoreMoveLeg, DatabaseFileMoveLedger>()
            for (ledger in persistedLedgers) {
                val binding = expected[ledger.operationId]
                    ?: throw IOException("Move ledger does not belong to this restore journal.")
                if (ledger.sourceDatabaseName != binding.source ||
                    ledger.destinationDatabaseName != binding.destination
                ) {
                    throw IOException("Move ledger endpoints do not match the journal's declared move leg.")
                }
                if (validated.put(binding.leg, ledger) != null) {
                    throw IOException("Restore contains more than one ledger for a move leg.")
                }
            }
            return RestoreMoveLedgerSet(validated)
        }
    }

    private data class Expected(
        val leg: RestoreMoveLeg,
        val source: String,
        val destination: String
    )
}

enum class RestoreMoveLeg {
    ORIGINAL_TO_ROLLBACK,
    STAGED_TO_LIVE,
    FAILED_INSTALL_TO_STAGING,
    ROLLBACK_TO_LIVE
}
