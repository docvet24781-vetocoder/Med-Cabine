package com.medcabine.app.data.backup

import androidx.sqlite.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.SQLiteDriver
import java.io.File
import java.io.FileInputStream

/**
 * Creates a standalone SQLite snapshot without copying the live database or its WAL files.
 *
 * The caller must invoke this on a dedicated IO thread and provide a unique destination
 * in an app-private staging directory that no other process or operation can modify.
 * The source database may remain open in Room. SQLite's VACUUM INTO reads a consistent
 * database snapshot and writes a compact, independent destination database.
 *
 * This class never replaces the source database and never changes Room's configured driver.
 */
class SqliteSnapshotter(
    private val driver: SQLiteDriver = BundledSQLiteDriver()
) {
    fun createSnapshot(sourceDatabase: File, destination: File): File {
        val source = sourceDatabase.canonicalFile
        val target = destination.canonicalFile

        require(source.isFile && source.length() > 0L) {
            "Source database is missing or empty."
        }
        require(source != target) {
            "Snapshot destination must differ from the source database."
        }
        require(target.parentFile?.isDirectory == true) {
            "Snapshot destination parent must already exist."
        }
        require(!target.exists()) {
            "Snapshot destination already exists."
        }

        try {
            driver.open(source.absolutePath).use { connection ->
                val escapedPath = target.absolutePath.replace("'", "''")
                connection.execSQL("VACUUM INTO '$escapedPath'")
            }

            check(target.isFile && target.length() > 0L) {
                "SQLite did not produce a non-empty snapshot."
            }
            verifySqliteHeader(target)
            verifyIntegrity(target)
            return target
        } catch (failure: Throwable) {
            // The caller reserves this unique path exclusively for this attempt.
            target.delete()
            throw failure
        }
    }

    private fun verifySqliteHeader(database: File) {
        val expected = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        val actual = ByteArray(expected.size)
        FileInputStream(database).use { input ->
            var offset = 0
            while (offset < actual.size) {
                val count = input.read(actual, offset, actual.size - offset)
                if (count < 0) break
                offset += count
            }
            check(offset == expected.size && actual.contentEquals(expected)) {
                "Snapshot is not a valid SQLite database file."
            }
        }
    }

    private fun verifyIntegrity(database: File) {
        driver.open(database.absolutePath).use { connection ->
            connection.prepare("PRAGMA integrity_check").use { statement ->
                check(statement.step()) {
                    "SQLite integrity_check returned no result."
                }
                val result = statement.getText(0)
                check(result == "ok") {
                    "SQLite integrity_check rejected the snapshot."
                }
                check(!statement.step()) {
                    "SQLite integrity_check reported additional integrity errors."
                }
            }

            connection.prepare("PRAGMA foreign_key_check").use { statement ->
                check(!statement.step()) {
                    "SQLite foreign_key_check found a relationship violation."
                }
            }
        }
    }
}
