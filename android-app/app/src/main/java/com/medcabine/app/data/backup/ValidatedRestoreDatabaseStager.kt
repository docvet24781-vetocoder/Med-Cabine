package com.medcabine.app.data.backup

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/**
 * Fault points are deliberately outside the filesystem implementation so tests can
 * interrupt every durability boundary without weakening production behavior.
 */
internal enum class RestoreDatabaseStagingCheckpoint {
    BEFORE_COPY,
    AFTER_COPY_FSYNC,
    AFTER_DESTINATION_RESERVATION,
    AFTER_ATOMIC_PUBLICATION,
    AFTER_TEMPORARY_REMOVAL,
    BEFORE_DIRECTORY_FSYNC,
    AFTER_DIRECTORY_FSYNC,
    BEFORE_REOPEN,
    AFTER_VALIDATION
}

internal fun interface RestoreDatabaseStagingFaultInjector {
    fun onCheckpoint(checkpoint: RestoreDatabaseStagingCheckpoint)

    companion object {
        val NONE = RestoreDatabaseStagingFaultInjector { }
    }
}

/**
 * A durable, operation-scoped candidate database. Ownership is transferred to the
 * restore transaction; this value intentionally does not delete the file on close.
 */
data class StagedRestoreDatabase internal constructor(
    val operationId: String,
    val file: File,
    val metadata: BackupMetadata
)

/**
 * Copies a preflight-validated database into the operation-scoped filename consumed
 * by the restore move protocol. The preflight source is never modified or deleted.
 *
 * Publication reserves the destination with exclusive creation, then atomically renames
 * the fsynced temporary file over that app-owned reservation in the same directory.
 * The exclusive reservation prevents replacing a pre-existing candidate, while rename
 * avoids hard-link permission restrictions on Android app-private files.
 */
class ValidatedRestoreDatabaseStager internal constructor(
    context: Context,
    private val faultInjector: RestoreDatabaseStagingFaultInjector =
        RestoreDatabaseStagingFaultInjector.NONE,
    private val directorySync: ((File) -> Unit)? = null
) {
    private val appContext = context.applicationContext

    suspend fun stage(
        validated: ValidatedRestoreDatabase,
        operationId: String
    ): StagedRestoreDatabase = withContext(Dispatchers.IO) {
        requireCanonicalUuid(operationId)

        val databaseDirectory = appContext.getDatabasePath("restore-directory-probe.db")
            .parentFile?.canonicalFile
            ?: throw IOException("Application database directory is unavailable.")
        if (!databaseDirectory.isDirectory || Files.isSymbolicLink(databaseDirectory.toPath())) {
            throw IOException("Application database directory is not a safe directory.")
        }

        val source = validated.file
        val canonicalSource = source.canonicalFile
        if (Files.isSymbolicLink(source.toPath()) ||
            canonicalSource.parentFile != databaseDirectory ||
            canonicalSource != File(databaseDirectory, source.name) ||
            !canonicalSource.isFile ||
            canonicalSource.length() !in 1..MAX_DATABASE_BYTES
        ) {
            throw IOException("Validated restore source is missing, oversized, or outside the app database directory.")
        }

        val sourceSnapshot = DatabaseFileSet.fromDatabaseFile(canonicalSource).inspect()
        requireMainDatabaseOnly(sourceSnapshot, "Validated restore source")

        val stagedName = stagedDatabaseName(operationId)
        val destination = File(databaseDirectory, stagedName)
        val destinationSnapshot = DatabaseFileSet.inDirectory(databaseDirectory, stagedName).inspect()
        if (!destinationSnapshot.isSafe || !destinationSnapshot.isEmpty) {
            throw IOException("Operation-scoped restore destination already exists or is unsafe.")
        }

        val temporary = File(databaseDirectory, "$stagedName.tmp")
        if (Files.isSymbolicLink(temporary.toPath()) || temporary.exists()) {
            throw IOException("Operation-scoped restore temporary file already exists or is unsafe.")
        }

        var temporaryCreated = false
        var destinationReserved = false
        try {
            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.BEFORE_COPY)
            if (!temporary.createNewFile()) {
                throw IOException("Could not exclusively create the restore copy temporary file.")
            }
            temporaryCreated = true

            val copiedDigest = copyAndSync(canonicalSource, temporary)
            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_COPY_FSYNC)

            val sourceDigestAfterCopy = sha256(canonicalSource)
            val temporaryDigest = sha256(temporary)
            if (canonicalSource.length() !in 1..MAX_DATABASE_BYTES ||
                canonicalSource.length() != temporary.length() ||
                copiedDigest != sourceDigestAfterCopy ||
                copiedDigest != temporaryDigest
            ) {
                throw IOException("Restore staging copy changed during transfer or failed SHA-256 verification.")
            }

            // Claim the destination with O_EXCL semantics before publication. This
            // fails without modifying any pre-existing file and serializes duplicate
            // operation IDs. The subsequent same-directory rename atomically replaces
            // only this reservation with the complete, already-fsynced candidate.
            if (!destination.createNewFile()) {
                throw IOException("Operation-scoped restore destination was claimed concurrently.")
            }
            destinationReserved = true
            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_DESTINATION_RESERVATION)
            try {
                Os.rename(temporary.absolutePath, destination.absolutePath)
            } catch (failure: Exception) {
                throw IOException("Could not atomically publish the operation-scoped restore database.", failure)
            }
            temporaryCreated = false
            destinationReserved = false
            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_ATOMIC_PUBLICATION)
            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_TEMPORARY_REMOVAL)

            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.BEFORE_DIRECTORY_FSYNC)
            syncDirectory(databaseDirectory)
            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_DIRECTORY_FSYNC)

            val publishedSnapshot = DatabaseFileSet.inDirectory(databaseDirectory, stagedName).inspect()
            requireMainDatabaseOnly(publishedSnapshot, "Published restore candidate")

            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.BEFORE_REOPEN)
            validatePublishedDatabase(stagedName)
            faultInjector.onCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_VALIDATION)

            val finalSnapshot = DatabaseFileSet.inDirectory(databaseDirectory, stagedName).inspect()
            requireMainDatabaseOnly(finalSnapshot, "Validated restore candidate")

            StagedRestoreDatabase(operationId, destination, validated.metadata)
        } catch (failure: Throwable) {
            if (temporaryCreated) {
                try {
                    if (temporary.exists() && !temporary.delete()) {
                        throw IOException("Could not clean the owned temporary restore copy.")
                    }
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
            }
            if (destinationReserved) {
                try {
                    if (destination.exists() && !destination.delete()) {
                        throw IOException("Could not remove the owned unpublished restore reservation.")
                    }
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
            }
            // Once published, keep the operation-scoped candidate on every later error.
            // The caller must reconcile its inventory rather than guessing whether the
            // directory fsync or validation boundary completed.
            throw failure
        }
    }

    private suspend fun validatePublishedDatabase(databaseName: String) {
        val database = MedCabineDatabaseFactory.create(appContext, databaseName)
        try {
            database.useReaderConnection { reader ->
                reader.usePrepared("PRAGMA integrity_check") { statement ->
                    check(statement.step()) { "Staged restore integrity check returned no result." }
                    val result = statement.getText(0)
                    check(result == "ok") { "Staged restore database failed integrity_check: $result" }
                }
                reader.usePrepared("PRAGMA foreign_key_check") { statement ->
                    check(!statement.step()) { "Staged restore database contains a foreign-key violation." }
                }
                reader.usePrepared("PRAGMA user_version") { statement ->
                    check(statement.step()) { "Staged restore database has no schema version." }
                    val actualVersion = statement.getLong(0).toInt()
                    check(actualVersion == BackupRestoreValidator.CURRENT_SCHEMA_VERSION) {
                        "Staged restore database is not at the current Room schema."
                    }
                }
            }
            // Opening the candidate through Room can create WAL/SHM files even when
            // validation is read-only. Checkpoint while the connection is alive, then
            // close Room and remove only its now-closed sidecars before the final audit.
            database.useWriterConnection { writer ->
                writer.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { statement ->
                    check(statement.step()) {
                        "Staged restore WAL checkpoint returned no result."
                    }
                    check(statement.getLong(0) == 0L) {
                        "Staged restore WAL checkpoint remained busy."
                    }
                }
            }
        } finally {
            database.close()
        }
        removeClosedStagerSidecars(appContext.getDatabasePath(databaseName))
    }

    private fun removeClosedStagerSidecars(databaseFile: File) {
        for (suffix in listOf("-wal", "-shm", "-journal", ".lck")) {
            val sidecar = File(databaseFile.absolutePath + suffix)
            if (!sidecar.exists()) continue
            if (!sidecar.isFile || Files.isSymbolicLink(sidecar.toPath())) {
                throw IOException("Staged restore sidecar is not a regular file: ${sidecar.name}")
            }
            if (!sidecar.delete()) {
                throw IOException("Could not remove closed staged restore sidecar: ${sidecar.name}")
            }
        }
    }

    private fun syncDirectory(directory: File) {
        try {
            if (directorySync != null) {
                directorySync.invoke(directory)
                return
            }
            val descriptor = Os.open(directory.canonicalPath, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        } catch (failure: Exception) {
            if (failure is IOException) throw failure
            throw IOException("Could not fsync the restore staging directory.", failure)
        }
    }

    private fun copyAndSync(source: File, destination: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(source).use { input ->
            FileOutputStream(destination, false).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                }
                output.flush()
                output.fd.sync()
            }
        }
        return digest.digest().toHex()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex()
    }

    private fun requireMainDatabaseOnly(snapshot: DatabaseFileSet.Snapshot, label: String) {
        if (!snapshot.isSafe) throw IOException("$label contains an unsafe file-system entry.")
        val main = snapshot.entries.single { it.member == DatabaseFileSet.Member.DATABASE }
        if (main.presence != DatabaseFileSet.Presence.REGULAR_FILE ||
            snapshot.entries.any {
                it.member != DatabaseFileSet.Member.DATABASE &&
                    it.presence != DatabaseFileSet.Presence.ABSENT
            }
        ) {
            throw IOException("$label must contain only its main database file; SQLite sidecars are not accepted.")
        }
    }

    private fun requireCanonicalUuid(value: String) {
        val parsed = try {
            UUID.fromString(value)
        } catch (failure: IllegalArgumentException) {
            throw IllegalArgumentException("Restore operation ID must be a UUID.", failure)
        }
        require(parsed.toString() == value) { "Restore operation ID must use canonical lowercase UUID form." }
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { byte -> "%02x".format(byte) }

    companion object {
        const val MAX_DATABASE_BYTES = 512L * 1024L * 1024L

        fun stagedDatabaseName(operationId: String): String =
            "med-cabine-restore-$operationId.db"
    }
}
