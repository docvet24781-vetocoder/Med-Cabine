package com.medcabine.app.data.backup

import com.medcabine.app.data.local.DatabaseOperationGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream

/**
 * Produces a versioned backup archive from a Room-owned consistent snapshot.
 *
 * The destination stream belongs to the caller (for example, a future SAF document
 * stream) and is intentionally left open. The temporary database snapshot is always
 * deleted after archive creation succeeds or fails.
 */
class BackupArchiveService(
    private val snapshotter: RoomOwnedSqliteSnapshotter,
    private val operationGate: DatabaseOperationGate,
    private val schemaVersion: Int,
    private val appVersion: String
) {
    suspend fun writeArchive(
        destination: OutputStream,
        createdAtEpochMillis: Long
    ): BackupMetadata {
        require(schemaVersion > 0) { "Schema version must be positive." }
        require(createdAtEpochMillis > 0) { "Creation timestamp must be positive." }

        // Protect only live Room access. Archive compression and SAF output do not
        // need the database lease and must not unnecessarily delay a session handoff.
        val snapshot = operationGate.withOperation {
            snapshotter.createSnapshot()
        }
        return try {
            withContext(Dispatchers.IO) {
                BackupArchiveCodec.create(
                    databaseSnapshot = snapshot.file,
                    destination = destination,
                    schemaVersion = schemaVersion,
                    appVersion = appVersion,
                    createdAtEpochMillis = createdAtEpochMillis
                )
            }
        } finally {
            snapshot.close()
        }
    }
}
