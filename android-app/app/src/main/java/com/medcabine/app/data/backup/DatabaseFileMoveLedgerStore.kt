package com.medcabine.app.data.backup

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/** Durable persistence contract used by the move executor. */
internal interface DatabaseFileMoveLedgerPersistence {
    @Throws(IOException::class)
    fun read(): DatabaseFileMoveLedger?

    @Throws(IOException::class)
    fun write(ledger: DatabaseFileMoveLedger)
}

/**
 * Operation-bound, checksummed ledger storage. The journal is never deleted here.
 * A failed write has an uncertain outcome; callers must reread before proceeding.
 */
internal class DatabaseFileMoveLedgerStore(
    directory: File,
    operationId: String,
    private val faultInjector: DatabaseFileMoveLedgerStoreFaultInjector =
        DatabaseFileMoveLedgerStoreFaultInjector.NONE,
    directorySync: (() -> Unit)? = null
) : DatabaseFileMoveLedgerPersistence {
    private val directory = directory.absoluteFile
    private val operationId = operationId.also {
        require(runCatching { UUID.fromString(it) }.isSuccess) { "Operation ID must be a UUID." }
    }
    private val ledgerFile = File(this.directory, fileName(this.operationId))
    private val temporaryFile = File(this.directory, temporaryFileName(this.operationId))
    private val directorySyncAction: () -> Unit = directorySync ?: { syncDirectoryOnAndroid() }

    init {
        require(this.directory.isDirectory) { "Move ledger directory must already exist." }
        if (java.nio.file.Files.isSymbolicLink(this.directory.toPath())) {
            throw IllegalArgumentException("Move ledger directory must not be a symbolic link.")
        }
    }

    override fun read(): DatabaseFileMoveLedger? = synchronized(PROCESS_LOCK) {
        ensureSafeFiles()
        if (!ledgerFile.exists()) return@synchronized null
        if (!ledgerFile.isFile || ledgerFile.length() !in 1..DatabaseFileMoveLedgerCodec.MAX_BYTES.toLong()) {
            throw IOException("Move ledger is not a regular bounded file.")
        }
        val ledger = DatabaseFileMoveLedgerCodec.decode(ledgerFile.readBytes())
        requireOperation(ledger)
        ledger
    }

    override fun write(ledger: DatabaseFileMoveLedger) {
        requireOperation(ledger)
        val payload = DatabaseFileMoveLedgerCodec.encode(ledger)
        synchronized(PROCESS_LOCK) {
            ensureSafeFiles()
            var directorySyncCompleted = false
            try {
                faultInjector.onCheckpoint(DatabaseFileMoveLedgerStoreCheckpoint.BEFORE_TEMPORARY_WRITE)
                FileOutputStream(temporaryFile, false).use { output ->
                    output.write(payload)
                    output.flush()
                    output.fd.sync()
                }
                faultInjector.onCheckpoint(DatabaseFileMoveLedgerStoreCheckpoint.AFTER_TEMPORARY_FILE_FSYNC)
                Os.rename(temporaryFile.absolutePath, ledgerFile.absolutePath)
                faultInjector.onCheckpoint(DatabaseFileMoveLedgerStoreCheckpoint.AFTER_ATOMIC_RENAME)
                directorySyncAction()
                directorySyncCompleted = true
                faultInjector.onCheckpoint(DatabaseFileMoveLedgerStoreCheckpoint.AFTER_DIRECTORY_FSYNC)
            } catch (failure: Exception) {
                throw DurablePersistenceWriteException(
                    "Could not confirm durable database move-ledger persistence.",
                    durabilityConfirmed = directorySyncCompleted,
                    cause = failure
                )
            }
        }
    }

    private fun requireOperation(ledger: DatabaseFileMoveLedger) {
        if (ledger.operationId != operationId) {
            throw IOException("Move ledger belongs to a different restore operation.")
        }
    }

    private fun ensureSafeFiles() {
        if (!directory.isDirectory || java.nio.file.Files.isSymbolicLink(directory.toPath())) {
            throw IOException("Move ledger directory is missing or unsafe.")
        }
        val canonicalDirectory = directory.canonicalFile
        for (file in listOf(ledgerFile, temporaryFile)) {
            if (file.canonicalFile.parentFile != canonicalDirectory ||
                file.canonicalFile != File(canonicalDirectory, file.name) ||
                java.nio.file.Files.isSymbolicLink(file.toPath()) ||
                (file.exists() && !file.isFile)
            ) throw IOException("Move ledger path is unsafe.")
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
        private val PROCESS_LOCK = Any()
        fun fileName(operationId: String) = "database-move-$operationId.ledger"
        fun temporaryFileName(operationId: String) = "database-move-$operationId.ledger.tmp"
    }
}

internal enum class DatabaseFileMoveLedgerStoreCheckpoint {
    BEFORE_TEMPORARY_WRITE,
    AFTER_TEMPORARY_FILE_FSYNC,
    AFTER_ATOMIC_RENAME,
    AFTER_DIRECTORY_FSYNC
}

internal fun interface DatabaseFileMoveLedgerStoreFaultInjector {
    fun onCheckpoint(checkpoint: DatabaseFileMoveLedgerStoreCheckpoint)

    companion object {
        val NONE = DatabaseFileMoveLedgerStoreFaultInjector { }
    }
}
