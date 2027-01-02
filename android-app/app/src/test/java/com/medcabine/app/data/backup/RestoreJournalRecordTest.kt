package com.medcabine.app.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RestoreJournalRecordTest {
    private val record = RestoreJournalRecord(
        operationId = "123e4567-e89b-42d3-a456-426614174000",
        phase = RestoreJournalPhase.PREPARED,
        createdAtEpochMillis = 1_800_000_000_000L,
        stagedDatabaseName = "med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db",
        rollbackDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db"
    )

    @Test fun journalRoundTrips() {
        assertEquals(record, RestoreJournalRecord.decode(record.encode()))
    }

    @Test fun rejectsFutureJournalVersion() {
        assertThrows(IllegalArgumentException::class.java) {
            RestoreJournalRecord.decode(record.encode().replace("formatVersion=3", "formatVersion=4"))
        }
    }

    @Test fun versionOneJournalMigratesDeterministicMoveIds() {
        val versionOne = record.encode().lineSequence()
            .filterNot { it.startsWith("originalMoveOperationId=") || it.startsWith("installMoveOperationId=") || it.startsWith("failedInstallMoveOperationId=") || it.startsWith("rollbackMoveOperationId=") }
            .joinToString("\n")
            .replace("formatVersion=3", "formatVersion=1") + "\n"
        val migrated = RestoreJournalRecord.decode(versionOne)
        assertEquals(record.operationId, migrated.operationId)
        assertEquals(record.originalMoveOperationId, migrated.originalMoveOperationId)
        assertEquals(record.installMoveOperationId, migrated.installMoveOperationId)
        assertEquals(record, migrated)
    }

    @Test fun versionTwoJournalMigratesAdditionalRollbackMoveIds() {
        val versionTwo = record.encode().lineSequence()
            .filterNot { it.startsWith("failedInstallMoveOperationId=") || it.startsWith("rollbackMoveOperationId=") }
            .joinToString("\n")
            .replace("formatVersion=3", "formatVersion=2") + "\n"
        assertEquals(record, RestoreJournalRecord.decode(versionTwo))
    }

    @Test fun moveLegIdsAreDistinctAndStableAcrossPhaseTransitions() {
        val next = record.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED)
        assertEquals(record.originalMoveOperationId, next.originalMoveOperationId)
        assertEquals(record.installMoveOperationId, next.installMoveOperationId)
        assertEquals(record.failedInstallMoveOperationId, next.failedInstallMoveOperationId)
        assertEquals(record.rollbackMoveOperationId, next.rollbackMoveOperationId)
        org.junit.Assert.assertNotEquals(record.operationId, record.originalMoveOperationId)
        org.junit.Assert.assertNotEquals(record.operationId, record.installMoveOperationId)
        org.junit.Assert.assertNotEquals(record.originalMoveOperationId, record.installMoveOperationId)
        org.junit.Assert.assertEquals(4, setOf(record.originalMoveOperationId, record.installMoveOperationId, record.failedInstallMoveOperationId, record.rollbackMoveOperationId).size)
    }

    @Test fun rejectsReusedMoveLegIds() {
        assertThrows(IllegalArgumentException::class.java) {
            record.copy(installMoveOperationId = record.originalMoveOperationId)
        }
        assertThrows(IllegalArgumentException::class.java) {
            record.copy(originalMoveOperationId = record.operationId)
        }
    }

    @Test fun rejectsUnknownProperty() {
        assertThrows(IllegalArgumentException::class.java) {
            RestoreJournalRecord.decode(record.encode() + "unexpected=value\n")
        }
    }

    @Test fun rejectsDuplicateProperty() {
        assertThrows(IllegalArgumentException::class.java) {
            RestoreJournalRecord.decode(record.encode() + "phase=PREPARED\n")
        }
    }

    @Test fun rejectsMissingProperty() {
        assertThrows(IllegalArgumentException::class.java) {
            RestoreJournalRecord.decode(record.encode().lineSequence().filterNot { it.startsWith("phase=") }.joinToString("\n"))
        }
    }

    @Test fun rejectsPathTraversalInStagedFileName() {
        assertThrows(IllegalArgumentException::class.java) {
            record.copy(stagedDatabaseName = "../med-cabine.db")
        }
    }

    @Test fun rejectsPathTraversalInRollbackFileName() {
        assertThrows(IllegalArgumentException::class.java) {
            record.copy(rollbackDatabaseName = "../med-cabine.db")
        }
    }

    @Test fun rejectsFileNamesFromAnotherOperation() {
        assertThrows(IllegalArgumentException::class.java) {
            record.copy(rollbackDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174001.db")
        }
    }

    @Test fun rejectsInvalidTimestamp() {
        assertThrows(IllegalArgumentException::class.java) {
            record.copy(createdAtEpochMillis = 0L)
        }
    }

    @Test fun permitsOnlyForwardCommitTransitions() {
        assertEquals(RestoreJournalPhase.ORIGINAL_MOVED, record.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED).phase)
        assertEquals(
            RestoreJournalPhase.RESTORE_INSTALLED,
            record.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED)
                .transitionTo(RestoreJournalPhase.RESTORE_INSTALLED).phase
        )
        assertEquals(
            RestoreJournalPhase.COMMITTED,
            record.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED)
                .transitionTo(RestoreJournalPhase.RESTORE_INSTALLED)
                .transitionTo(RestoreJournalPhase.COMMITTED).phase
        )
    }

    @Test fun rejectsSkippingOrReversingCommitPhases() {
        assertThrows(IllegalArgumentException::class.java) {
            record.transitionTo(RestoreJournalPhase.RESTORE_INSTALLED)
        }
        assertThrows(IllegalArgumentException::class.java) {
            record.transitionTo(RestoreJournalPhase.COMMITTED)
        }
    }

    @Test fun rollbackPhasesRequireExplicitDurableProgression() {
        val moved = record.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED)
        val installed = moved.transitionTo(RestoreJournalPhase.RESTORE_INSTALLED)
        val rollbackStarted = installed.transitionTo(RestoreJournalPhase.ROLLBACK_STARTED)
        val failedInstallStaged = rollbackStarted.transitionTo(RestoreJournalPhase.FAILED_INSTALL_STAGED)
        assertEquals(RestoreJournalPhase.ROLLBACK_STARTED, rollbackStarted.phase)
        assertEquals(RestoreJournalPhase.FAILED_INSTALL_STAGED, failedInstallStaged.phase)
        assertEquals(RestoreJournalPhase.ROLLED_BACK, failedInstallStaged.transitionTo(RestoreJournalPhase.ROLLED_BACK).phase)
    }

    @Test fun rollbackCannotSkipOrReverseDurablePhases() {
        assertThrows(IllegalArgumentException::class.java) {
            record.transitionTo(RestoreJournalPhase.ROLLBACK_STARTED)
        }
        assertThrows(IllegalArgumentException::class.java) {
            record.transitionTo(RestoreJournalPhase.FAILED_INSTALL_STAGED)
        }
        assertThrows(IllegalArgumentException::class.java) {
            record.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED)
                .transitionTo(RestoreJournalPhase.FAILED_INSTALL_STAGED)
        }
        assertThrows(IllegalArgumentException::class.java) {
            record.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED)
                .transitionTo(RestoreJournalPhase.ROLLBACK_STARTED)
                .transitionTo(RestoreJournalPhase.COMMITTED)
        }
    }

    @Test fun terminalStatesCannotTransitionAgain() {
        val committed = record.transitionTo(RestoreJournalPhase.ROLLED_BACK)
        assertThrows(IllegalArgumentException::class.java) {
            committed.transitionTo(RestoreJournalPhase.PREPARED)
        }
    }
}
