package com.medcabine.app.data.backup

import java.io.IOException
import java.util.UUID

/**
 * Immutable, per-member progress for one database-file-set move.
 *
 * This is a durable-state model only: it performs no filesystem I/O. The executor must
 * persist MOVE_INTENT before renaming a member and MOVED after the rename. On restart,
 * an INTENT entry is reconciled against source/destination inventory before any retry.
 */
data class DatabaseFileMoveLedger(
    val operationId: String,
    val sourceDatabaseName: String,
    val destinationDatabaseName: String,
    val entries: List<Entry>
) {
    enum class Status {
        ABSENT,
        PENDING,
        MOVE_INTENT,
        MOVED
    }

    data class Entry(
        val member: DatabaseFileSet.Member,
        val status: Status
    )

    init {
        require(runCatching { UUID.fromString(operationId) }.isSuccess) {
            "Move operation ID must be a UUID."
        }
        require(isBasename(sourceDatabaseName) && isBasename(destinationDatabaseName)) {
            "Database names must be safe basenames."
        }
        require(sourceDatabaseName != destinationDatabaseName) {
            "Source and destination database names must differ."
        }
        require(entries.map { it.member } == DatabaseFileSet.Member.entries) {
            "Move ledger must contain every database member exactly once in stable order."
        }
    }

    fun sourceName(member: DatabaseFileSet.Member): String = sourceDatabaseName + member.suffix

    fun destinationName(member: DatabaseFileSet.Member): String =
        destinationDatabaseName + member.suffix

    fun beginMove(member: DatabaseFileSet.Member): DatabaseFileMoveLedger =
        update(member, Status.PENDING, Status.MOVE_INTENT)

    fun markMoved(member: DatabaseFileSet.Member): DatabaseFileMoveLedger =
        update(member, Status.MOVE_INTENT, Status.MOVED)

    /**
     * Resolve the crash window between atomic rename and durable completion update.
     * Exactly one side must exist for a member that was expected to be present.
     */
    @Throws(IOException::class)
    fun reconcile(
        member: DatabaseFileSet.Member,
        sourceExists: Boolean,
        destinationExists: Boolean
    ): DatabaseFileMoveLedger {
        val current = entries.single { it.member == member }
        val resolved = when (current.status) {
            Status.ABSENT -> {
                if (sourceExists || destinationExists) {
                    throw IOException("An unexpected file appeared for an originally absent member.")
                }
                Status.ABSENT
            }
            Status.PENDING -> {
                if (sourceExists && !destinationExists) Status.PENDING
                else throw IOException("Pending move inventory is ambiguous or changed unexpectedly.")
            }
            Status.MOVE_INTENT -> when {
                sourceExists && !destinationExists -> Status.PENDING
                !sourceExists && destinationExists -> Status.MOVED
                else -> throw IOException("Move-intent inventory is ambiguous for $member (sourceExists=$sourceExists, destinationExists=$destinationExists); preserve both candidates.")
            }
            Status.MOVED -> {
                if (!sourceExists && destinationExists) Status.MOVED
                else throw IOException("Completed move inventory no longer matches its durable ledger.")
            }
        }
        return copy(entries = entries.map {
            if (it.member == member) it.copy(status = resolved) else it
        })
    }

    val isComplete: Boolean
        get() = entries.all { it.status == Status.ABSENT || it.status == Status.MOVED }

    private fun update(
        member: DatabaseFileSet.Member,
        expected: Status,
        next: Status
    ): DatabaseFileMoveLedger {
        val current = entries.single { it.member == member }
        check(current.status == expected) {
            "Illegal file move progress for $member: ${current.status} -> $next"
        }
        return copy(entries = entries.map {
            if (it.member == member) it.copy(status = next) else it
        })
    }

    companion object {
        fun fromSnapshot(
            operationId: String,
            sourceDatabaseName: String,
            destinationDatabaseName: String,
            snapshot: DatabaseFileSet.Snapshot
        ): DatabaseFileMoveLedger {
            require(snapshot.databaseName == sourceDatabaseName) {
                "Inventory does not belong to the declared source database."
            }
            if (!snapshot.isSafe) throw IOException("Invalid database member; refusing to create a move ledger.")
            val databaseEntry = snapshot.entries.single { it.member == DatabaseFileSet.Member.DATABASE }
            require(databaseEntry.presence == DatabaseFileSet.Presence.REGULAR_FILE) {
                "A sidecar-only file set cannot be moved as a database."
            }
            return DatabaseFileMoveLedger(
                operationId = operationId,
                sourceDatabaseName = sourceDatabaseName,
                destinationDatabaseName = destinationDatabaseName,
                entries = snapshot.entries.map { entry ->
                    Entry(
                        member = entry.member,
                        status = when (entry.presence) {
                            DatabaseFileSet.Presence.ABSENT -> Status.ABSENT
                            DatabaseFileSet.Presence.REGULAR_FILE -> Status.PENDING
                            DatabaseFileSet.Presence.INVALID -> error("Unsafe inventory was checked above.")
                        }
                    )
                }
            )
        }

        private fun isBasename(value: String): Boolean =
            value.isNotBlank() &&
                value != "." &&
                value != ".." &&
                '/' !in value &&
                value.none { it == 92.toChar() } &&
                value == java.io.File(value).name
    }
}
