package com.medcabine.app.data.backup

import android.content.Context
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Performs a non-destructive restore preflight on a private copy of an extracted backup.
 *
 * Room opens the copy with the production BundledSQLiteDriver and registered migrations.
 * The live application database is never opened, closed, or modified by this component.
 * The returned file is suitable for a later, separately implemented replacement protocol.
 */
class BackupRestoreValidator(
    context: Context,
    private val supportedSchemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    private val appContext = context.applicationContext

    init {
        require(supportedSchemaVersion == CURRENT_SCHEMA_VERSION) {
            "The validator must target the application's current Room schema."
        }
    }

    suspend fun validate(backup: ValidatedBackup): ValidatedRestoreDatabase =
        withContext(Dispatchers.IO) {
            require(backup.databaseFile.isFile && backup.databaseFile.length() > 0L) {
                "The extracted backup database is missing or empty."
            }
            require(backup.metadata.formatVersion == BackupArchiveCodec.CURRENT_FORMAT_VERSION) {
                "The backup archive format version is not supported."
            }
            require(backup.metadata.schemaVersion in 1..supportedSchemaVersion) {
                "The backup schema version is not supported."
            }
            require(backup.metadata.appVersion.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$"))) {
                "The backup application version metadata is invalid."
            }
            require(backup.metadata.createdAtEpochMillis > 0L) {
                "The backup creation timestamp is invalid."
            }
            require(backup.metadata.databaseSha256.matches(Regex("^[a-f0-9]{64}$"))) {
                "The backup database checksum metadata is invalid."
            }
            val actualDigest = backup.databaseFile.sha256Digest()
            require(actualDigest == backup.metadata.databaseSha256) {
                "The extracted backup database no longer matches its validated checksum."
            }

            val databaseName = "med-cabine-restore-preflight-${UUID.randomUUID()}.db"
            val stagedFile = appContext.getDatabasePath(databaseName)
            val parent = stagedFile.parentFile
                ?: throw IOException("Restore staging database directory is unavailable.")
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Could not create the restore staging database directory.")
            }

            try {
                // Verify the exact private copy that Room will open. This second digest
                // closes the time-of-check/time-of-use gap if the extracted source changes
                // between its initial checksum and the staging copy.
                copyAndVerifyStagingDatabase(
                    source = backup.databaseFile,
                    destination = stagedFile,
                    expectedSha256 = backup.metadata.databaseSha256
                )
                val stagedDatabase = MedCabineDatabaseFactory.create(appContext, databaseName)
                try {
                    stagedDatabase.useReaderConnection { reader ->
                        reader.usePrepared("PRAGMA integrity_check") { statement ->
                            check(statement.step()) {
                                "Restore staging integrity check returned no result."
                            }
                            val result = statement.getText(0)
                            check(result == "ok") {
                                "Restore staging database failed integrity_check: $result"
                            }
                        }
                        reader.usePrepared("PRAGMA foreign_key_check") { statement ->
                            check(!statement.step()) {
                                "Restore staging database contains a foreign-key violation."
                            }
                        }
                        reader.usePrepared("PRAGMA user_version") { statement ->
                            check(statement.step()) {
                                "Restore staging database has no schema version."
                            }
                            val actualVersion = statement.getLong(0).toInt()
                            check(actualVersion == CURRENT_SCHEMA_VERSION) {
                                "Restore staging database did not reach the current schema."
                            }
                        }
                    }

                    // Room may leave empty WAL/SHM files after closing a database. A
                    // successful TRUNCATE checkpoint makes the main file self-contained
                    // before those closed-connection sidecars are removed.
                    stagedDatabase.useWriterConnection { writer ->
                        writer.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { statement ->
                            check(statement.step()) {
                                "Restore staging WAL checkpoint returned no result."
                            }
                            check(statement.getLong(0) == 0L) {
                                "Restore staging WAL checkpoint remained busy."
                            }
                        }
                    }
                } finally {
                    stagedDatabase.close()
                }
                removeClosedRestoreSidecars(stagedFile)

                ValidatedRestoreDatabase(
                    file = stagedFile,
                    metadata = backup.metadata,
                    context = appContext,
                    databaseName = databaseName
                )
            } catch (failure: Throwable) {
                try {
                    deleteRestoreDatabase(appContext, stagedFile, databaseName)
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
                throw failure
            }
        }

    companion object {
        const val CURRENT_SCHEMA_VERSION = MedCabineDatabase.SCHEMA_VERSION
    }
}

/**
 * Owns the migrated and validated staging copy. Closing it deletes the database and
 * SQLite sidecars. It does not affect the extracted archive or the live database.
 */
class ValidatedRestoreDatabase internal constructor(
    val file: File,
    val metadata: BackupMetadata,
    private val context: Context,
    private val databaseName: String
) : Closeable {
    override fun close() {
        deleteRestoreDatabase(context, file, databaseName)
    }
}

private fun removeClosedRestoreSidecars(file: File) {
    for (suffix in listOf("-wal", "-shm", "-journal", ".lck")) {
        val sidecar = File(file.absolutePath + suffix)
        if (!sidecar.exists()) continue
        if (!sidecar.isFile || java.nio.file.Files.isSymbolicLink(sidecar.toPath())) {
            throw IOException("Restore staging sidecar is not a regular file: ${sidecar.name}")
        }
        if (!sidecar.delete()) {
            throw IOException("Could not remove closed restore staging sidecar: ${sidecar.name}")
        }
    }
}

private fun deleteRestoreDatabase(context: Context, file: File, databaseName: String) {
    context.deleteDatabase(databaseName)
    for (suffix in listOf("-wal", "-shm", "-journal", ".lck")) {
        val sidecar = File(file.absolutePath + suffix)
        if (sidecar.exists() && !sidecar.delete()) {
            throw IOException("Could not delete restore staging sidecar: ${sidecar.name}")
        }
    }
    if (file.exists() && !file.delete()) {
        throw IOException("Could not delete restore staging database: ${file.name}")
    }
}



/** Copies the archive database and verifies the exact bytes that will be opened by Room. */
internal fun copyAndVerifyStagingDatabase(
    source: File,
    destination: File,
    expectedSha256: String,
    copy: (File, File) -> Unit = { from, to -> from.copyTo(to, overwrite = true) }
) {
    // Atomically claim a new destination. Never delete a path that was already
    // present or that this operation failed to create.
    if (!destination.createNewFile()) {
        throw java.nio.file.FileAlreadyExistsException(destination.absolutePath)
    }
    try {
        copy(source, destination)
        require(destination.isFile && destination.sha256Digest() == expectedSha256) {
            "The private staging copy no longer matches the validated backup checksum."
        }
    } catch (failure: Throwable) {
        if (destination.exists() && !destination.delete()) {
            failure.addSuppressed(IOException("Could not remove checksum-mismatched staging copy."))
        }
        throw failure
    }
}

/** Streams the checksum calculation so large backups do not require a full heap copy. */
private fun File.sha256Digest(): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
