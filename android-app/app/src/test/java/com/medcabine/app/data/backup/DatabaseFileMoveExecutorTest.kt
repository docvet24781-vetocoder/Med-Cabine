package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class DatabaseFileMoveExecutorTest {
    private class MemoryPersistence : DatabaseFileMoveLedgerPersistence {
        var current: DatabaseFileMoveLedger? = null
        var failBeforeNextWrite = false
        var failAfterNextWrite = false
        var failAfterNextWriteDurabilityConfirmed = true
        var failNextRead = false

        override fun read(): DatabaseFileMoveLedger? {
            if (failNextRead) {
                failNextRead = false
                throw IOException("injected read failure")
            }
            return current
        }

        override fun write(ledger: DatabaseFileMoveLedger) {
            if (failBeforeNextWrite) {
                failBeforeNextWrite = false
                throw IOException("injected failure before commit")
            }
            current = ledger
            if (failAfterNextWrite) {
                failAfterNextWrite = false
                throw DurablePersistenceWriteException(
                    "injected failure after commit",
                    durabilityConfirmed = failAfterNextWriteDurabilityConfirmed,
                    cause = IOException("injected failure after commit")
                )
            }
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

        fun writeSource(suffix: String = "") {
            File(directory, source + suffix).writeBytes(byteArrayOf(11, 22, 33))
        }

        fun cleanup() {
            directory.deleteRecursively()
        }
    }

    private fun fixture(vararg suffixes: String): Fixture {
        val directory = Files.createTempDirectory("med-cabine-move-executor-").toFile()
        val operationId = UUID.randomUUID().toString()
        val source = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
        if (suffixes.isEmpty()) File(directory, source).writeBytes(byteArrayOf(11, 22, 33))
        else suffixes.forEach { suffix -> File(directory, source + suffix).writeBytes(byteArrayOf(11, 22, 33)) }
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
    fun movesMainDatabaseAndAllPresentSidecarsThenMarksLedgerComplete(): Unit {
        val fixture = fixture("", "-wal", "-journal", ".lck")
        try {
            val persistence = MemoryPersistence()
            val result = DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)

            assertTrue(result.isComplete)
            assertEquals(DatabaseFileMoveLedger.Status.MOVED,
                result.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.status)
            assertEquals(DatabaseFileMoveLedger.Status.ABSENT,
                result.entries.single { it.member == DatabaseFileSet.Member.SHARED_MEMORY }.status)
            for (member in listOf(DatabaseFileSet.Member.DATABASE, DatabaseFileSet.Member.WRITE_AHEAD_LOG,
                    DatabaseFileSet.Member.ROLLBACK_JOURNAL, DatabaseFileSet.Member.LOCK_MARKER)) {
                assertFalse(File(fixture.directory, fixture.ledger.sourceName(member)).exists())
                assertTrue(File(fixture.directory, fixture.ledger.destinationName(member)).isFile)
            }
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun recoversIntentWhenProcessStoppedBeforeAtomicRename(): Unit {
        val fixture = fixture("")
        try {
            val persistence = MemoryPersistence()
            val intent = fixture.ledger.beginMove(DatabaseFileSet.Member.DATABASE)
            persistence.write(intent)

            val result = DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)

            assertTrue(result.isComplete)
            assertTrue(File(fixture.directory, fixture.destination).isFile)
            assertFalse(File(fixture.directory, fixture.source).exists())
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun resolvesExceptionThrownImmediatelyAfterAtomicRenameByInspectingInventory(): Unit {
        val fixture = fixture("")
        try {
            val persistence = MemoryPersistence()
            val operations = fixture.operations(
                injector = DatabaseFileOperationFaultInjector { checkpoint ->
                    if (checkpoint == DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE) {
                        throw IOException("simulated process interruption after rename")
                    }
                }
            )

            val result = DatabaseFileMoveExecutor(operations, persistence).execute(fixture.ledger)

            assertTrue(result.isComplete)
            assertEquals(DatabaseFileMoveLedger.Status.MOVED, persistence.current!!.entries[0].status)
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun leavesDurableIntentWhenDirectorySyncFailsAndRecoversOnNextExecution(): Unit {
        val fixture = fixture("")
        try {
            val persistence = MemoryPersistence()
            val failing = fixture.operations(sync = { throw IOException("injected directory fsync failure") })

            assertThrows(IOException::class.java) {
                DatabaseFileMoveExecutor(failing, persistence).execute(fixture.ledger)
            }
            assertEquals(DatabaseFileMoveLedger.Status.MOVE_INTENT, persistence.current!!.entries[0].status)
            assertFalse(File(fixture.directory, fixture.source).exists())
            assertTrue(File(fixture.directory, fixture.destination).isFile)

            val recovered = DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            assertTrue(recovered.isComplete)
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun reconcilesPreRenameFailureBackToPendingAndAllowsSafeRetry(): Unit {
        val fixture = fixture("")
        try {
            val persistence = MemoryPersistence()
            val failing = fixture.operations(
                injector = DatabaseFileOperationFaultInjector { checkpoint ->
                    if (checkpoint == DatabaseFileOperationCheckpoint.BEFORE_ATOMIC_MOVE) {
                        throw IOException("injected failure before rename")
                    }
                }
            )

            assertThrows(IOException::class.java) {
                DatabaseFileMoveExecutor(failing, persistence).execute(fixture.ledger)
            }
            assertEquals(DatabaseFileMoveLedger.Status.PENDING, persistence.current!!.entries[0].status)
            assertTrue(File(fixture.directory, fixture.source).isFile)
            assertFalse(File(fixture.directory, fixture.destination).exists())

            val recovered = DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            assertTrue(recovered.isComplete)
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun confirmsLedgerWriteThatThrowsAfterAtomicCommitByRereading(): Unit {
        val fixture = fixture("")
        try {
            val persistence = MemoryPersistence().apply { failAfterNextWrite = true }

            val result = DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)

            assertTrue(result.isComplete)
            assertTrue(persistence.current!!.isComplete)
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun refusesToMoveWhenLedgerRenameIsVisibleButDirectoryFsyncIsUnconfirmed(): Unit {
        val fixture = fixture("")
        try {
            val persistence = MemoryPersistence().apply {
                current = fixture.ledger
                failAfterNextWrite = true
                failAfterNextWriteDurabilityConfirmed = false
            }

            assertThrows(IOException::class.java) {
                DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            }
            assertEquals(
                DatabaseFileMoveLedger.Status.MOVE_INTENT,
                persistence.current!!.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.status
            )
            assertTrue(File(fixture.directory, fixture.source).isFile)
            assertFalse(File(fixture.directory, fixture.destination).exists())
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun stopsBeforeMovingAnythingWhenLedgerWriteDidNotCommit(): Unit {
        val fixture = fixture("")
        try {
            val persistence = MemoryPersistence().apply { failBeforeNextWrite = true }

            assertThrows(IOException::class.java) {
                DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            }
            assertTrue(File(fixture.directory, fixture.source).isFile)
            assertFalse(File(fixture.directory, fixture.destination).exists())
            assertEquals(null, persistence.current)
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun failsClosedWhenBothSourceAndDestinationExistForMoveIntent(): Unit {
        val fixture = fixture("")
        try {
            File(fixture.directory, fixture.destination).writeBytes(byteArrayOf(44, 55))
            val persistence = MemoryPersistence().apply {
                current = fixture.ledger.beginMove(DatabaseFileSet.Member.DATABASE)
            }

            assertThrows(IOException::class.java) {
                DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            }
            assertTrue(File(fixture.directory, fixture.source).isFile)
            assertTrue(File(fixture.directory, fixture.destination).isFile)
        } finally {
            fixture.cleanup()
        }
    }

    @Test
    fun serializesConcurrentExecutorsForTheSameDatabaseDirectory(): Unit {
        val fixture = fixture("", "-wal")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val persistence = MemoryPersistence()
            val start = CountDownLatch(1)
            val first = pool.submit<DatabaseFileMoveLedger> {
                start.await()
                DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            }
            val second = pool.submit<DatabaseFileMoveLedger> {
                start.await()
                DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            }
            start.countDown()

            assertTrue(first.get().isComplete)
            assertTrue(second.get().isComplete)
            assertTrue(persistence.current!!.isComplete)
            assertTrue(File(fixture.directory, fixture.destination).isFile)
            assertTrue(File(fixture.directory, fixture.destination + "-wal").isFile)
        } finally {
            pool.shutdownNow()
            fixture.cleanup()
        }
    }

    @Test
    fun rejectsPersistedLedgerForDifferentOperationBeforeAnyMove(): Unit {
        val fixture = fixture("")
        try {
            val otherId = UUID.randomUUID().toString()
            val other = fixture.ledger.copy(operationId = otherId)
            val persistence = MemoryPersistence().apply { current = other }

            assertThrows(IOException::class.java) {
                DatabaseFileMoveExecutor(fixture.operations(), persistence).execute(fixture.ledger)
            }
            assertTrue(File(fixture.directory, fixture.source).isFile)
        } finally {
            fixture.cleanup()
        }
    }
}
