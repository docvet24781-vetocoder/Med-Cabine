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
 * Creates a consistent SQLite snapshot through the live Room database's single writer
 * connection. Room writes wait while VACUUM INTO runs; no second driver is opened against
 * the live database.
 *
 * This component only creates and validates a temporary database file. Archive creation,
 * SAF interaction and restore are separate responsibilities.
 */
class RoomOwnedSqliteSnapshotter(
    private val database: MedCabineDatabase,
    context: Context
) {
    private val appContext = context.applicationContext

    /** Test-only suspension point while the snapshot still owns Room's writer connection. */
    internal var beforeWriterConnectionForTest: suspend () -> Unit = {}
    internal var afterVacuumIntoForTest: suspend (File) -> Unit = {}
    /** Test-only suspension point after VACUUM INTO and after releasing Room's writer lease. */
    internal var afterWriterConnectionForTest: suspend (File) -> Unit = {}

    suspend fun createSnapshot(): TemporaryDatabaseSnapshot = withContext(Dispatchers.IO) {
        val databaseName = "med-cabine-snapshot-${UUID.randomUUID()}.db"
        val destination = appContext.getDatabasePath(databaseName)
        val parent = destination.parentFile
            ?: throw IOException("Snapshot database directory is unavailable.")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Could not create the snapshot database directory.")
        }
        check(!destination.exists()) { "Snapshot destination already exists." }

        try {
            beforeWriterConnectionForTest()
            database.useWriterConnection { writer ->
                check(!writer.inTransaction()) {
                    "A snapshot cannot start inside an existing Room transaction."
                }
                writer.usePrepared("VACUUM INTO ?") { statement ->
                    statement.bindText(1, destination.absolutePath)
                    check(!statement.step()) {
                        "VACUUM INTO unexpectedly returned a result row."
                    }
                }
                // This hook intentionally remains inside the writer lease: concurrency tests
                // use it to prove that later Room writes cannot cross the snapshot boundary.
                afterVacuumIntoForTest(destination)
            }
            // Cancellation tests pause only after Room has returned the writer lease. This
            // models cancellation between snapshot creation and validation without making
            // database.close() wait on a deliberately suspended writer-connection callback.
            afterWriterConnectionForTest(destination)

            check(destination.isFile && destination.length() > 0L) {
                "SQLite did not produce a non-empty snapshot file."
            }

            val validationDatabase = MedCabineDatabaseFactory.create(appContext, databaseName)
            try {
                validationDatabase.useReaderConnection { reader ->
                    reader.usePrepared("PRAGMA integrity_check") { statement ->
                        check(statement.step()) { "Snapshot integrity check returned no result." }
                        val result = statement.getText(0)
                        check(result == "ok") { "Snapshot failed SQLite integrity_check: $result" }
                    }
                    reader.usePrepared("PRAGMA foreign_key_check") { statement ->
                        check(!statement.step()) { "Snapshot contains a foreign-key violation." }
                    }
                }
            } finally {
                validationDatabase.close()
            }

            TemporaryDatabaseSnapshot(destination, appContext, databaseName)
        } catch (failure: Throwable) {
            try {
                deleteTemporaryDatabase(appContext, destination, databaseName)
            } catch (cleanupFailure: Throwable) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
    }
}

/**
 * Owns a temporary, validated snapshot file. Close it after the archive has been written
 * so the sensitive database copy and any SQLite sidecar files are removed.
 */
class TemporaryDatabaseSnapshot internal constructor(
    val file: File,
    private val context: Context,
    private val databaseName: String
) : Closeable {
    override fun close() {
        deleteTemporaryDatabase(context, file, databaseName)
    }
}

private fun deleteTemporaryDatabase(context: Context, file: File, databaseName: String) {
    context.deleteDatabase(databaseName)

    val sidecars = listOf("-wal", "-shm", "-journal", ".lck")
        .map { suffix -> File(file.absolutePath + suffix) }
    for (sidecar in sidecars) {
        if (sidecar.exists() && !sidecar.delete()) {
            throw IOException("Could not delete temporary snapshot sidecar: ${sidecar.name}")
        }
    }

    if (file.exists() && !file.delete()) {
        throw IOException("Could not delete temporary snapshot database: ${file.name}")
    }
}
