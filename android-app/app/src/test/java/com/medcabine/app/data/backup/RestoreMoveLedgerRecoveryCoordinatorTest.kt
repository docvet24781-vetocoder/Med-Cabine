package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreMoveLedgerRecoveryCoordinatorTest {
    private val journal = journal("123e4567-e89b-42d3-a456-426614174000")

    @Test
    fun requiresAStoreForEveryDeclaredMoveLeg() {
        val stores = stores()
        assertThrows(IOException::class.java) {
            RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
                journal,
                stores - RestoreMoveLeg.ROLLBACK_TO_LIVE,
                inventories(false, false, false)
            )
        }
        assertTrue(stores.values.all { it.readCount == 0 })
    }

    @Test
    fun resolvesRenameCompletedIntentAndPersistsBeforeReturningEvidence() {
        val original = ledger(DatabaseFileMoveLedger.Status.MOVE_INTENT)
        val stores = stores(original)
        val evidence = RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
            journal,
            stores,
            inventories(live = false, staged = false, rollback = true)
        )

        val durable = stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).value!!
        assertEquals(
            DatabaseFileMoveLedger.Status.MOVED,
            durable.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.status
        )
        assertEquals(listOf(durable), evidence.ledgers.toList())
        assertEquals(
            RestoreLedgerRecoveryAction.RESTORE_ORIGINAL_DATABASE,
            RestoreLedgerRecoveryPlanner.decide(journal, evidence).action
        )
    }

    @Test
    fun resolvesIntentBackToPendingWhenRenameDidNotOccur() {
        val original = ledger(DatabaseFileMoveLedger.Status.MOVE_INTENT)
        val stores = stores(original)
        val evidence = RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
            journal,
            stores,
            inventories(live = true, staged = false, rollback = false)
        )

        assertEquals(
            DatabaseFileMoveLedger.Status.PENDING,
            stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).value!!
                .entries.single { it.member == DatabaseFileSet.Member.DATABASE }.status
        )
        assertEquals(
            RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
            RestoreLedgerRecoveryPlanner.decide(journal, evidence).action
        )
    }

    @Test
    fun ambiguousInventoryNeverProducesPersistedRecoveryEvidence() {
        val stores = stores(ledger(DatabaseFileMoveLedger.Status.MOVE_INTENT))
        assertThrows(IOException::class.java) {
            RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
                journal,
                stores,
                inventories(live = true, staged = false, rollback = true)
            )
        }
        assertEquals(0, stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).writeCount)
    }

    @Test
    fun failedWriteWithoutDurableCommitDoesNotProduceEvidence() {
        val original = ledger(DatabaseFileMoveLedger.Status.MOVE_INTENT)
        val stores = stores(original)
        stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).writeBehavior = { throw IOException("injected before commit") }

        assertThrows(IOException::class.java) {
            RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
                journal,
                stores,
                inventories(live = false, staged = false, rollback = true)
            )
        }
        assertEquals(original, stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).value)
    }

    @Test
    fun exceptionAfterDurableCommitIsAcceptedOnlyAfterExactReread() {
        val original = ledger(DatabaseFileMoveLedger.Status.MOVE_INTENT)
        val stores = stores(original)
        val store = stores.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK)
        store.writeBehavior = { next ->
            store.value = next
            throw DurablePersistenceWriteException(
                "injected after atomic durable commit",
                durabilityConfirmed = true,
                cause = IOException("injected after atomic durable commit")
            )
        }

        val evidence = RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
            journal,
            stores,
            inventories(live = false, staged = false, rollback = true)
        )
        assertEquals(
            DatabaseFileMoveLedger.Status.MOVED,
            evidence.ledgers.single().entries.single { it.member == DatabaseFileSet.Member.DATABASE }.status
        )
        assertTrue(store.readCount >= 3)
    }

    @Test
    fun emptyRecoveryStillRereadsAllFourStoresBeforeReturningEvidence() {
        val stores = stores()
        val evidence = RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
            journal,
            stores,
            inventories(live = false, staged = false, rollback = false)
        )
        assertTrue(evidence.ledgers.isEmpty())
        assertTrue(stores.values.all { it.readCount == 2 })
        assertTrue(stores.values.all { it.writeCount == 0 })
    }

    @Test
    fun plannerRejectsEvidenceBoundToAnotherRestoreOperation() {
        val stores = stores(ledger(DatabaseFileMoveLedger.Status.MOVED))
        val evidence = RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
            journal,
            stores,
            inventories(live = false, staged = false, rollback = true)
        )
        val otherJournal = journal("123e4567-e89b-42d3-a456-426614174001")

        val decision = RestoreLedgerRecoveryPlanner.decide(otherJournal, evidence)
        assertEquals(RestoreLedgerRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW, decision.action)
        assertFalse(decision.reason.isBlank())
    }

    @Test
    fun reconcilesOnlyCurrentRollbackLegAndPreservesHistoricalLedgerEvidence() {
        val initial = mapOf(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to ledger(
                RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
                DatabaseFileMoveLedger.Status.MOVED
            ),
            RestoreMoveLeg.STAGED_TO_LIVE to ledger(
                RestoreMoveLeg.STAGED_TO_LIVE,
                DatabaseFileMoveLedger.Status.MOVED
            ),
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to ledger(
                RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
                DatabaseFileMoveLedger.Status.MOVED
            ),
            RestoreMoveLeg.ROLLBACK_TO_LIVE to ledger(
                RestoreMoveLeg.ROLLBACK_TO_LIVE,
                DatabaseFileMoveLedger.Status.MOVE_INTENT
            )
        )
        val stores = RestoreMoveLeg.entries.associateWith { leg ->
            MemoryLedgerStore(initial[leg])
        }

        val evidence = RestoreMoveLedgerRecoveryCoordinator.reconcileAndPersist(
            journal,
            stores,
            inventories(live = true, staged = true, rollback = false)
        )

        for (leg in RestoreMoveLeg.entries) {
            val store = stores.getValue(leg)
            assertTrue("every ledger must be reread after reconciliation: $leg", store.readCount >= 2)
            assertEquals(
                if (leg == RestoreMoveLeg.ROLLBACK_TO_LIVE) 1 else 0,
                store.writeCount
            )
            val expected = if (leg == RestoreMoveLeg.ROLLBACK_TO_LIVE) {
                initial.getValue(leg).copy(entries = initial.getValue(leg).entries.map { entry ->
                    if (entry.member == DatabaseFileSet.Member.DATABASE) {
                        entry.copy(status = DatabaseFileMoveLedger.Status.MOVED)
                    } else entry
                })
            } else {
                initial.getValue(leg)
            }
            assertEquals(expected, store.value)
        }
        assertEquals(
            RestoreLedgerRecoveryAction.PERSIST_ROLLED_BACK_PHASE,
            RestoreLedgerRecoveryPlanner.decide(journal, evidence).action
        )
    }

    private fun stores(
        original: DatabaseFileMoveLedger? = null
    ): Map<RestoreMoveLeg, MemoryLedgerStore> =
        RestoreMoveLeg.entries.associateWith { leg ->
            MemoryLedgerStore(if (leg == RestoreMoveLeg.ORIGINAL_TO_ROLLBACK) original else null)
        }

    private fun inventories(
        live: Boolean,
        staged: Boolean,
        rollback: Boolean
    ): Map<RestoreMoveLeg, RestoreMoveLedgerReconciler.Endpoints> {
        val states = mapOf(
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME to live,
            journal.stagedDatabaseName to staged,
            journal.rollbackDatabaseName to rollback
        )
        fun snapshot(name: String) = DatabaseFileSet.Snapshot(
            databaseName = name,
            entries = DatabaseFileSet.Member.entries.map { member ->
                DatabaseFileSet.Entry(
                    member,
                    File("/test/$name${member.suffix}"),
                    if (member == DatabaseFileSet.Member.DATABASE && states[name] == true) {
                        DatabaseFileSet.Presence.REGULAR_FILE
                    } else {
                        DatabaseFileSet.Presence.ABSENT
                    }
                )
            }
        )
        return RestoreMoveLeg.entries.associateWith { leg ->
            val (source, destination) = names(leg)
            RestoreMoveLedgerReconciler.Endpoints(snapshot(source), snapshot(destination))
        }
    }

    private fun names(leg: RestoreMoveLeg): Pair<String, String> = when (leg) {
        RestoreMoveLeg.ORIGINAL_TO_ROLLBACK ->
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME to journal.rollbackDatabaseName
        RestoreMoveLeg.STAGED_TO_LIVE ->
            journal.stagedDatabaseName to ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
        RestoreMoveLeg.FAILED_INSTALL_TO_STAGING ->
            ScopedDatabaseFileOperations.LIVE_DATABASE_NAME to journal.stagedDatabaseName
        RestoreMoveLeg.ROLLBACK_TO_LIVE ->
            journal.rollbackDatabaseName to ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
    }

    private fun ledger(status: DatabaseFileMoveLedger.Status): DatabaseFileMoveLedger =
        ledger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, status)

    private fun ledger(
        leg: RestoreMoveLeg,
        status: DatabaseFileMoveLedger.Status
    ): DatabaseFileMoveLedger {
        val (source, destination) = names(leg)
        val operationId = when (leg) {
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> journal.originalMoveOperationId
            RestoreMoveLeg.STAGED_TO_LIVE -> journal.installMoveOperationId
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> journal.failedInstallMoveOperationId
            RestoreMoveLeg.ROLLBACK_TO_LIVE -> journal.rollbackMoveOperationId
        }
        val snapshot = DatabaseFileSet.Snapshot(
            source,
            DatabaseFileSet.Member.entries.map { member ->
                DatabaseFileSet.Entry(
                    member,
                    File("/test/$source${member.suffix}"),
                    if (member == DatabaseFileSet.Member.DATABASE) DatabaseFileSet.Presence.REGULAR_FILE
                    else DatabaseFileSet.Presence.ABSENT
                )
            }
        )
        return DatabaseFileMoveLedger.fromSnapshot(
            operationId,
            source,
            destination,
            snapshot
        ).copy(entries = DatabaseFileSet.Member.entries.map { member ->
            DatabaseFileMoveLedger.Entry(
                member,
                if (member == DatabaseFileSet.Member.DATABASE) status
                else DatabaseFileMoveLedger.Status.ABSENT
            )
        })
    }

    private fun journal(operationId: String) = RestoreJournalRecord(
        operationId = operationId,
        phase = RestoreJournalPhase.ROLLBACK_STARTED,
        createdAtEpochMillis = 1800000000000L,
        stagedDatabaseName = "med-cabine-restore-$operationId.db",
        rollbackDatabaseName = "med-cabine-rollback-$operationId.db"
    )

    private class MemoryLedgerStore(
        var value: DatabaseFileMoveLedger?
    ) : DatabaseFileMoveLedgerPersistence {
        var readCount = 0
        var writeCount = 0
        var writeBehavior: ((DatabaseFileMoveLedger) -> Unit)? = null

        override fun read(): DatabaseFileMoveLedger? {
            readCount++
            return value
        }

        override fun write(ledger: DatabaseFileMoveLedger) {
            writeCount++
            val behavior = writeBehavior
            if (behavior != null) behavior(ledger) else value = ledger
        }
    }
}
