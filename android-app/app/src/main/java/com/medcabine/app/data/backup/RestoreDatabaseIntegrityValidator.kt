package com.medcabine.app.data.backup

import android.content.Context
import androidx.room.useReaderConnection
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Opens a selected database in an isolated Room instance and proves its SQLite and
 * application-schema integrity. The caller must ensure no other Room session is open
 * against the same file while this validation is running.
 */
internal object RestoreDatabaseIntegrityValidator {
    suspend fun validate(
        context: Context,
        databaseDirectory: File,
        databaseName: String
    ) {
        val directory = databaseDirectory.canonicalFile
        val databaseFile = File(directory, databaseName)
        if (!directory.isDirectory ||
            Files.isSymbolicLink(directory.toPath()) ||
            databaseFile.canonicalFile.parentFile != directory ||
            Files.isSymbolicLink(databaseFile.toPath()) ||
            !databaseFile.isFile ||
            databaseFile.length() !in 1..ValidatedRestoreDatabaseStager.MAX_DATABASE_BYTES
        ) {
            throw IOException("Database candidate is missing, unsafe, or outside the supported size.")
        }

        val database = MedCabineDatabaseFactory.create(context.applicationContext, databaseName)
        try {
            database.useReaderConnection { reader ->
                reader.usePrepared("PRAGMA integrity_check") { statement ->
                    check(statement.step()) { "Restore candidate integrity check returned no result." }
                    check(statement.getText(0) == "ok") { "Restore candidate failed integrity_check." }
                }
                reader.usePrepared("PRAGMA foreign_key_check") { statement ->
                    check(!statement.step()) { "Restore candidate contains a foreign-key violation." }
                }
                reader.usePrepared("PRAGMA user_version") { statement ->
                    check(statement.step()) { "Restore candidate has no schema version." }
                    check(statement.getLong(0).toInt() == BackupRestoreValidator.CURRENT_SCHEMA_VERSION) {
                        "Restore candidate schema version is not current."
                    }
                }
            }
        } finally {
            database.close()
        }
    }
}
