package com.medcabine.app.data.backup

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class RestoreMoveLedgerSetTest {
    private val journal = RestoreJournalRecord(
        operationId = "123e4567-e89b-42d3-a456-426614174000",
        phase = RestoreJournalPhase.PREPARED,
        createdAtEpochMillis = 1800000000000L,
        stagedDatabaseName = "med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db",
        rollbackDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db"
    )
    private val live = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME

    private fun ledger(id: String, source: String, destination: String) =
        DatabaseFileMoveLedger(
            operationId = id,
            sourceDatabaseName = source,
            destinationDatabaseName = destination,
            entries = DatabaseFileSet.Member.entries.map { member ->
                DatabaseFileMoveLedger.Entry(
                    member,
                    if (member == DatabaseFileSet.Member.DATABASE) {
                        DatabaseFileMoveLedger.Status.PENDING
                    } else {
                        DatabaseFileMoveLedger.Status.ABSENT
                    }
                )
            }
        )

    private fun allLegs() = listOf(
        ledger(journal.originalMoveOperationId, live, journal.rollbackDatabaseName),
        ledger(journal.installMoveOperationId, journal.stagedDatabaseName, live),
        ledger(journal.failedInstallMoveOperationId, live, journal.stagedDatabaseName),
        ledger(journal.rollbackMoveOperationId, journal.rollbackDatabaseName, live)
    )

    @Test fun bindsAllFourMoveLegsToTheirDeclaredDirection() {
        val set = RestoreMoveLedgerSet.validate(journal, allLegs())

        assertEquals(
            setOf(
                RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
                RestoreMoveLeg.STAGED_TO_LIVE,
                RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
                RestoreMoveLeg.ROLLBACK_TO_LIVE
            ),
            set.presentLegs
        )
        assertEquals(journal.originalMoveOperationId, set[RestoreMoveLeg.ORIGINAL_TO_ROLLBACK]?.operationId)
        assertEquals(journal.installMoveOperationId, set[RestoreMoveLeg.STAGED_TO_LIVE]?.operationId)
        assertEquals(journal.failedInstallMoveOperationId, set[RestoreMoveLeg.FAILED_INSTALL_TO_STAGING]?.operationId)
        assertEquals(journal.rollbackMoveOperationId, set[RestoreMoveLeg.ROLLBACK_TO_LIVE]?.operationId)
    }

    @Test fun permitsLegsThatHaveNotStartedYet() {
        val set = RestoreMoveLedgerSet.validate(journal, listOf(allLegs().first()))

        assertEquals(setOf(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK), set.presentLegs)
        assertNull(set[RestoreMoveLeg.ROLLBACK_TO_LIVE])
    }

    @Test fun rejectsLedgerWithReversedOrUnexpectedEndpoints() {
        val wrong = ledger(journal.originalMoveOperationId, journal.rollbackDatabaseName, live)

        assertThrows(IOException::class.java) {
            RestoreMoveLedgerSet.validate(journal, listOf(wrong))
        }
    }

    @Test fun rejectsUnknownOperationId() {
        val unknown = ledger("123e4567-e89b-42d3-a456-426614174099", live, journal.rollbackDatabaseName)

        assertThrows(IOException::class.java) {
            RestoreMoveLedgerSet.validate(journal, listOf(unknown))
        }
    }

    @Test fun rejectsDuplicateOperationIdsEvenWhenLedgerPayloadsMatch() {
        val original = allLegs().first()

        assertThrows(IOException::class.java) {
            RestoreMoveLedgerSet.validate(journal, listOf(original, original))
        }
    }

    @Test fun rejectsTwoLedgersForOneMoveLeg() {
        val original = allLegs().first()
        val duplicateLeg = original.copy(destinationDatabaseName = journal.stagedDatabaseName)

        assertThrows(IOException::class.java) {
            RestoreMoveLedgerSet.validate(journal, listOf(original, duplicateLeg))
        }
    }
}
