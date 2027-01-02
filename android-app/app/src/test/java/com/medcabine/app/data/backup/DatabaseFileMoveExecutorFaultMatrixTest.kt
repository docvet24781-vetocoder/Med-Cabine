package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class DatabaseFileMoveExecutorFaultMatrixTest {
    private class MemoryPersistence : DatabaseFileMoveLedgerPersistence {
        var current: DatabaseFileMoveLedger? = null

        override fun read(): DatabaseFileMoveLedger? = current

        override fun write(ledger: DatabaseFileMoveLedger) {
            current = ledger
        }
    }

    private data class Fixture(
        val directory: File,
        val operationId: String,
        val ledger: DatabaseFileMoveLedger
    ) {
        val source = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
        val destination = "med-cabine-rollback-$operationId.db"

        fun operations(
            injector: DatabaseFileOperationFaultInjector = DatabaseFileOperationFaultInjector.NONE,
            sync: () -> Unit = {}
        ): DatabaseFileOperations =
            ScopedDatabaseFileOperations(directory, operationId, injector, sync)

        fun sourceFile(member: DatabaseFileSet.Member) =
            File(directory, ledger.sourceName(member))

        fun destinationFile(member: DatabaseFileSet.Member) =
            File(directory, ledger.destinationName(member))

        fun cleanup() {
            directory.deleteRecursively()
        }
    }

    private fun fixtureWithEveryMember(): Fixture {
        val directory = Files.createTempDirectory("med-cabine-move-fault-matrix-").toFile()
        val operationId = UUID.randomUUID().toString()
        val source = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
        DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
            File(directory, source + member.suffix).writeBytes(byteArrayOf(index.toByte(), 22, 33))
        }
        val snapshot = DatabaseFileSet.inDirectory(directory, source).inspect()
        val ledger = DatabaseFileMoveLedger.fromSnapshot(
            operationId,
            source,
            "med-cabine-rollback-$operationId.db",
            snapshot
        )
        return Fixture(directory, operationId, ledger)
    }

    @Test
    fun recoversDirectorySyncInterruptionAtEveryDatabaseAndSidecarBoundary(): Unit {
        DatabaseFileSet.Member.entries.forEachIndexed { interruptedAt, target ->
            val fixture = fixtureWithEveryMember()
            try {
                val persistence = MemoryPersistence()
                var syncCalls = 0
                val failingOperations = fixture.operations(sync = {
                    syncCalls += 1
                    if (syncCalls == interruptedAt + 1) {
                        throw IOException("simulated process interruption at $target")
                    }
                })

                assertThrows(IOException::class.java) {
                    DatabaseFileMoveExecutor(failingOperations, persistence).execute(fixture.ledger)
                }

                assertEquals(
                    DatabaseFileMoveLedger.Status.MOVE_INTENT,
                    persistence.current!!.entries.single { it.member == target }.status
                )
                DatabaseFileSet.Member.entries.take(interruptedAt).forEach { moved ->
                    assertFalse(fixture.sourceFile(moved).exists())
                    assertTrue(fixture.destinationFile(moved).isFile)
                    assertEquals(
                        DatabaseFileMoveLedger.Status.MOVED,
                        persistence.current!!.entries.single { it.member == moved }.status
                    )
                }
                assertFalse(fixture.sourceFile(target).exists())
                assertTrue(fixture.destinationFile(target).isFile)

                val recovered = DatabaseFileMoveExecutor(
                    fixture.operations(),
                    persistence
                ).execute(fixture.ledger)

                assertTrue(recovered.isComplete)
                DatabaseFileSet.Member.entries.forEach { member ->
                    assertFalse(fixture.sourceFile(member).exists())
                    assertTrue(fixture.destinationFile(member).isFile)
                    assertEquals(
                        DatabaseFileMoveLedger.Status.MOVED,
                        recovered.entries.single { it.member == member }.status
                    )
                }
            } finally {
                fixture.cleanup()
            }
        }
    }

    @Test
    fun preservesAndRetriesEveryMemberWhenAtomicMoveFailsBeforeRename(): Unit {
        DatabaseFileSet.Member.entries.forEachIndexed { failedAt, target ->
            val fixture = fixtureWithEveryMember()
            try {
                val persistence = MemoryPersistence()
                var moveCalls = 0
                val failingOperations = fixture.operations(
                    injector = DatabaseFileOperationFaultInjector { checkpoint ->
                        if (checkpoint == DatabaseFileOperationCheckpoint.BEFORE_ATOMIC_MOVE) {
                            moveCalls += 1
                            if (moveCalls == failedAt + 1) {
                                throw IOException("simulated permission or storage failure at $target")
                            }
                        }
                    }
                )

                assertThrows(IOException::class.java) {
                    DatabaseFileMoveExecutor(failingOperations, persistence).execute(fixture.ledger)
                }

                assertEquals(
                    DatabaseFileMoveLedger.Status.PENDING,
                    persistence.current!!.entries.single { it.member == target }.status
                )
                assertTrue(fixture.sourceFile(target).isFile)
                assertFalse(fixture.destinationFile(target).exists())
                DatabaseFileSet.Member.entries.take(failedAt).forEach { moved ->
                    assertFalse(fixture.sourceFile(moved).exists())
                    assertTrue(fixture.destinationFile(moved).isFile)
                }
                DatabaseFileSet.Member.entries.drop(failedAt + 1).forEach { untouched ->
                    assertTrue(fixture.sourceFile(untouched).isFile)
                    assertFalse(fixture.destinationFile(untouched).exists())
                }

                val recovered = DatabaseFileMoveExecutor(
                    fixture.operations(),
                    persistence
                ).execute(fixture.ledger)

                assertTrue(recovered.isComplete)
                DatabaseFileSet.Member.entries.forEach { member ->
                    assertFalse(fixture.sourceFile(member).exists())
                    assertTrue(fixture.destinationFile(member).isFile)
                }
            } finally {
                fixture.cleanup()
            }
        }
    }

    @Test
    fun failsClosedAndPreservesUnexpectedSidecarCreatedAfterInitialInventory(): Unit {
        val fixture = fixtureWithEveryMember().let { original ->
            // Rebuild the ledger from an inventory where the shared-memory sidecar is absent.
            File(original.directory, original.source + DatabaseFileSet.Member.SHARED_MEMORY.suffix).delete()
            val snapshot = DatabaseFileSet.inDirectory(original.directory, original.source).inspect()
            original.copy(
                ledger = DatabaseFileMoveLedger.fromSnapshot(
                    original.operationId,
                    original.source,
                    original.destination,
                    snapshot
                )
            )
        }
        try {
            val unexpected = fixture.sourceFile(DatabaseFileSet.Member.SHARED_MEMORY)
            unexpected.writeBytes(byteArrayOf(91, 92, 93))
            val persistence = MemoryPersistence()

            assertThrows(IOException::class.java) {
                DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            }

            // The main database may already have been moved, but neither candidate is deleted.
            assertTrue(fixture.destinationFile(DatabaseFileSet.Member.DATABASE).isFile)
            assertTrue(unexpected.isFile)
            assertFalse(fixture.destinationFile(DatabaseFileSet.Member.SHARED_MEMORY).exists())
        } finally {
            fixture.cleanup()
        }
    }
}
