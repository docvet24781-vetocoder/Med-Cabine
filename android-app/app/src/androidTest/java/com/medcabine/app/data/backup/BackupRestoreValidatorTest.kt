package com.medcabine.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readString
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupRestoreValidatorTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun validatesExtractedBackupThroughProductionRoomMigrationsWithoutTouchingLiveDatabase() = runBlocking {
        val liveName = "restore-preflight-live-${UUID.randomUUID()}.db".also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val workspace = WorkspaceEntity(
            id = "restore-preflight-workspace",
            name = "Restore preflight workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )
        val stagingDirectory = File(context.cacheDir, "restore-preflight-${UUID.randomUUID()}")
        try {
            liveDatabase.workspaceDao().insert(workspace)
            val archive = ByteArrayOutputStream()
            BackupArchiveService(
                snapshotter = RoomOwnedSqliteSnapshotter(liveDatabase, context),
                operationGate = DatabaseOperationGate(1L),
                schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                appVersion = "1.0.0"
            ).writeArchive(archive, 1_800_000_000_000L)

            val extracted = BackupArchiveCodec.validateAndExtract(
                source = ByteArrayInputStream(archive.toByteArray()),
                stagingDirectory = stagingDirectory,
                supportedSchemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION
            )
            val validated = BackupRestoreValidator(context).validate(extracted)
            val validatedName = validated.file.name
            try {
                assertTrue(validated.file.isFile)
                val fileSet = DatabaseFileSet.fromDatabaseFile(validated.file).inspect()
                assertTrue(
                    "Validated restore source must be a standalone main database without sidecars",
                    fileSet.entries.filter { it.member != DatabaseFileSet.Member.DATABASE }
                        .all { it.presence == DatabaseFileSet.Presence.ABSENT }
                )
                assertEquals(workspace, liveDatabase.workspaceDao().getById(workspace.id))

                val reopened = MedCabineDatabaseFactory.create(context, validatedName)
                try {
                    assertEquals(workspace, reopened.workspaceDao().getById(workspace.id))
                    assertEquals("ok", reopened.readString("PRAGMA integrity_check"))
                    assertEquals(
                        BackupRestoreValidator.CURRENT_SCHEMA_VERSION.toString(),
                        reopened.readString("PRAGMA user_version")
                    )
                } finally {
                    reopened.close()
                }
            } finally {
                validated.close()
            }
            assertFalse("Validated staging copy must be deleted on close", context.getDatabasePath(validatedName).exists())
        } finally {
            liveDatabase.close()
            stagingDirectory.deleteRecursively()
        }
    }
    @Test
    fun rejectsMissingExtractedDatabaseWithoutCreatingStagingCopy() = runBlocking {
        val missing = File(context.cacheDir, "missing-restore-${UUID.randomUUID()}.sqlite")
        val before = stagedDatabaseNames()
        val error = runCatching { BackupRestoreValidator(context).validate(validatedBackup(missing)) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(before, stagedDatabaseNames())
    }

    @Test
    fun rejectsEmptyExtractedDatabaseWithoutCreatingStagingCopy() = runBlocking {
        val empty = File(context.cacheDir, "empty-restore-${UUID.randomUUID()}.sqlite").also { it.writeBytes(byteArrayOf()) }
        val before = stagedDatabaseNames()
        try {
            val error = runCatching { BackupRestoreValidator(context).validate(validatedBackup(empty)) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertEquals(before, stagedDatabaseNames())
        } finally { empty.delete() }
    }

    @Test
    fun rejectsZeroBackupSchemaVersionBeforeCopyingDatabase() = runBlocking {
        val source = invalidDatabaseFile(byteArrayOf(1, 2, 3))
        val before = stagedDatabaseNames()
        try {
            val error = runCatching {
                BackupRestoreValidator(context).validate(validatedBackup(source, schemaVersion = 0))
            }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertTrue(error?.message.orEmpty().contains("schema version"))
            assertEquals(before, stagedDatabaseNames())
        } finally { source.delete() }
    }

    @Test
    fun rejectsBackupSchemaNewerThanCurrentBeforeCopyingDatabase() = runBlocking {
        val source = invalidDatabaseFile(byteArrayOf(1, 2, 3))
        val before = stagedDatabaseNames()
        try {
            val error = runCatching {
                BackupRestoreValidator(context).validate(
                    validatedBackup(source, schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION + 1)
                )
            }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertEquals(before, stagedDatabaseNames())
        } finally { source.delete() }
    }

    @Test
    fun rejectsNonSqliteExtractedFileAndRemovesPartialStagingCopy() = runBlocking {
        val source = invalidDatabaseFile("not a sqlite database".toByteArray())
        val before = stagedDatabaseNames()
        try {
            val error = runCatching { BackupRestoreValidator(context).validate(validatedBackup(source)) }.exceptionOrNull()
            assertTrue("Expected Room to reject a non-SQLite restore source.", error != null)
            assertEquals("Failed preflight must remove its temporary database and sidecars.", before, stagedDatabaseNames())
            assertTrue("The extracted archive source must be preserved.", source.isFile)
        } finally { source.delete() }
    }

    @Test
    fun rejectsTruncatedSqliteHeaderAndCleansStagingCopy() = runBlocking {
        val source = invalidDatabaseFile(byteArrayOf(0x53, 0x51, 0x4c, 0x69, 0x74, 0x65))
        val before = stagedDatabaseNames()
        try {
            val error = runCatching { BackupRestoreValidator(context).validate(validatedBackup(source)) }.exceptionOrNull()
            assertTrue(error != null)
            assertEquals(before, stagedDatabaseNames())
        } finally { source.delete() }
    }

    @Test
    fun failedPreflightDoesNotDeleteOrModifyExtractedBackup() = runBlocking {
        val bytes = "preserve-original-backup-bytes".toByteArray()
        val source = invalidDatabaseFile(bytes)
        try {
            runCatching { BackupRestoreValidator(context).validate(validatedBackup(source)) }
            assertTrue(source.isFile)
            assertEquals(bytes.toList(), source.readBytes().toList())
        } finally { source.delete() }
    }

    @Test
    fun validatorRejectsDirectoryAsDatabaseSource() = runBlocking {
        val directory = File(context.cacheDir, "restore-source-directory-${UUID.randomUUID()}").also { it.mkdirs() }
        try {
            val error = runCatching { BackupRestoreValidator(context).validate(validatedBackup(directory)) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        } finally { directory.deleteRecursively() }
    }

    private fun validatedBackup(
        file: File,
        schemaVersion: Int = BackupRestoreValidator.CURRENT_SCHEMA_VERSION
    ) = ValidatedBackup(
        metadata = BackupMetadata(
            formatVersion = BackupArchiveCodec.CURRENT_FORMAT_VERSION,
            schemaVersion = schemaVersion,
            appVersion = "1.0.0",
            createdAtEpochMillis = 1_800_000_000_000L,
            databaseSha256 = "0".repeat(64)
        ),
        databaseFile = file
    )

    private fun invalidDatabaseFile(bytes: ByteArray): File =
        File(context.cacheDir, "invalid-restore-${UUID.randomUUID()}.sqlite").also { it.writeBytes(bytes) }

    private fun stagedDatabaseNames(): Set<String> =
        context.getDatabasePath("placeholder.db").parentFile
            ?.listFiles()
            ?.map { it.name }
            ?.filter { it.startsWith("med-cabine-restore-preflight-") }
            ?.toSet()
            .orEmpty()

}
