package com.medcabine.app.data.backup

import android.content.Context
import androidx.room.useWriterConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readString
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ValidatedRestoreDatabaseStagerTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val ownedDatabaseNames = linkedSetOf<String>()

    @After
    fun cleanUp() {
        ownedDatabaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun stagesDatabaseUnderOperationNameAndPreservesSourceAndRows() = runBlocking {
        val source = createValidatedSource()
        val sourceBytes = source.file.readBytes()
        val operationId = UUID.randomUUID().toString()
        ownedDatabaseNames += ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)

        val staged = ValidatedRestoreDatabaseStager(context).stage(source, operationId)

        assertEquals(ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId), staged.file.name)
        assertTrue(staged.file.isFile)
        assertArrayEquals(sourceBytes, staged.file.readBytes())
        assertTrue("Preflight source must remain untouched", source.file.isFile)
        assertArrayEquals(sourceBytes, source.file.readBytes())

        val reopened = MedCabineDatabaseFactory.create(context, staged.file.name)
        try {
            assertEquals("stager-workspace", reopened.workspaceDao().getById("stager-workspace")?.id)
            assertEquals("ok", reopened.readString("PRAGMA integrity_check"))
            assertEquals(
                BackupRestoreValidator.CURRENT_SCHEMA_VERSION.toString(),
                reopened.readString("PRAGMA user_version")
            )
        } finally {
            reopened.close()
        }
        assertTrue("Published candidate remains owned by the restore transaction", staged.file.isFile)
    }

    @Test
    fun rejectsSourceWithSqliteSidecarWithoutCreatingCandidate() = runBlocking {
        val source = createValidatedSource()
        val sidecar = File(source.file.absolutePath + "-wal")
        sidecar.writeBytes(byteArrayOf(1, 2, 3))
        val operationId = UUID.randomUUID().toString()
        ownedDatabaseNames += ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)

        assertThrows(IOException::class.java) {
            runBlocking { ValidatedRestoreDatabaseStager(context).stage(source, operationId) }
        }

        assertTrue(source.file.isFile)
        assertTrue(sidecar.isFile)
        assertFalse(context.getDatabasePath(
            ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        ).exists())
    }

    @Test
    fun refusesDestinationCollisionWithoutReplacingExistingBytes() = runBlocking {
        val source = createValidatedSource()
        val operationId = UUID.randomUUID().toString()
        val destination = context.getDatabasePath(
            ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        )
        val original = byteArrayOf(91, 92, 93)
        destination.writeBytes(original)
        ownedDatabaseNames += destination.name

        assertThrows(IOException::class.java) {
            runBlocking { ValidatedRestoreDatabaseStager(context).stage(source, operationId) }
        }

        assertArrayEquals(original, destination.readBytes())
        assertTrue(source.file.isFile)
    }

    @Test
    fun removesOnlyOwnedTemporaryCopyWhenCopyFailsBeforePublication() = runBlocking {
        val source = createValidatedSource()
        val operationId = UUID.randomUUID().toString()
        val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        ownedDatabaseNames += stagedName
        val temporary = File(context.getDatabasePath(stagedName).parentFile, "$stagedName.tmp")
        val stager = ValidatedRestoreDatabaseStager(
            context,
            RestoreDatabaseStagingFaultInjector { checkpoint ->
                if (checkpoint == RestoreDatabaseStagingCheckpoint.AFTER_COPY_FSYNC) {
                    throw IOException("injected copy boundary failure")
                }
            }
        )

        assertThrows(IOException::class.java) {
            runBlocking { stager.stage(source, operationId) }
        }

        assertFalse("Owned temporary file must be cleaned", temporary.exists())
        assertFalse(context.getDatabasePath(stagedName).exists())
        assertTrue("Original preflight source must remain intact", source.file.isFile)
    }

    @Test
    fun removesOnlyOwnedDestinationReservationWhenPublicationHasNotStarted() = runBlocking {
        val source = createValidatedSource()
        val operationId = UUID.randomUUID().toString()
        val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        val stagedFile = context.getDatabasePath(stagedName)
        ownedDatabaseNames += stagedName
        val temporary = File(stagedFile.parentFile, "$stagedName.tmp")
        val stager = ValidatedRestoreDatabaseStager(
            context,
            RestoreDatabaseStagingFaultInjector { checkpoint ->
                if (checkpoint == RestoreDatabaseStagingCheckpoint.AFTER_DESTINATION_RESERVATION) {
                    throw IOException("injected reservation boundary failure")
                }
            }
        )

        assertThrows(IOException::class.java) {
            runBlocking { stager.stage(source, operationId) }
        }

        assertFalse("Unpublished owned reservation must be removed", stagedFile.exists())
        assertFalse("Owned temporary copy must be removed", temporary.exists())
        assertTrue("Preflight source must remain intact", source.file.isFile)
    }

    @Test
    fun preservesPublishedCandidateWhenDirectoryDurabilityIsUncertain() = runBlocking {
        val source = createValidatedSource()
        val operationId = UUID.randomUUID().toString()
        val stagedFile = context.getDatabasePath(
            ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        )
        ownedDatabaseNames += stagedFile.name
        val temporary = File(stagedFile.parentFile, "${stagedFile.name}.tmp")
        val stager = ValidatedRestoreDatabaseStager(
            context,
            RestoreDatabaseStagingFaultInjector { checkpoint ->
                if (checkpoint == RestoreDatabaseStagingCheckpoint.BEFORE_DIRECTORY_FSYNC) {
                    throw IOException("injected directory fsync failure")
                }
            }
        )

        assertThrows(IOException::class.java) {
            runBlocking { stager.stage(source, operationId) }
        }

        assertTrue("Published candidate must be preserved for inventory reconciliation", stagedFile.isFile)
        assertFalse("Temporary hard-link name must be removed", temporary.exists())
        assertTrue(source.file.isFile)
    }

    @Test
    fun rejectsNonCanonicalOperationIdBeforeTouchingFilesystem() = runBlocking {
        val source = createValidatedSource()
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { ValidatedRestoreDatabaseStager(context).stage(source, "NOT-A-UUID") }
        }
        assertTrue(source.file.isFile)
    }

    @Test
    fun rejectsSourceWithShmSidecarWithoutCreatingCandidate() = runBlocking {
        assertSourceSidecarRejected("-shm")
    }

    @Test
    fun rejectsSourceWithJournalSidecarWithoutCreatingCandidate() = runBlocking {
        assertSourceSidecarRejected("-journal")
    }

    @Test
    fun rejectsSourceWithLockSidecarWithoutCreatingCandidate() = runBlocking {
        assertSourceSidecarRejected(".lck")
    }

    @Test
    fun refusesTemporaryFileCollisionWithoutReplacingExistingBytes() = runBlocking {
        val source = createValidatedSource()
        val operationId = UUID.randomUUID().toString()
        val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        val temporary = File(context.getDatabasePath(stagedName).parentFile, "$stagedName.tmp")
        val original = byteArrayOf(31, 32, 33)
        temporary.writeBytes(original)
        ownedDatabaseNames += stagedName

        assertThrows(IOException::class.java) {
            runBlocking { ValidatedRestoreDatabaseStager(context).stage(source, operationId) }
        }

        assertArrayEquals(original, temporary.readBytes())
        assertFalse(context.getDatabasePath(stagedName).exists())
        assertTrue(source.file.isFile)
    }

    @Test
    fun failureBeforeCopyLeavesNoTemporaryOrCandidate() = runBlocking {
        assertFailureAtCheckpoint(RestoreDatabaseStagingCheckpoint.BEFORE_COPY, published = false)
    }

    @Test
    fun failureAfterAtomicPublicationPreservesCandidateForReconciliation() = runBlocking {
        assertFailureAtCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_ATOMIC_PUBLICATION, published = true)
    }

    @Test
    fun failureAfterTemporaryRemovalPreservesPublishedCandidate() = runBlocking {
        assertFailureAtCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_TEMPORARY_REMOVAL, published = true)
    }

    @Test
    fun failureAfterDirectoryFsyncPreservesPublishedCandidate() = runBlocking {
        assertFailureAtCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_DIRECTORY_FSYNC, published = true)
    }

    @Test
    fun failureBeforeReopenPreservesPublishedCandidate() = runBlocking {
        assertFailureAtCheckpoint(RestoreDatabaseStagingCheckpoint.BEFORE_REOPEN, published = true)
    }

    @Test
    fun failureAfterValidationPreservesPublishedCandidate() = runBlocking {
        assertFailureAtCheckpoint(RestoreDatabaseStagingCheckpoint.AFTER_VALIDATION, published = true)
    }

    private suspend fun assertSourceSidecarRejected(suffix: String) {
        val source = createValidatedSource()
        val sidecar = File(source.file.absolutePath + suffix)
        sidecar.writeBytes(byteArrayOf(7, 8, 9))
        val operationId = UUID.randomUUID().toString()
        val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        ownedDatabaseNames += stagedName

        assertThrows(IOException::class.java) {
            runBlocking { ValidatedRestoreDatabaseStager(context).stage(source, operationId) }
        }

        assertTrue(source.file.isFile)
        assertTrue(sidecar.isFile)
        assertFalse(context.getDatabasePath(stagedName).exists())
    }

    private suspend fun assertFailureAtCheckpoint(
        checkpoint: RestoreDatabaseStagingCheckpoint,
        published: Boolean
    ) {
        val source = createValidatedSource()
        val sourceBytes = source.file.readBytes()
        val operationId = UUID.randomUUID().toString()
        val stagedName = ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        ownedDatabaseNames += stagedName
        val stagedFile = context.getDatabasePath(stagedName)
        val temporary = File(stagedFile.parentFile, "$stagedName.tmp")
        val stager = ValidatedRestoreDatabaseStager(
            context,
            RestoreDatabaseStagingFaultInjector { current ->
                if (current == checkpoint) throw IOException("injected $checkpoint failure")
            }
        )

        assertThrows(IOException::class.java) {
            runBlocking { stager.stage(source, operationId) }
        }

        assertFalse("Temporary file must not remain after $checkpoint", temporary.exists())
        assertEquals("Published-candidate ownership must be preserved after $checkpoint", published, stagedFile.isFile)
        assertTrue(source.file.isFile)
        assertArrayEquals(sourceBytes, source.file.readBytes())
    }

    private suspend fun createValidatedSource(): ValidatedRestoreDatabase {
        val sourceName = "restore-stager-source-${UUID.randomUUID()}.db"
        ownedDatabaseNames += sourceName
        val database = MedCabineDatabaseFactory.create(context, sourceName)
        try {
            database.workspaceDao().insert(
                WorkspaceEntity(
                    id = "stager-workspace",
                    name = "Stager workspace",
                    iconKey = "wallet",
                    colorKey = "green",
                    currencyCode = "DZD",
                    createdAt = 1_800_000_000_000L,
                    updatedAt = 1_800_000_000_000L
                )
            )
            database.useWriterConnection { writer ->
                writer.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { statement ->
                    assertTrue("Fixture WAL checkpoint must return a result", statement.step())
                    assertEquals("Fixture WAL checkpoint must not be busy", 0L, statement.getLong(0))
                }
            }
        } finally {
            database.close()
        }

        val sourceFile = context.getDatabasePath(sourceName)
        listOf("-wal", "-shm", "-journal", ".lck").forEach { suffix ->
            val sidecar = File(sourceFile.absolutePath + suffix)
            if (sidecar.exists()) assertTrue("Closed fixture sidecar must be removable: ${sidecar.name}", sidecar.delete())
        }
        assertTrue(sourceFile.isFile)
        val metadata = BackupMetadata(
            formatVersion = BackupArchiveCodec.CURRENT_FORMAT_VERSION,
            schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
            appVersion = "1.0.0",
            createdAtEpochMillis = 1_800_000_000_000L,
            databaseSha256 = sourceFile.sha256()
        )
        return ValidatedRestoreDatabase(sourceFile, metadata, context, sourceName)
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
