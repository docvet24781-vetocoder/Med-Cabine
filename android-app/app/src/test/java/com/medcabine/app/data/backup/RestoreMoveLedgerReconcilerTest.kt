package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class RestoreMoveLedgerReconcilerTest {
    private val journal = RestoreJournalRecord(
        operationId = "123e4567-e89b-42d3-a456-426614174000",
        phase = RestoreJournalPhase.ORIGINAL_MOVED,
        createdAtEpochMillis = 1800000000000L,
        stagedDatabaseName = "med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db",
        rollbackDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db"
    )

    @Test
    fun acceptsFourConsistentEmptyInventoriesWhenNoMoveHasStarted() {
        val result = RestoreMoveLedgerReconciler.reconcile(journal, emptyList(), inventories())
        assertTrue(result.isEmpty())
    }

    @Test
    fun rejectsFilesAtDestinationWhenItsLedgerIsMissing() {
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                liveName(), journal.rollbackDatabaseName, false, true
            )
        )
        assertThrows(IOException::class.java) {
            RestoreMoveLedgerReconciler.reconcile(journal, emptyList(), inventory)
        }
    }

    @Test
    fun pendingLedgerRemainsPendingWhenSourceExistsAndDestinationIsEmpty() {
        val ledger = newLedger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.PENDING)
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                liveName(), journal.rollbackDatabaseName, true, false
            )
        )
        val result = RestoreMoveLedgerReconciler.reconcile(journal, listOf(ledger), inventory)
        assertEquals(
            DatabaseFileMoveLedger.Status.PENDING,
            result.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).entries
                .single { it.member == DatabaseFileSet.Member.DATABASE }.status
        )
    }

    @Test
    fun resolvesMoveIntentAfterAtomicRenameWhenOnlyDestinationExists() {
        val ledger = newLedger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVE_INTENT)
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                liveName(), journal.rollbackDatabaseName, false, true
            )
        )
        val result = RestoreMoveLedgerReconciler.reconcile(journal, listOf(ledger), inventory)
        assertEquals(
            DatabaseFileMoveLedger.Status.MOVED,
            result.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK).entries
                .single { it.member == DatabaseFileSet.Member.DATABASE }.status
        )
    }

    @Test
    fun reconcilesPartialDatabaseAndWalMoveIntentForEveryDeclaredLeg() {
        for (leg in RestoreMoveLeg.entries) {
            val (source, destination) = names(leg)
            val initialSnapshot = snapshot(
                source,
                setOf(DatabaseFileSet.Member.DATABASE, DatabaseFileSet.Member.WRITE_AHEAD_LOG)
            )
            val initial = DatabaseFileMoveLedger.fromSnapshot(
                operationId = operationId(leg),
                sourceDatabaseName = source,
                destinationDatabaseName = destination,
                snapshot = initialSnapshot
            )
            val ledger = initial.copy(entries = initial.entries.map { entry ->
                if (entry.member == DatabaseFileSet.Member.DATABASE ||
                    entry.member == DatabaseFileSet.Member.WRITE_AHEAD_LOG
                ) entry.copy(status = DatabaseFileMoveLedger.Status.MOVE_INTENT) else entry
            })
            val inventory = inventories(
                leg to RestoreMoveLedgerReconciler.Endpoints(
                    snapshot(source, setOf(DatabaseFileSet.Member.WRITE_AHEAD_LOG)),
                    snapshot(destination, setOf(DatabaseFileSet.Member.DATABASE))
                )
            )
            // ROLLBACK_TO_LIVE consumes the rollback file set created by
            // ORIGINAL_TO_ROLLBACK. Model that prerequisite ledger as well;
            // otherwise the reconciler correctly rejects a populated rollback
            // destination whose creating move has no durable ledger.
            val ledgers = if (leg == RestoreMoveLeg.ROLLBACK_TO_LIVE) {
                val originalSource = liveName()
                val originalDestination = journal.rollbackDatabaseName
                val originalLedger = DatabaseFileMoveLedger.fromSnapshot(
                    operationId = journal.originalMoveOperationId,
                    sourceDatabaseName = originalSource,
                    destinationDatabaseName = originalDestination,
                    snapshot = snapshot(
                        originalSource,
                        setOf(DatabaseFileSet.Member.DATABASE, DatabaseFileSet.Member.WRITE_AHEAD_LOG)
                    )
                ).copy(entries = DatabaseFileSet.Member.entries.map { member ->
                    DatabaseFileMoveLedger.Entry(
                        member = member,
                        status = when (member) {
                            DatabaseFileSet.Member.DATABASE -> DatabaseFileMoveLedger.Status.PENDING
                            DatabaseFileSet.Member.WRITE_AHEAD_LOG -> DatabaseFileMoveLedger.Status.MOVE_INTENT
                            else -> DatabaseFileMoveLedger.Status.ABSENT
                        }
                    )
                })
                listOf(ledger, originalLedger)
            } else {
                listOf(ledger)
            }
            val reconciled = RestoreMoveLedgerReconciler.reconcile(journal, ledgers, inventory)
                .getValue(leg)

            assertEquals(
                "database member should resolve to MOVED for $leg",
                DatabaseFileMoveLedger.Status.MOVED,
                reconciled.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.status
            )
            assertEquals(
                "WAL member should return to PENDING for $leg",
                DatabaseFileMoveLedger.Status.PENDING,
                reconciled.entries.single { it.member == DatabaseFileSet.Member.WRITE_AHEAD_LOG }.status
            )
        }
    }

    @Test
    fun rejectsAmbiguousWalMoveIntentEvenWhenMainDatabaseIsConsistent() {
        val source = liveName()
        val destination = journal.rollbackDatabaseName
        val initial = DatabaseFileMoveLedger.fromSnapshot(
            operationId = operationId(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK),
            sourceDatabaseName = source,
            destinationDatabaseName = destination,
            snapshot = snapshot(
                source,
                setOf(DatabaseFileSet.Member.DATABASE, DatabaseFileSet.Member.WRITE_AHEAD_LOG)
            )
        )
        val ledger = initial.copy(entries = initial.entries.map {
            if (it.member == DatabaseFileSet.Member.WRITE_AHEAD_LOG) {
                it.copy(status = DatabaseFileMoveLedger.Status.MOVE_INTENT)
            } else {
                it
            }
        })
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to RestoreMoveLedgerReconciler.Endpoints(
                snapshot(source, setOf(DatabaseFileSet.Member.DATABASE, DatabaseFileSet.Member.WRITE_AHEAD_LOG)),
                snapshot(destination, setOf(DatabaseFileSet.Member.WRITE_AHEAD_LOG))
            )
        )
        assertThrows(IOException::class.java) {
            RestoreMoveLedgerReconciler.reconcile(journal, listOf(ledger), inventory)
        }
    }

    @Test
    fun preservesAmbiguousMoveIntentWhenBothSidesExist() {
        val ledger = newLedger(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK, DatabaseFileMoveLedger.Status.MOVE_INTENT)
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                liveName(), journal.rollbackDatabaseName, true, true
            )
        )
        assertThrows(IOException::class.java) {
            RestoreMoveLedgerReconciler.reconcile(journal, listOf(ledger), inventory)
        }
    }

    @Test
    fun rejectsInventoryWhoseDatabaseNameDoesNotMatchJournalBinding() {
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                "unexpected.db", journal.rollbackDatabaseName, true, false
            )
        )
        assertThrows(IOException::class.java) {
            RestoreMoveLedgerReconciler.reconcile(journal, emptyList(), inventory)
        }
    }

    @Test
    fun rejectsConflictingInventoriesForTheSameLiveDatabaseEndpoint() {
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                liveName(), journal.rollbackDatabaseName, true, false
            )
        ).toMutableMap().apply {
            put(
                RestoreMoveLeg.STAGED_TO_LIVE,
                endpoint(journal.stagedDatabaseName, liveName(), false, false)
            )
        }
        assertThrows(IOException::class.java) {
            RestoreMoveLedgerReconciler.reconcile(journal, emptyList(), inventory)
        }
    }

    @Test
    fun rollbackReconcilesOnlyLatestMoveLegAfterEarlierEndpointsAreReused() {
        val rollbackJournal = journal.copy(phase = RestoreJournalPhase.ROLLBACK_STARTED)
        val original = newLedger(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
            DatabaseFileMoveLedger.Status.MOVED
        )
        val install = newLedger(
            RestoreMoveLeg.STAGED_TO_LIVE,
            DatabaseFileMoveLedger.Status.MOVED
        )
        val failedInstall = newLedger(
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
            DatabaseFileMoveLedger.Status.MOVED
        )
        val rollback = newLedger(
            RestoreMoveLeg.ROLLBACK_TO_LIVE,
            DatabaseFileMoveLedger.Status.MOVE_INTENT
        )
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                liveName(), journal.rollbackDatabaseName, true, false
            ),
            RestoreMoveLeg.STAGED_TO_LIVE to endpoint(
                journal.stagedDatabaseName, liveName(), true, true
            ),
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to endpoint(
                liveName(), journal.stagedDatabaseName, true, true
            ),
            RestoreMoveLeg.ROLLBACK_TO_LIVE to endpoint(
                journal.rollbackDatabaseName, liveName(), false, true
            )
        )

        val result = RestoreMoveLedgerReconciler.reconcile(
            rollbackJournal,
            listOf(original, install, failedInstall, rollback),
            inventory
        )

        assertEquals(original, result.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK))
        assertEquals(install, result.getValue(RestoreMoveLeg.STAGED_TO_LIVE))
        assertEquals(failedInstall, result.getValue(RestoreMoveLeg.FAILED_INSTALL_TO_STAGING))
        assertEquals(
            DatabaseFileMoveLedger.Status.MOVED,
            result.getValue(RestoreMoveLeg.ROLLBACK_TO_LIVE).entries
                .single { it.member == DatabaseFileSet.Member.DATABASE }.status
        )
    }

    @Test
    fun keepsPreparedRollbackLedgerUntouchedUntilInstalledCandidateIsStaged() {
        val rollbackJournal = journal.copy(phase = RestoreJournalPhase.ROLLBACK_STARTED)
        val original = newLedger(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
            DatabaseFileMoveLedger.Status.MOVED
        )
        val install = newLedger(
            RestoreMoveLeg.STAGED_TO_LIVE,
            DatabaseFileMoveLedger.Status.MOVED
        )
        val rollback = newLedger(
            RestoreMoveLeg.ROLLBACK_TO_LIVE,
            DatabaseFileMoveLedger.Status.PENDING
        )
        val inventory = inventories(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK to endpoint(
                liveName(), journal.rollbackDatabaseName, true, true
            ),
            RestoreMoveLeg.STAGED_TO_LIVE to endpoint(
                journal.stagedDatabaseName, liveName(), false, true
            ),
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING to endpoint(
                liveName(), journal.stagedDatabaseName, true, false
            ),
            RestoreMoveLeg.ROLLBACK_TO_LIVE to endpoint(
                journal.rollbackDatabaseName, liveName(), true, true
            )
        )

        val result = RestoreMoveLedgerReconciler.reconcile(
            rollbackJournal,
            listOf(original, install, rollback),
            inventory
        )

        assertEquals(original, result.getValue(RestoreMoveLeg.ORIGINAL_TO_ROLLBACK))
        assertEquals(install, result.getValue(RestoreMoveLeg.STAGED_TO_LIVE))
        assertEquals(rollback, result.getValue(RestoreMoveLeg.ROLLBACK_TO_LIVE))
        assertEquals(
            RestoreLedgerRecoveryAction.STAGE_FAILED_INSTALL_DATABASE,
            RestoreLedgerRecoveryPlanner.decideReconciled(
                rollbackJournal,
                result.values
            ).action
        )
    }

    @Test
    fun rejectsUnresolvedIntentInHistoricalLegAfterSuccessorHasStarted() {
        val rollbackJournal = journal.copy(phase = RestoreJournalPhase.ROLLBACK_STARTED)
        val original = newLedger(
            RestoreMoveLeg.ORIGINAL_TO_ROLLBACK,
            DatabaseFileMoveLedger.Status.MOVED
        )
        val install = newLedger(
            RestoreMoveLeg.STAGED_TO_LIVE,
            DatabaseFileMoveLedger.Status.MOVE_INTENT
        )
        val failedInstall = newLedger(
            RestoreMoveLeg.FAILED_INSTALL_TO_STAGING,
            DatabaseFileMoveLedger.Status.MOVED
        )

        assertThrows(IOException::class.java) {
            RestoreMoveLedgerReconciler.reconcile(
                rollbackJournal,
                listOf(original, install, failedInstall),
                inventories()
            )
        }
    }

    private fun newLedger(
        leg: RestoreMoveLeg,
        databaseStatus: DatabaseFileMoveLedger.Status
    ): DatabaseFileMoveLedger {
        val (source, destination) = names(leg)
        val initial = DatabaseFileMoveLedger.fromSnapshot(
            operationId = operationId(leg),
            sourceDatabaseName = source,
            destinationDatabaseName = destination,
            snapshot = snapshot(source, databasePresent = true)
        )
        return initial.copy(entries = initial.entries.map {
            if (it.member == DatabaseFileSet.Member.DATABASE) it.copy(status = databaseStatus) else it
        })
    }

    private fun inventories(
        vararg overrides: Pair<RestoreMoveLeg, RestoreMoveLedgerReconciler.Endpoints>
    ): Map<RestoreMoveLeg, RestoreMoveLedgerReconciler.Endpoints> {
        // Share snapshots by their observed database name so overlapping move legs
        // see one consistent inventory. Then apply each leg's explicit override
        // directly; this is essential for tests that intentionally supply a wrong
        // endpoint name and verify that journal binding validation rejects it.
        val shared = linkedMapOf<String, DatabaseFileSet.Snapshot>()
        for ((_, endpoints) in overrides) {
            shared[endpoints.source.databaseName] = endpoints.source
            shared[endpoints.destination.databaseName] = endpoints.destination
        }
        val result = RestoreMoveLeg.entries.associateWith { leg ->
            val (sourceName, destinationName) = names(leg)
            RestoreMoveLedgerReconciler.Endpoints(
                shared[sourceName] ?: snapshot(sourceName, false),
                shared[destinationName] ?: snapshot(destinationName, false)
            )
        }.toMutableMap()
        overrides.forEach { (leg, endpoints) -> result[leg] = endpoints }
        return result
    }

    private fun endpoint(
        source: String,
        destination: String,
        sourceHasDatabase: Boolean,
        destinationHasDatabase: Boolean
    ) = RestoreMoveLedgerReconciler.Endpoints(
        snapshot(source, sourceHasDatabase),
        snapshot(destination, destinationHasDatabase)
    )

    private fun snapshot(name: String, databasePresent: Boolean): DatabaseFileSet.Snapshot =
        snapshot(
            name,
            if (databasePresent) setOf(DatabaseFileSet.Member.DATABASE) else emptySet()
        )

    private fun snapshot(
        name: String,
        presentMembers: Set<DatabaseFileSet.Member>
    ): DatabaseFileSet.Snapshot = DatabaseFileSet.Snapshot(
        databaseName = name,
        entries = DatabaseFileSet.Member.entries.map { member ->
            DatabaseFileSet.Entry(
                member = member,
                file = File("/test/" + name + member.suffix),
                presence = if (member in presentMembers) {
                    DatabaseFileSet.Presence.REGULAR_FILE
                } else {
                    DatabaseFileSet.Presence.ABSENT
                }
            )
        }
    )

    private fun names(leg: RestoreMoveLeg): Pair<String, String> = when (leg) {
        RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> liveName() to journal.rollbackDatabaseName
        RestoreMoveLeg.STAGED_TO_LIVE -> journal.stagedDatabaseName to liveName()
        RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> liveName() to journal.stagedDatabaseName
        RestoreMoveLeg.ROLLBACK_TO_LIVE -> journal.rollbackDatabaseName to liveName()
    }

    private fun liveName() = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME

    private fun operationId(leg: RestoreMoveLeg): String = when (leg) {
        RestoreMoveLeg.ORIGINAL_TO_ROLLBACK -> journal.originalMoveOperationId
        RestoreMoveLeg.STAGED_TO_LIVE -> journal.installMoveOperationId
        RestoreMoveLeg.FAILED_INSTALL_TO_STAGING -> journal.failedInstallMoveOperationId
        RestoreMoveLeg.ROLLBACK_TO_LIVE -> journal.rollbackMoveOperationId
    }
}
