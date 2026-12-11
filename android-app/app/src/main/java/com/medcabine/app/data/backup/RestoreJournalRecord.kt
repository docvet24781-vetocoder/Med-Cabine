package com.medcabine.app.data.backup

import java.io.Closeable
import java.util.UUID

/**
 * Durable intent record for a future restore replacement transaction.
 *
 * This type deliberately performs no filesystem mutation. A journal must be persisted
 * atomically by the replacement coordinator before any live database file is moved.
 */
data class RestoreJournalRecord(
    val operationId: String,
    val phase: RestoreJournalPhase,
    val createdAtEpochMillis: Long,
    val stagedDatabaseName: String,
    val rollbackDatabaseName: String
) {
    init {
        require(UUID_PATTERN.matches(operationId)) { "Restore operation ID must be a UUID." }
        require(createdAtEpochMillis > 0L) { "Restore journal timestamp must be positive." }
        require(STAGED_NAME_PATTERN.matches(stagedDatabaseName)) {
            "Restore staged database name is invalid."
        }
        require(ROLLBACK_NAME_PATTERN.matches(rollbackDatabaseName)) {
            "Restore rollback database name is invalid."
        }
        require(stagedDatabaseName != rollbackDatabaseName) {
            "Staged and rollback database names must be different."
        }
    }

    fun transitionTo(next: RestoreJournalPhase): RestoreJournalRecord {
        require(next in ALLOWED_TRANSITIONS.getValue(phase)) {
            "Illegal restore journal transition: $phase -> $next"
        }
        return copy(phase = next)
    }

    fun encode(): String = listOf(
        "formatVersion=$FORMAT_VERSION",
        "operationId=$operationId",
        "phase=${phase.name}",
        "createdAtEpochMillis=$createdAtEpochMillis",
        "stagedDatabaseName=$stagedDatabaseName",
        "rollbackDatabaseName=$rollbackDatabaseName"
    ).joinToString("\n", postfix = "\n")

    companion object {
        const val FORMAT_VERSION = 1
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
        private val STAGED_NAME_PATTERN = Regex("^med-cabine-restore-[0-9a-fA-F-]{36}\\.db$")
        private val ROLLBACK_NAME_PATTERN = Regex("^med-cabine-rollback-[0-9a-fA-F-]{36}\\.db$")
        private val REQUIRED_KEYS = setOf(
            "formatVersion",
            "operationId",
            "phase",
            "createdAtEpochMillis",
            "stagedDatabaseName",
            "rollbackDatabaseName"
        )
        private val ALLOWED_TRANSITIONS = mapOf(
            RestoreJournalPhase.PREPARED to setOf(RestoreJournalPhase.ORIGINAL_MOVED, RestoreJournalPhase.ROLLED_BACK),
            RestoreJournalPhase.ORIGINAL_MOVED to setOf(RestoreJournalPhase.RESTORE_INSTALLED, RestoreJournalPhase.ROLLED_BACK),
            RestoreJournalPhase.RESTORE_INSTALLED to setOf(RestoreJournalPhase.COMMITTED, RestoreJournalPhase.ROLLED_BACK),
            RestoreJournalPhase.COMMITTED to emptySet(),
            RestoreJournalPhase.ROLLED_BACK to emptySet()
        )

        fun decode(encoded: String): RestoreJournalRecord {
            val values = linkedMapOf<String, String>()
            for (line in encoded.lineSequence()) {
                if (line.isBlank()) continue
                val separator = line.indexOf('=')
                require(separator > 0) { "Restore journal contains a malformed property." }
                val key = line.substring(0, separator)
                val value = line.substring(separator + 1)
                require(key in REQUIRED_KEYS && values.put(key, value) == null) {
                    "Restore journal contains an unknown or duplicate property."
                }
            }
            require(values.keys == REQUIRED_KEYS && values.values.none(String::isBlank)) {
                "Restore journal is incomplete."
            }
            require(values.getValue("formatVersion").toIntOrNull() == FORMAT_VERSION) {
                "Restore journal format version is unsupported."
            }
            val phase = runCatching {
                RestoreJournalPhase.valueOf(values.getValue("phase"))
            }.getOrElse { throw IllegalArgumentException("Restore journal phase is invalid.", it) }
            return RestoreJournalRecord(
                operationId = values.getValue("operationId"),
                phase = phase,
                createdAtEpochMillis = values.getValue("createdAtEpochMillis").toLongOrNull()
                    ?: throw IllegalArgumentException("Restore journal timestamp is invalid."),
                stagedDatabaseName = values.getValue("stagedDatabaseName"),
                rollbackDatabaseName = values.getValue("rollbackDatabaseName")
            )
        }
    }
}

enum class RestoreJournalPhase {
    PREPARED,
    ORIGINAL_MOVED,
    RESTORE_INSTALLED,
    COMMITTED,
    ROLLED_BACK
}
