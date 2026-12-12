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
            RestoreJournalRecord.decode(record.encode().replace("formatVersion=1", "formatVersion=2"))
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

    @Test fun terminalStatesCannotTransitionAgain() {
        val committed = record.transitionTo(RestoreJournalPhase.ROLLED_BACK)
        assertThrows(IllegalArgumentException::class.java) {
            committed.transitionTo(RestoreJournalPhase.PREPARED)
        }
    }
}
