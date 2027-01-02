package com.medcabine.app.data.backup

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Imports an existing SAF backup document into an isolated app-private staging directory.
 *
 * The selected source document is read-only and is never renamed or deleted. The input
 * stream is owned and closed by this importer. The returned [ImportedBackup] owns the
 * extracted archive and must remain open until restore preflight has copied/migrated it.
 */
class SafBackupImporter(
    private val documentStore: BackupInputDocumentStore,
    private val stagingRoot: File,
    private val supportedSchemaVersion: Int
) {
    init {
        require(supportedSchemaVersion > 0) { "Supported schema version must be positive." }
    }

    suspend fun importFromDocument(source: Uri): ImportedBackup =
        withContext(Dispatchers.IO) {
            val input = documentStore.openInputStream(source)
                ?: throw IOException("The selected backup document could not be opened.")

            var stagingDirectory: File? = null
            try {
                input.use { ownedInput ->
                    val configuredRoot = stagingRoot.absoluteFile
                    if (!configuredRoot.exists() && !configuredRoot.mkdirs()) {
                        throw IOException("Could not create the private backup staging directory.")
                    }
                    if (!configuredRoot.isDirectory) {
                        throw IOException("Backup staging path is not a directory.")
                    }

                    // Android may expose the same private directory through a canonical
                    // /data/user/... path and an absolute /data/data/... alias. Resolve
                    // that trusted app-private root instead of rejecting the alias.
                    val root = configuredRoot.canonicalFile
                    if (!root.isDirectory) {
                        throw IOException("Canonical backup staging path is not a directory.")
                    }

                    val operationDirectory = File(root, "backup-import-${UUID.randomUUID()}")
                    if (!operationDirectory.mkdir() ||
                        operationDirectory.canonicalFile.parentFile != root
                    ) {
                        if (operationDirectory.exists()) operationDirectory.deleteRecursively()
                        throw IOException("Could not allocate an isolated backup import directory.")
                    }
                    stagingDirectory = operationDirectory

                    val validated = BackupArchiveCodec.validateAndExtract(
                        source = ownedInput,
                        stagingDirectory = operationDirectory,
                        supportedSchemaVersion = supportedSchemaVersion
                    )
                    ImportedBackup(validated, operationDirectory)
                }
            } catch (failure: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) {
                    stagingDirectory?.let { directory ->
                        if (directory.exists() && !directory.deleteRecursively()) {
                            failure.addSuppressed(
                                IOException("Could not clean failed backup import staging directory.")
                            )
                        }
                    }
                }
                throw failure
            }
        }
}

/** Read-only SAF input boundary. Implementations must not delete or modify the source. */
fun interface BackupInputDocumentStore {
    fun openInputStream(uri: Uri): InputStream?
}

class ContentResolverBackupInputDocumentStore(
    private val contentResolver: ContentResolver
) : BackupInputDocumentStore {
    override fun openInputStream(uri: Uri): InputStream? =
        contentResolver.openInputStream(uri)
}

/** Owns the extracted archive until closed; closing never affects the original SAF file. */
class ImportedBackup internal constructor(
    val backup: ValidatedBackup,
    private val stagingDirectory: File
) : Closeable {
    /**
     * Multiple lifecycle owners may race to release the same imported backup.
     * Serialize cleanup so only one caller can delete its owned staging directory.
     */
    @Synchronized
    override fun close() {
        if (stagingDirectory.exists() && !stagingDirectory.deleteRecursively()) {
            throw IOException("Could not remove imported backup staging files.")
        }
    }
}
