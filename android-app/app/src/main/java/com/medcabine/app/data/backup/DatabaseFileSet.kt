package com.medcabine.app.data.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Read-only description of a SQLite database and every file that may participate
 * in its on-disk state. This type deliberately performs no move or deletion.
 *
 * SQLite sidecars are treated as members of the same ownership set as the main DB:
 * WAL, shared-memory, rollback journal and the app's lock marker.
 */
class DatabaseFileSet private constructor(
    private val directory: File,
    val databaseName: String
) {
    enum class Member(val suffix: String) {
        DATABASE(""),
        WRITE_AHEAD_LOG("-wal"),
        SHARED_MEMORY("-shm"),
        ROLLBACK_JOURNAL("-journal"),
        LOCK_MARKER(".lck")
    }

    enum class Presence {
        ABSENT,
        REGULAR_FILE,
        INVALID
    }

    data class Entry(
        val member: Member,
        val file: File,
        val presence: Presence
    )

    data class Snapshot(
        val databaseName: String,
        val entries: List<Entry>
    ) {
        val presentFiles: List<File>
            get() = entries.filter { it.presence == Presence.REGULAR_FILE }.map { it.file }

        val missingMembers: List<Member>
            get() = entries.filter { it.presence == Presence.ABSENT }.map { it.member }

        val invalidMembers: List<Member>
            get() = entries.filter { it.presence == Presence.INVALID }.map { it.member }

        val isEmpty: Boolean
            get() = presentFiles.isEmpty() && invalidMembers.isEmpty()

        val isSafe: Boolean
            get() = invalidMembers.isEmpty()
    }

    /**
     * Inspect the known file set without changing it. A symlink, directory, special
     * file, or path escaping the database directory is INVALID and must fail closed.
     */
    @Throws(IOException::class)
    fun inspect(): Snapshot {
        val canonicalDirectory = directory.canonicalFile
        if (!canonicalDirectory.isDirectory) {
            throw IOException("Database directory is not an existing directory.")
        }

        val entries = Member.entries.map { member ->
            val file = File(canonicalDirectory, databaseName + member.suffix)
            val presence = when {
                Files.isSymbolicLink(file.toPath()) -> Presence.INVALID
                !file.exists() -> Presence.ABSENT
                !file.isFile -> Presence.INVALID
                file.canonicalFile.parentFile != canonicalDirectory -> Presence.INVALID
                file.canonicalFile != File(canonicalDirectory, file.name) -> Presence.INVALID
                else -> Presence.REGULAR_FILE
            }
            Entry(member, file, presence)
        }
        return Snapshot(databaseName, entries)
    }

    companion object {
        /**
         * Create a file-set descriptor from an app-private database path. The caller
         * remains responsible for supplying the correct private directory.
         */
        fun fromDatabaseFile(databaseFile: File): DatabaseFileSet {
            val absolute = databaseFile.absoluteFile
            val parent = absolute.parentFile
                ?: throw IllegalArgumentException("Database file must have a parent directory.")
            return inDirectory(parent, absolute.name)
        }

        fun inDirectory(directory: File, databaseName: String): DatabaseFileSet {
            require(databaseName.isNotBlank()) { "Database name is required." }
            require(databaseName != "." && databaseName != "..") { "Database name is invalid." }
            require('/' !in databaseName && '\\' !in databaseName) {
                "Database name must not contain a path separator."
            }
            require(databaseName == File(databaseName).name) { "Database name must be a basename." }
            return DatabaseFileSet(directory.absoluteFile, databaseName)
        }
    }
}
