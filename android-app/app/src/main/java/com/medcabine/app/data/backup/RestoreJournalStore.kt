package com.medcabine.app.data.backup

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Persists restore intent in the app-private filesystem.
 *
 * The journal is written to a same-directory temporary file, fsynced, atomically renamed
 * over the previous journal, then the containing directory is fsynced. A successful return
 * means both file contents and the rename have been requested durable by the OS.
 *
 * If an exception occurs after rename, the caller must treat the outcome as uncertain and
 * re-read the journal before making any recovery decision. This class never moves or opens
 * the live database and deliberately does not delete the journal.
 */
internal enum class RestoreJournalWriteCheckpoint {
    BEFORE_TEMPORARY_WRITE,
    AFTER_TEMPORARY_FILE_FSYNC,
    AFTER_ATOMIC_RENAME,
    AFTER_DIRECTORY_FSYNC
}

internal fun interface RestoreJournalFaultInjector {
    fun onCheckpoint(checkpoint: RestoreJournalWriteCheckpoint)

    companion object {
        val NONE = RestoreJournalFaultInjector { }
    }
}

interface RestoreJournalPersistence {
    @Throws(IOException::class)
    fun read(): RestoreJournalRecord?

    @Throws(IOException::class)
    fun write(record: RestoreJournalRecord)

    /** Remove only the exact, independently validated terminal transaction record. */
    @Throws(IOException::class)
    fun clearTerminal(record: RestoreJournalRecord)
}

class RestoreJournalStore internal constructor(
    directory: File,
    private val faultInjector: RestoreJournalFaultInjector = RestoreJournalFaultInjector.NONE,
    private val directorySyncAction: (() -> Unit)? = null
) : RestoreJournalPersistence {
    private val directory = directory.absoluteFile
    private val journalFile = File(this.directory, JOURNAL_FILE_NAME)
    private val temporaryFile = File(this.directory, TEMPORARY_FILE_NAME)

    init {
        require(this.directory.path.isNotBlank()) { "Restore journal directory is required." }
    }

    @Throws(IOException::class)
    override fun write(record: RestoreJournalRecord) {
        val body = record.encode().toByteArray(StandardCharsets.UTF_8)
        val checksum = sha256(body)
        val payload = body + "sha256=$checksum\n".toByteArray(StandardCharsets.UTF_8)
        check(payload.size <= MAX_JOURNAL_BYTES) { "Restore journal exceeds the supported size." }

        synchronized(PROCESS_LOCK) {
            ensurePrivateDirectory()
            requireSafeChild(journalFile)
            requireSafeChild(temporaryFile)

            var directorySyncCompleted = false
            try {
                faultInjector.onCheckpoint(RestoreJournalWriteCheckpoint.BEFORE_TEMPORARY_WRITE)
                FileOutputStream(temporaryFile, false).use { output ->
                    output.write(payload)
                    output.flush()
                    output.fd.sync()
                }
                faultInjector.onCheckpoint(RestoreJournalWriteCheckpoint.AFTER_TEMPORARY_FILE_FSYNC)
                Os.rename(temporaryFile.absolutePath, journalFile.absolutePath)
                faultInjector.onCheckpoint(RestoreJournalWriteCheckpoint.AFTER_ATOMIC_RENAME)
                syncDirectory()
                directorySyncCompleted = true
                faultInjector.onCheckpoint(RestoreJournalWriteCheckpoint.AFTER_DIRECTORY_FSYNC)
            } catch (failure: Exception) {
                throw DurablePersistenceWriteException(
                    "Could not confirm durable restore-journal persistence.",
                    durabilityConfirmed = directorySyncCompleted,
                    cause = failure
                )
            }
        }
    }

    override fun clearTerminal(record: RestoreJournalRecord) = synchronized(PROCESS_LOCK) {
        val current = read()
            ?: throw IOException("Restore journal disappeared before terminal retirement.")
        if (current != record || current.phase !in setOf(
                RestoreJournalPhase.COMMITTED,
                RestoreJournalPhase.ROLLED_BACK
            )
        ) {
            throw IOException("Only the exact durable terminal restore journal can be retired.")
        }
        try {
            if (!journalFile.delete()) {
                throw IOException("Could not remove the terminal restore journal.")
            }
            syncDirectory()
        } catch (failure: Exception) {
            throw DurablePersistenceWriteException(
                "Could not confirm durable terminal restore-journal retirement.",
                durabilityConfirmed = false,
                cause = failure
            )
        }
    }

    /**
     * Returns null only when no committed journal exists. A malformed journal is an error;
     * callers must fail closed rather than silently treating corruption as no restore.
     */
    @Throws(IOException::class, IllegalArgumentException::class)
    override fun read(): RestoreJournalRecord? = synchronized(PROCESS_LOCK) {
        ensurePrivateDirectory()
        requireSafeChild(journalFile)
        if (!journalFile.exists()) return@synchronized null
        if (!journalFile.isFile || journalFile.length() !in 1..MAX_JOURNAL_BYTES.toLong()) {
            throw IOException("Restore journal is not a regular, bounded file.")
        }

        val bytes = journalFile.readBytes()
        val decoded = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (failure: Exception) {
            throw IOException("Restore journal is not valid UTF-8.", failure)
        }
        val checksumMarker = "\nsha256="
        val markerIndex = decoded.lastIndexOf(checksumMarker)
        if (markerIndex < 0 || !decoded.endsWith("\n")) {
            throw IOException("Restore journal checksum is missing.")
        }
        val body = decoded.substring(0, markerIndex + 1)
        val checksum = decoded.substring(markerIndex + checksumMarker.length).removeSuffix("\n")
        if (!CHECKSUM_PATTERN.matches(checksum) ||
            !constantTimeEquals(checksum, sha256(body.toByteArray(StandardCharsets.UTF_8)))
        ) {
            throw IOException("Restore journal checksum does not match.")
        }
        RestoreJournalRecord.decode(body)
    }

    private fun ensurePrivateDirectory() {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create the restore journal directory.")
        }
        if (!directory.isDirectory) {
            throw IOException("Restore journal path is not a directory.")
        }
    }

    private fun requireSafeChild(file: File) {
        val canonicalDirectory = directory.canonicalFile
        val canonicalFile = file.canonicalFile
        if (canonicalFile.parentFile != canonicalDirectory || canonicalFile != File(canonicalDirectory, file.name)) {
            throw IOException("Restore journal path escaped its private directory.")
        }
        if (file.exists() && !file.isFile) {
            throw IOException("Restore journal path is not a regular file.")
        }
    }

    private fun syncDirectory() {
        if (directorySyncAction != null) {
            directorySyncAction.invoke()
            return
        }
        val descriptor = Os.open(
            directory.canonicalPath,
            OsConstants.O_RDONLY,
            0
        )
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    companion object {
        private val CHECKSUM_PATTERN = Regex("^[0-9a-f]{64}$")

        private fun sha256(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { byte -> "%02x".format(byte) }

        private fun constantTimeEquals(left: String, right: String): Boolean {
            if (left.length != right.length) return false
            var difference = 0
            for (index in left.indices) difference = difference or (left[index].code xor right[index].code)
            return difference == 0
        }

        const val JOURNAL_FILE_NAME = "restore.journal"
        const val TEMPORARY_FILE_NAME = "restore.journal.tmp"
        const val MAX_JOURNAL_BYTES = 8 * 1024
        private val PROCESS_LOCK = Any()
    }
}
