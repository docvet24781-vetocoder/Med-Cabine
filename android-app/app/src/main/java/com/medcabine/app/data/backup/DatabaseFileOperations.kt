package com.medcabine.app.data.backup

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Narrow filesystem boundary for a single restore operation.
 *
 * The scope is limited to the live database and the two filenames derived from this
 * operation ID. Callers must still persist MOVE_INTENT before calling moveAtomically,
 * persist MOVED only after it returns, and reread durable state after any exception.
 */
internal interface DatabaseFileOperations {
    @Throws(IOException::class)
    fun inspect(databaseName: String): DatabaseFileSet.Snapshot

    @Throws(IOException::class)
    fun moveAtomically(
        member: DatabaseFileSet.Member,
        sourceDatabaseName: String,
        destinationDatabaseName: String
    )

    @Throws(IOException::class)
    fun syncDirectory()
}

internal enum class DatabaseFileOperationCheckpoint {
    BEFORE_ATOMIC_MOVE,
    AFTER_ATOMIC_MOVE,
    BEFORE_DIRECTORY_FSYNC,
    AFTER_DIRECTORY_FSYNC
}

internal fun interface DatabaseFileOperationFaultInjector {
    fun onCheckpoint(checkpoint: DatabaseFileOperationCheckpoint)

    companion object {
        val NONE = DatabaseFileOperationFaultInjector { }
    }
}

/**
 * App-private, operation-scoped implementation. It has no application wiring yet.
 *
 * Only med-cabine.db and this operation's staged/rollback names are addressable.
 * Atomic-move support is mandatory: there is deliberately no non-atomic fallback.
 */
internal class ScopedDatabaseFileOperations(
    directory: File,
    operationId: String,
    private val faultInjector: DatabaseFileOperationFaultInjector = DatabaseFileOperationFaultInjector.NONE,
    directorySync: (() -> Unit)? = null
) : DatabaseFileOperations {
    private val directory = directory.absoluteFile
    private val directorySyncAction: () -> Unit = directorySync ?: { syncDirectoryOnAndroid() }
    private val operationId = operationId.also {
        require(runCatching { UUID.fromString(it) }.isSuccess) { "Operation ID must be a UUID." }
    }
    private val stagedName = "med-cabine-restore-$operationId.db"
    private val rollbackName = "med-cabine-rollback-$operationId.db"
    private val allowedNames = setOf(LIVE_DATABASE_NAME, stagedName, rollbackName)

    init {
        require(this.directory.isDirectory) { "Database directory must already exist." }
        if (Files.isSymbolicLink(this.directory.toPath())) {
            throw IllegalArgumentException("Database directory must not be a symbolic link.")
        }
    }

    override fun inspect(databaseName: String): DatabaseFileSet.Snapshot {
        requireAllowedName(databaseName)
        return DatabaseFileSet.inDirectory(directory, databaseName).inspect()
    }

    override fun moveAtomically(
        member: DatabaseFileSet.Member,
        sourceDatabaseName: String,
        destinationDatabaseName: String
    ) {
        requireAllowedName(sourceDatabaseName)
        requireAllowedName(destinationDatabaseName)
        require(sourceDatabaseName != destinationDatabaseName) {
            "Source and destination database names must differ."
        }

        synchronized(PROCESS_MOVE_LOCK) {
            // Serialize preflight and rename inside this app-private, single-process scope.
            val sourceSnapshot = inspect(sourceDatabaseName)
            val destinationSnapshot = inspect(destinationDatabaseName)
            val source = sourceSnapshot.entries.single { it.member == member }
            val destination = destinationSnapshot.entries.single { it.member == member }

            if (source.presence != DatabaseFileSet.Presence.REGULAR_FILE) {
                throw IOException("Move source is missing or unsafe for $member.")
            }
            if (destination.presence != DatabaseFileSet.Presence.ABSENT) {
                throw IOException("Move destination already exists or is unsafe for $member.")
            }

            val canonicalDirectory = directory.canonicalFile
            val sourceFile = File(canonicalDirectory, sourceDatabaseName + member.suffix)
            val destinationFile = File(canonicalDirectory, destinationDatabaseName + member.suffix)
            requireDirectChild(sourceFile, canonicalDirectory)
            requireDirectChild(destinationFile, canonicalDirectory)

            faultInjector.onCheckpoint(DatabaseFileOperationCheckpoint.BEFORE_ATOMIC_MOVE)
            try {
                Files.move(
                    sourceFile.toPath(),
                    destinationFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (failure: AtomicMoveNotSupportedException) {
                throw IOException("Filesystem does not support the required atomic database-member move.", failure)
            } catch (failure: Exception) {
                if (failure is IOException) throw failure
                throw IOException("Atomic database-member move failed.", failure)
            }
            faultInjector.onCheckpoint(DatabaseFileOperationCheckpoint.AFTER_ATOMIC_MOVE)

            val sourceAfter = inspect(sourceDatabaseName).entries.single { it.member == member }
            val destinationAfter = inspect(destinationDatabaseName).entries.single { it.member == member }
            if (sourceAfter.presence != DatabaseFileSet.Presence.ABSENT ||
                destinationAfter.presence != DatabaseFileSet.Presence.REGULAR_FILE
            ) {
                throw IOException("Post-move inventory is ambiguous; preserve both candidates.")
            }
        }
    }

    override fun syncDirectory() {
        faultInjector.onCheckpoint(DatabaseFileOperationCheckpoint.BEFORE_DIRECTORY_FSYNC)
        try {
            directorySyncAction()
        } catch (failure: Exception) {
            if (failure is IOException) throw failure
            throw IOException("Could not fsync the database directory.", failure)
        }
        faultInjector.onCheckpoint(DatabaseFileOperationCheckpoint.AFTER_DIRECTORY_FSYNC)
    }

    private fun requireAllowedName(name: String) {
        if (name !in allowedNames) {
            throw IOException("Database filename is outside this restore operation's scope.")
        }
    }

    private fun requireDirectChild(file: File, canonicalDirectory: File) {
        if (file.canonicalFile.parentFile != canonicalDirectory ||
            Files.isSymbolicLink(file.toPath())
        ) {
            throw IOException("Database member path is unsafe.")
        }
    }

    private fun syncDirectoryOnAndroid() {
        val descriptor = Os.open(directory.canonicalPath, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    companion object {
        const val LIVE_DATABASE_NAME = "med-cabine.db"
        private val PROCESS_MOVE_LOCK = Any()
    }
}
