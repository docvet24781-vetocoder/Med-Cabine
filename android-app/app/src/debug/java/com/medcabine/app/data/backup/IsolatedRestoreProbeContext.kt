package com.medcabine.app.data.backup

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files

/**
 * App-private, operation-scoped storage namespace for destructive restore instrumentation.
 *
 * Every production restore collaborator receives this context and therefore resolves
 * Room, staging, journals and move ledgers below one unique directory. The wrapper keeps
 * applicationContext pointed at itself so Room cannot escape to the real application DB.
 */
internal class IsolatedRestoreProbeContext(
    base: Context,
    operationId: String
) : ContextWrapper(base.applicationContext) {
    private val root = File(
        base.applicationContext.noBackupFilesDir,
        "restore-workflow-probe-$operationId"
    )

    override fun getApplicationContext(): Context = this

    override fun getDatabasePath(name: String): File {
        require(
            name.isNotBlank() && name != "." && name != ".." &&
                !name.contains('/') && !name.contains('\\')
        ) {
            "Database name must be a single path component."
        }
        val directory = File(root, "databases")
        check(directory.isDirectory || directory.mkdirs()) {
            "Could not create isolated restore probe database directory."
        }
        val canonicalDirectory = directory.canonicalFile
        val database = File(canonicalDirectory, name)
        check(database.canonicalFile.parentFile == canonicalDirectory && database.name == name) {
            "Database path escaped the operation-scoped test namespace."
        }
        check(!Files.isSymbolicLink(database.toPath())) {
            "Database path must not be a symbolic link."
        }
        return database
    }

    /**
     * ContextWrapper's inherited implementation delegates to the base application
     * context and would therefore open the credential-protected production database.
     * Redirect both SQLiteOpenHelper entry points explicitly to this operation namespace.
     */
    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?
    ): SQLiteDatabase = openIsolatedDatabase(name, mode, factory, null)

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?
    ): SQLiteDatabase = openIsolatedDatabase(name, mode, factory, errorHandler)

    private fun openIsolatedDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?
    ): SQLiteDatabase {
        val file = getDatabasePath(name).canonicalFile
        val expectedParent = File(root, "databases").canonicalFile
        check(file.parentFile == expectedParent && file.name == name) {
            "SQLite database path escaped the operation-scoped test namespace."
        }
        check(!Files.isSymbolicLink(file.toPath())) {
            "SQLite database path must not be a symbolic link."
        }
        check(mode == Context.MODE_PRIVATE) {
            "Operation-scoped SQLite probes require MODE_PRIVATE."
        }
        val database = if (errorHandler == null) {
            SQLiteDatabase.openOrCreateDatabase(file, factory)
        } else {
            SQLiteDatabase.openOrCreateDatabase(file.absolutePath, factory, errorHandler)
        }
        // Keep the probe database private to the application UID. These tests never
        // request world-readable or world-writable storage.
        file.setReadable(true, true)
        file.setWritable(true, true)
        return database
    }

    override fun databaseList(): Array<String> =
        File(root, "databases").listFiles().orEmpty()
            .filter { it.isFile && !it.name.endsWith("-wal") && !it.name.endsWith("-shm") }
            .map { it.name }
            .toTypedArray()

    override fun getNoBackupFilesDir(): File {
        val directory = File(root, "no-backup")
        check(directory.isDirectory || directory.mkdirs()) {
            "Could not create isolated restore probe no-backup directory."
        }
        return directory
    }

    override fun getCacheDir(): File {
        val directory = File(root, "cache")
        check(directory.isDirectory || directory.mkdirs()) {
            "Could not create isolated restore probe cache directory."
        }
        return directory
    }

    override fun getFilesDir(): File {
        val directory = File(root, "files")
        check(directory.isDirectory || directory.mkdirs()) {
            "Could not create isolated restore probe files directory."
        }
        return directory
    }

    override fun deleteDatabase(name: String): Boolean {
        val file = getDatabasePath(name)
        var success = true
        for (suffix in listOf("", "-wal", "-shm", "-journal", ".lck")) {
            val candidate = File(file.absolutePath + suffix)
            if (candidate.exists() && !candidate.delete()) success = false
        }
        return success
    }

    fun databaseDirectory(): File = getDatabasePath("directory-probe.db").parentFile!!.canonicalFile

    fun rootDirectory(): File = root.canonicalFile
}
