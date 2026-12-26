package com.medcabine.app.data.backup

import java.util.UUID
import java.nio.charset.StandardCharsets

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
    val rollbackDatabaseName: String,
    val originalMoveOperationId: String = derivedMoveId(operationId, "original"),
    val installMoveOperationId: String = derivedMoveId(operationId, "install"),
    val failedInstallMoveOperationId: String = derivedMoveId(operationId, "failed-install"),
    val rollbackMoveOperationId: String = derivedMoveId(operationId, "rollback")
) {
    init {
        require(UUID_PATTERN.matches(operationId)) { "Restore operation ID must be a UUID." }
        require(UUID_PATTERN.matches(originalMoveOperationId)) { "Original move operation ID must be a UUID." }
        require(UUID_PATTERN.matches(installMoveOperationId)) { "Install move operation ID must be a UUID." }
        require(UUID_PATTERN.matches(failedInstallMoveOperationId)) { "Failed-install move operation ID must be a UUID." }
        require(UUID_PATTERN.matches(rollbackMoveOperationId)) { "Rollback move operation ID must be a UUID." }
        val moveOperationIds = setOf(
            originalMoveOperationId, installMoveOperationId,
            failedInstallMoveOperationId, rollbackMoveOperationId
        )
        require(moveOperationIds.size == 4 && operationId !in moveOperationIds) {
            "Restore and all four file-move operation IDs must be distinct."
        }
        require(createdAtEpochMillis > 0L) { "Restore journal timestamp must be positive." }
        require(stagedDatabaseName == "med-cabine-restore-$operationId.db") {
            "Restore staged database name must belong to this operation."
        }
        require(rollbackDatabaseName == "med-cabine-rollback-$operationId.db") {
            "Restore rollback database name must belong to this operation."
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
        "rollbackDatabaseName=$rollbackDatabaseName",
        "originalMoveOperationId=$originalMoveOperationId",
        "installMoveOperationId=$installMoveOperationId",
        "failedInstallMoveOperationId=$failedInstallMoveOperationId",
        "rollbackMoveOperationId=$rollbackMoveOperationId"
    ).joinToString("\n", postfix = "\n")

    companion object {
        const val FORMAT_VERSION = 3
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
        private val VERSION_1_KEYS = setOf(
            "formatVersion",
            "operationId",
            "phase",
            "createdAtEpochMillis",
            "stagedDatabaseName",
            "rollbackDatabaseName"
        )
        private val VERSION_2_KEYS = VERSION_1_KEYS + setOf("originalMoveOperationId", "installMoveOperationId")
        private val REQUIRED_KEYS = VERSION_2_KEYS + setOf("failedInstallMoveOperationId", "rollbackMoveOperationId")
        private val ALLOWED_TRANSITIONS = mapOf(
            RestoreJournalPhase.PREPARED to setOf(RestoreJournalPhase.ORIGINAL_MOVED, RestoreJournalPhase.ROLLED_BACK),
            RestoreJournalPhase.ORIGINAL_MOVED to setOf(RestoreJournalPhase.RESTORE_INSTALLED, RestoreJournalPhase.ROLLBACK_STARTED, RestoreJournalPhase.ROLLED_BACK),
            RestoreJournalPhase.RESTORE_INSTALLED to setOf(RestoreJournalPhase.COMMITTED, RestoreJournalPhase.ROLLBACK_STARTED),
            RestoreJournalPhase.ROLLBACK_STARTED to setOf(RestoreJournalPhase.FAILED_INSTALL_STAGED, RestoreJournalPhase.ROLLED_BACK),
            RestoreJournalPhase.FAILED_INSTALL_STAGED to setOf(RestoreJournalPhase.ROLLED_BACK),
            RestoreJournalPhase.COMMITTED to emptySet(),
            RestoreJournalPhase.ROLLED_BACK to emptySet()
        )

        private fun derivedMoveId(operationId: String, leg: String): String =
            UUID.nameUUIDFromBytes("$operationId:$leg".toByteArray(StandardCharsets.UTF_8)).toString()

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
            val versionText = values["formatVersion"]
                ?: throw IllegalArgumentException("Restore journal format version is missing.")
            require(versionText.isNotBlank()) { "Restore journal format version is blank." }
            val version = versionText.toIntOrNull()
                ?: throw IllegalArgumentException("Restore journal format version is invalid.")
            val expectedKeys = when (version) {
                1 -> VERSION_1_KEYS
                2 -> VERSION_2_KEYS
                FORMAT_VERSION -> REQUIRED_KEYS
                else -> throw IllegalArgumentException("Restore journal format version is unsupported.")
            }
            require(values.keys == expectedKeys && values.values.none(String::isBlank)) {
                "Restore journal is incomplete or contains unknown properties."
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
                rollbackDatabaseName = values.getValue("rollbackDatabaseName"),
                originalMoveOperationId = values["originalMoveOperationId"]
                    ?: derivedMoveId(values.getValue("operationId"), "original"),
                installMoveOperationId = values["installMoveOperationId"]
                    ?: derivedMoveId(values.getValue("operationId"), "install"),
                failedInstallMoveOperationId = values["failedInstallMoveOperationId"]
                    ?: derivedMoveId(values.getValue("operationId"), "failed-install"),
                rollbackMoveOperationId = values["rollbackMoveOperationId"]
                    ?: derivedMoveId(values.getValue("operationId"), "rollback")
            )
        }
    }
}

enum class RestoreJournalPhase {
    PREPARED,
    ORIGINAL_MOVED,
    RESTORE_INSTALLED,
    ROLLBACK_STARTED,
    FAILED_INSTALL_STAGED,
    COMMITTED,
    ROLLED_BACK
}
