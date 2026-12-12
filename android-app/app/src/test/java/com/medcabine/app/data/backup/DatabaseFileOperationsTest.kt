package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseFileOperationsTest {
    private data class Scope(
        val directory: File,
        val operationId: String = UUID.randomUUID().toString()
    ) {
        val staged = "med-cabine-restore-$operationId.db"
        val rollback = "med-cabine-rollback-$operationId.db"
        fun operations(
            injector: DatabaseFileOperationFaultInjector = DatabaseFileOperationFaultInjector.NONE,
            sync: () -> Unit = {}
        ) = ScopedDatabaseFileOperations(directory, operationId, injector, sync)
    }

    private fun scope(): Scope =
        Scope(Files.createTempDirectory("med-cabine-file-ops-").toFile())

    private fun writeMember(directory: File, databaseName: String, member: DatabaseFileSet.Member) {
        File(directory, databaseName + member.suffix).writeBytes(byteArrayOf(7, 8, 9))
    }

    @Test
    fun scopeAllowsOnlyLiveAndOperationBoundDatabaseNames(): Unit {
        val scope = scope()
        try {
            val operations = scope.operations()
            assertTrue(operations.inspect(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).isEmpty)
            assertTrue(operations.inspect(scope.staged).isEmpty)
            assertThrows(IOException::class.java) { operations.inspect("another-operation.db") }
            assertThrows(IOException::class.java) {
                operations.moveAtomically(
                    DatabaseFileSet.Member.DATABASE,
                    "another-operation.db",
                    scope.rollback
                )
            }
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun atomicallyMovesOneRegularMemberAndLeavesOtherMembersUntouched(): Unit {
        val scope = scope()
        try {
            writeMember(scope.directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, DatabaseFileSet.Member.DATABASE)
            writeMember(scope.directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, DatabaseFileSet.Member.WRITE_AHEAD_LOG)
            val operations = scope.operations()

            operations.moveAtomically(
                DatabaseFileSet.Member.DATABASE,
                ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                scope.rollback
            )

            assertEquals(
                DatabaseFileSet.Presence.ABSENT,
                operations.inspect(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).entries[0].presence
            )
            assertEquals(
                DatabaseFileSet.Presence.REGULAR_FILE,
                operations.inspect(scope.rollback).entries[0].presence
            )
            assertEquals(
                DatabaseFileSet.Presence.REGULAR_FILE,
                operations.inspect(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).entries[1].presence
            )
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun refusesDestinationCollisionWithoutOverwritingEitherCandidate(): Unit {
        val scope = scope()
        try {
            val live = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            writeMember(scope.directory, live, DatabaseFileSet.Member.DATABASE)
            writeMember(scope.directory, scope.rollback, DatabaseFileSet.Member.DATABASE)
            val sourceBytes = File(scope.directory, live).readBytes()
            val destinationBytes = File(scope.directory, scope.rollback).readBytes()

            assertThrows(IOException::class.java) {
                scope.operations().moveAtomically(DatabaseFileSet.Member.DATABASE, live, scope.rollback)
            }
            assertTrue(File(scope.directory, live).exists())
            assertTrue(File(scope.directory, scope.rollback).exists())
            assertTrue(sourceBytes.contentEquals(File(scope.directory, live).readBytes()))
            assertTrue(destinationBytes.contentEquals(File(scope.directory, scope.rollback).readBytes()))
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun refusesMissingSourceAndDoesNotCreateDestination(): Unit {
        val scope = scope()
        try {
            assertThrows(IOException::class.java) {
                scope.operations().moveAtomically(
                    DatabaseFileSet.Member.DATABASE,
                    ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                    scope.rollback
                )
            }
            assertFalse(File(scope.directory, scope.rollback).exists())
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsSymlinkSourceAndPreservesItsTarget(): Unit {
        val scope = scope()
        try {
            val live = File(scope.directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME)
            val target = File(scope.directory, "sentinel.db").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            Files.createSymbolicLink(live.toPath(), target.toPath())

            assertThrows(IOException::class.java) {
                scope.operations().moveAtomically(
                    DatabaseFileSet.Member.DATABASE,
                    ScopedDatabaseFileOperations.LIVE_DATABASE_NAME,
                    scope.rollback
                )
            }
            assertTrue(target.isFile)
            assertEquals(DatabaseFileSet.Presence.INVALID,
                scope.operations().inspect(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME).entries[0].presence)
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun failureBeforeAtomicMovePreservesTheOriginalSourceAndAbsentDestination(): Unit {
        val scope = scope()
        try {
            val live = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            writeMember(scope.directory, live, DatabaseFileSet.Member.DATABASE)
            val sourceBytes = File(scope.directory, live).readBytes()
            val operations = scope.operations(
                injector = DatabaseFileOperationFaultInjector { checkpoint ->
                    if (checkpoint == DatabaseFileOperationCheckpoint.BEFORE_ATOMIC_MOVE) {
                        throw IOException("injected pre-rename failure")
                    }
                }
            )

            assertThrows(IOException::class.java) {
                operations.moveAtomically(DatabaseFileSet.Member.DATABASE, live, scope.rollback)
            }
            assertTrue(sourceBytes.contentEquals(File(scope.directory, live).readBytes()))
            assertFalse(File(scope.directory, scope.rollback).exists())
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun failureImmediatelyAfterAtomicMoveLeavesInventoryForReconciliation(): Unit {
        val scope = scope()
        try {
            val live = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            writeMember(scope.directory, live, DatabaseFileSet.Member.DATABASE)
            val operations = scope.operations(
                injector = DatabaseFileOperationFaultInjector { checkpoint ->
                    if (checkpoint == DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE) {
                        throw IOException("injected post-rename failure")
                    }
                }
            )

            assertThrows(IOException::class.java) {
                operations.moveAtomically(DatabaseFileSet.Member.DATABASE, live, scope.rollback)
            }
            assertEquals(DatabaseFileSet.Presence.ABSENT, operations.inspect(live).entries[0].presence)
            assertEquals(DatabaseFileSet.Presence.REGULAR_FILE, operations.inspect(scope.rollback).entries[0].presence)
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun directorySyncFailureIsReportedWithoutDeletingMovedCandidate(): Unit {
        val scope = scope()
        try {
            val live = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            writeMember(scope.directory, live, DatabaseFileSet.Member.DATABASE)
            val operations = scope.operations(sync = { throw IOException("injected fsync failure") })
            operations.moveAtomically(DatabaseFileSet.Member.DATABASE, live, scope.rollback)

            assertThrows(IOException::class.java) { operations.syncDirectory() }
            assertTrue(File(scope.directory, scope.rollback).isFile)
            assertFalse(File(scope.directory, live).exists())
        } finally {
            scope.directory.deleteRecursively()
        }
    }

    @Test
    fun directorySyncRunsBothFaultCheckpoints(): Unit {
        val scope = scope()
        try {
            val checkpoints = mutableListOf<DatabaseFileOperationCheckpoint>()
            scope.operations(
                injector = DatabaseFileOperationFaultInjector { checkpoints += it },
                sync = {}
            ).syncDirectory()

            assertEquals(
                listOf(
                    DatabaseFileOperationCheckpoint.BEFORE_DIRECTORY_FSYNC,
                    DatabaseFileOperationCheckpoint.AFTER_DIRECTORY_FSYNC
                ),
                checkpoints
            )
        } finally {
            scope.directory.deleteRecursively()
        }
    }
}
