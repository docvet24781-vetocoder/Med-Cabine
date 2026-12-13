package com.medcabine.app.data.backup

import android.content.ContentResolver
import android.provider.DocumentsContract
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/**
 * Owns SAF document-stream lifecycle for one newly created backup document.
 *
 * The caller must pass a URI returned by ACTION_CREATE_DOCUMENT for this export,
 * not an existing user document. If export fails or is cancelled, the partial
 * document is deleted best-effort so it cannot be mistaken for a valid backup.
 */
class SafBackupExporter(
    private val documentStore: BackupDocumentStore,
    private val archiveWriter: BackupArchiveWriter
) {
    suspend fun exportToNewDocument(
        destination: Uri,
        createdAtEpochMillis: Long
    ): BackupMetadata {
        require(createdAtEpochMillis > 0) { "Creation timestamp must be positive." }

        return withContext(Dispatchers.IO) {
            var output: OutputStream? = null
            try {
                output = documentStore.openOutputStream(destination)
                    ?: throw IOException("The selected backup document could not be opened.")

                val metadata = archiveWriter.writeArchive(output, createdAtEpochMillis)
                output.close()
                output = null
                metadata
            } catch (failure: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        output?.close()
                    } catch (closeFailure: Throwable) {
                        failure.addSuppressed(closeFailure)
                    }
                    try {
                        documentStore.deleteDocument(destination)
                    } catch (deleteFailure: Throwable) {
                        failure.addSuppressed(deleteFailure)
                    }
                }
                throw failure
            }
        }
    }
}

/** Narrow boundary that keeps SAF provider behavior replaceable in tests. */
interface BackupDocumentStore {
    fun openOutputStream(uri: Uri): OutputStream?
    fun deleteDocument(uri: Uri)
}

class ContentResolverBackupDocumentStore(
    private val contentResolver: ContentResolver
) : BackupDocumentStore {
    override fun openOutputStream(uri: Uri): OutputStream? =
        contentResolver.openOutputStream(uri, "w")

    override fun deleteDocument(uri: Uri) {
        if (!DocumentsContract.deleteDocument(contentResolver, uri)) {
            throw IOException("The incomplete backup document could not be deleted.")
        }
    }
}

fun interface BackupArchiveWriter {
    suspend fun writeArchive(
        destination: OutputStream,
        createdAtEpochMillis: Long
    ): BackupMetadata
}
