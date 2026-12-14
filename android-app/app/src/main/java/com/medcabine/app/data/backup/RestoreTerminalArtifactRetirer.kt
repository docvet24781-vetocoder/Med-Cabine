package com.medcabine.app.data.backup

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Retires only the previous terminal transaction's private artifacts, and only after
 * its live database has been independently validated by the coordinator.
 *
 * The journal is deliberately cleared separately and last. If the process stops while
 * these files are being removed, the old terminal journal remains available to startup
 * recovery and the live database is never modified.
 */
internal class RestoreTerminalArtifactRetirer(
    directory: File,
    private val directorySync: (() -> Unit)? = null
) {
    private val directory = directory.absoluteFile

    fun retire(record: RestoreJournalRecord) {
        if (record.phase !in setOf(RestoreJournalPhase.COMMITTED, RestoreJournalPhase.ROLLED_BACK)) {
            throw IOException("Only terminal restore artifacts can be retired.")
        }
        val root = directory.canonicalFile
        if (!root.isDirectory || Files.isSymbolicLink(directory.toPath())) {
            throw IOException("Restore artifact directory is missing or unsafe.")
        }

        val ledgerIds = setOf(
            record.originalMoveOperationId,
            record.installMoveOperationId,
            record.failedInstallMoveOperationId,
            record.rollbackMoveOperationId
        )
        val expectedLedgers = ledgerIds.map(DatabaseFileMoveLedgerStore::fileName).toSet()
        val expectedLedgerTemporaries = ledgerIds.map(DatabaseFileMoveLedgerStore::temporaryFileName).toSet()

        if (File(root, RestoreJournalStore.TEMPORARY_FILE_NAME).exists()) {
            throw IOException("An incomplete restore journal prevents terminal artifact retirement.")
        }

        val live = inspectDatabaseSet(ScopedDatabaseFileOperations.LIVE_DATABASE_NAME, root)
        if (live.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.presence !=
            DatabaseFileSet.Presence.REGULAR_FILE
        ) {
            throw IOException("The live database is missing; terminal artifacts cannot be retired.")
        }
        val staged = inspectDatabaseSet(record.stagedDatabaseName, root)
        val rollback = inspectDatabaseSet(record.rollbackDatabaseName, root)
        if (record.phase == RestoreJournalPhase.COMMITTED && !staged.isEmpty) {
            throw IOException("A committed restore still has staged candidate files; preserve all artifacts.")
        }
        if (record.phase == RestoreJournalPhase.ROLLED_BACK && !rollback.isEmpty) {
            throw IOException("A rolled-back restore still has rollback files; preserve all artifacts.")
        }

        for (file in root.listFiles().orEmpty()) {
            if (file.name.startsWith(STAGED_PREFIX) && !belongsTo(file.name, record.stagedDatabaseName)) {
                throw IOException("An unrelated staged restore candidate prevents retirement.")
            }
            if (file.name.startsWith(ROLLBACK_PREFIX) && !belongsTo(file.name, record.rollbackDatabaseName)) {
                throw IOException("An unrelated rollback candidate prevents retirement.")
            }
            if (file.name.startsWith(LEDGER_PREFIX) && file.name !in expectedLedgers) {
                throw IOException("An unrelated or incomplete move ledger prevents retirement.")
            }
            if (file.name in expectedLedgerTemporaries) {
                throw IOException("An incomplete terminal move-ledger write prevents retirement.")
            }
        }

        deleteDatabaseSet(record.stagedDatabaseName, root)
        deleteDatabaseSet(record.rollbackDatabaseName, root)
        for (name in expectedLedgers) {
            deleteRegularChild(File(root, name), root)
        }
        syncDirectory(root)
    }

    private fun inspectDatabaseSet(databaseName: String, root: File): DatabaseFileSet.Snapshot {
        val snapshot = DatabaseFileSet.inDirectory(root, databaseName).inspect()
        if (!snapshot.isSafe) {
            throw IOException("Terminal database artifact set is unsafe: $databaseName")
        }
        if (!snapshot.isEmpty &&
            snapshot.entries.single { it.member == DatabaseFileSet.Member.DATABASE }.presence !=
                DatabaseFileSet.Presence.REGULAR_FILE
        ) {
            throw IOException("Terminal database sidecars exist without a main database: $databaseName")
        }
        return snapshot
    }

    private fun deleteDatabaseSet(databaseName: String, root: File) {
        val snapshot = inspectDatabaseSet(databaseName, root)
        for (entry in snapshot.entries) {
            if (entry.presence == DatabaseFileSet.Presence.ABSENT) continue
            if (entry.presence != DatabaseFileSet.Presence.REGULAR_FILE) {
                throw IOException("Terminal database artifact is not a regular file: $databaseName")
            }
            deleteRegularChild(File(root, databaseName + entry.member.suffix), root)
        }
    }

    private fun deleteRegularChild(file: File, root: File) {
        if (file.canonicalFile.parentFile != root || Files.isSymbolicLink(file.toPath())) {
            throw IOException("Terminal restore artifact path is unsafe: ${file.name}")
        }
        if (!file.exists()) return
        if (!file.isFile || !file.delete()) {
            throw IOException("Could not remove terminal restore artifact: ${file.name}")
        }
    }

    private fun belongsTo(fileName: String, databaseName: String): Boolean =
        fileName == databaseName || DatabaseFileSet.Member.entries.any {
            fileName == databaseName + it.suffix
        }

    private fun syncDirectory(root: File) {
        try {
            if (directorySync != null) {
                directorySync.invoke()
                return
            }
            val descriptor = Os.open(root.canonicalPath, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        } catch (failure: Exception) {
            if (failure is IOException) throw failure
            throw IOException("Could not fsync terminal restore artifact retirement.", failure)
        }
    }

    companion object {
        private const val STAGED_PREFIX = "med-cabine-restore-"
        private const val ROLLBACK_PREFIX = "med-cabine-rollback-"
        private const val LEDGER_PREFIX = "database-move-"
    }
}
