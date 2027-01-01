package com.medcabine.app.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupRestoreValidatorLifecycleBatchTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun futureRoomSchemaIsRejectedAndPrivateStagingCopyIsRemoved() = runBlocking {
        val source = createValidDatabase("future-schema")
        val writable = SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            writable.execSQL("PRAGMA user_version = ${BackupRestoreValidator.CURRENT_SCHEMA_VERSION + 1}")
        } finally {
            writable.close()
        }
        val originalDigest = source.sha256()

        val stagedBefore = stagedRestoreDatabaseNames()
        try {
            val failure = runCatching {
                BackupRestoreValidator(context).validate(validatedBackup(source))
            }.exceptionOrNull()

            assertNotNull("Room must reject a database whose on-disk schema is newer than the app.", failure)
            assertEquals("Failed preflight must remove its private database and sidecars.", stagedBefore, stagedRestoreDatabaseNames())
            assertTrue("The extracted source must remain available for diagnosis or retry.", source.isFile)
            assertEquals("The validator must not rewrite the extracted database.", originalDigest, source.sha256())
        } finally {
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun successfulPreflightPreservesExtractedDatabaseBytesAndLiveDatabase() = runBlocking {
        val liveName = "validator-live-${UUID.randomUUID()}.db".also(databaseNames::add)
        val live = MedCabineDatabaseFactory.create(context, liveName)
        val workspace = WorkspaceEntity(
            id = "validator-live-${UUID.randomUUID()}",
            name = "Live workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )
        val source = createValidDatabase("source-preservation")
        val sourceDigest = source.sha256()
        try {
            live.workspaceDao().insert(workspace)
            val validated = BackupRestoreValidator(context).validate(validatedBackup(source))
            try {
                assertTrue(validated.file.isFile)
                assertEquals("Extracted source bytes must remain unchanged after successful preflight.", sourceDigest, source.sha256())
                assertEquals(workspace, live.workspaceDao().getById(workspace.id))
            } finally {
                validated.close()
            }
            assertTrue("Closing the validated copy must not delete the extracted source.", source.isFile)
            assertEquals(sourceDigest, source.sha256())
        } finally {
            live.close()
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun changedExtractedDatabaseIsRejectedByChecksumBeforePrivateStaging() = runBlocking {
        val source = createValidDatabase("checksum-mismatch")
        val backup = validatedBackup(source)
        source.appendBytes(byteArrayOf(0x41, 0x42, 0x43))
        val stagedBefore = stagedRestoreDatabaseNames()
        try {
            val failure = runCatching {
                BackupRestoreValidator(context).validate(backup)
            }.exceptionOrNull()

            assertNotNull("A database changed after archive validation must be rejected.", failure)
            assertTrue("Checksum rejection must happen before creating a private Room copy.",
                stagedBefore == stagedRestoreDatabaseNames())
            assertTrue("The extracted source must remain available for diagnosis.", source.isFile)
        } finally {
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun unsupportedMetadataSchemaIsRejectedBeforePrivateStaging() = runBlocking {
        val source = createValidDatabase("unsupported-metadata")
        val backup = validatedBackup(
            source,
            schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION + 1
        )
        val stagedBefore = stagedRestoreDatabaseNames()
        try {
            val failure = runCatching {
                BackupRestoreValidator(context).validate(backup)
            }.exceptionOrNull()

            assertNotNull("Future schema metadata must be rejected before Room is opened.", failure)
            assertTrue("Metadata rejection must not leave a staging database.",
                stagedBefore == stagedRestoreDatabaseNames())
            assertTrue(source.isFile)
        } finally {
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun closingValidatedRestoreDatabaseTwiceRemainsSafeAndLeavesNoSidecars() = runBlocking {
        val source = createValidDatabase("idempotent-close")
        val validated = BackupRestoreValidator(context).validate(validatedBackup(source))
        val staged = validated.file
        try {
            assertTrue(staged.isFile)
            validated.close()
            validated.close()

            assertFalse("Validated staging database must be removed after close.", staged.exists())
            assertTrue(
                "No SQLite sidecars may remain after repeated close.",
                listOf("-wal", "-shm", "-journal", ".lck").none { File(staged.absolutePath + it).exists() }
            )
            assertTrue("The extracted source is not owned by the validated copy.", source.isFile)
        } finally {
            validated.close()
            source.delete()
            deleteSidecars(source)
        }
    }

    private suspend fun createValidDatabase(label: String): File {
        val name = "validator-source-$label-${UUID.randomUUID()}.db".also(databaseNames::add)
        val database = MedCabineDatabaseFactory.create(context, name)
        try {
            database.workspaceDao().insert(
                WorkspaceEntity(
                    id = "source-$label-${UUID.randomUUID()}",
                    name = "Source $label",
                    iconKey = "wallet",
                    colorKey = "green",
                    currencyCode = "DZD",
                    createdAt = 1_800_000_000_000L,
                    updatedAt = 1_800_000_000_000L
                )
            )
        } finally {
            database.close()
        }
        return context.getDatabasePath(name)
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
            databaseSha256 = file.sha256()
        ),
        databaseFile = file
    )

    private fun stagedRestoreDatabaseNames(): Set<String> =
        context.getDatabasePath("placeholder.db").parentFile
            ?.listFiles()
            ?.map { it.name }
            ?.filter { it.startsWith("med-cabine-restore-preflight-") }
            ?.toSet()
            .orEmpty()

    private fun File.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(readBytes()).joinToString("") { "%02x".format(it) }

    private fun deleteSidecars(file: File) {
        listOf("-wal", "-shm", "-journal", ".lck").forEach { File(file.absolutePath + it).delete() }
    }
}
