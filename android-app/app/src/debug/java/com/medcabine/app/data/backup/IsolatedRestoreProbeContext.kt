package com.medcabine.app.data.backup

import android.content.Context
import android.content.ContextWrapper
import java.io.File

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
        require(name.isNotBlank() && !name.contains('/') && !name.contains('\\')) {
            "Database name must be a single path component."
        }
        val directory = File(root, "databases")
        check(directory.isDirectory || directory.mkdirs()) {
            "Could not create isolated restore probe database directory."
        }
        return File(directory, name)
    }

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
