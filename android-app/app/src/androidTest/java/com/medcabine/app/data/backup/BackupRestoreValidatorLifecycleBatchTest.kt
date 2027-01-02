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
    fun stagingCopyIsRecheckedAndRemovedIfSourceChangesDuringCopy() = runBlocking {
        val source = createValidDatabase("staging-copy-race")
        val expectedDigest = source.sha256()
        val destination = context.getDatabasePath("med-cabine-restore-preflight-race-${UUID.randomUUID()}.db")
        try {
            val failure = runCatching {
                copyAndVerifyStagingDatabase(
                    source = source,
                    destination = destination,
                    expectedSha256 = expectedDigest
                ) { from, to ->
                    // Simulate a concurrent mutation after the first source digest but
                    // before/during the copy into the private staging area.
                    from.appendBytes(byteArrayOf(0x51, 0x52, 0x53))
                    from.copyTo(to, overwrite = true)
                }
            }.exceptionOrNull()

            assertNotNull("A staging copy whose bytes changed after source validation must be rejected.", failure)
            assertFalse("A checksum-mismatched private copy must be removed immediately.", destination.exists())
            assertTrue("The extracted source remains available for diagnosis.", source.isFile)
            assertTrue("The simulated source mutation must differ from the original digest.", source.sha256() != expectedDigest)
        } finally {
            source.delete()
            deleteSidecars(source)
            destination.delete()
        }
    }

    @Test
    fun existingDestinationIsPreservedWhenStagingClaimFails() {
        val source = File(context.cacheDir, "staging-source-${UUID.randomUUID()}.db").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val destination = File(context.cacheDir, "staging-existing-${UUID.randomUUID()}.db").apply {
            writeBytes(byteArrayOf(9, 8, 7, 6))
        }
        val originalDestinationBytes = destination.readBytes()
        try {
            val failure = runCatching {
                copyAndVerifyStagingDatabase(source, destination, source.sha256())
            }.exceptionOrNull()

            assertNotNull("A destination already owned by another operation must not be reused.", failure)
            assertTrue("The pre-existing destination must remain present.", destination.isFile)
            assertTrue(
                "The pre-existing destination bytes must remain untouched.",
                originalDestinationBytes.contentEquals(destination.readBytes())
            )
        } finally {
            source.delete()
            destination.delete()
        }
    }

    @Test
    fun partialStagingCopyIsRemovedWhenCopyOperationFails() {
        val source = File(context.cacheDir, "staging-partial-source-${UUID.randomUUID()}.db").apply {
            writeBytes(ByteArray(128) { it.toByte() })
        }
        val destination = File(context.cacheDir, "staging-partial-destination-${UUID.randomUUID()}.db")
        try {
            val failure = runCatching {
                copyAndVerifyStagingDatabase(
                    source = source,
                    destination = destination,
                    expectedSha256 = source.sha256()
                ) { _, to ->
                    to.appendBytes(byteArrayOf(1, 2, 3))
                    throw java.io.IOException("simulated copy interruption")
                }
            }.exceptionOrNull()

            assertNotNull("Injected copy interruption must be propagated.", failure)
            assertFalse("A partial file created by this operation must be removed.", destination.exists())
            assertTrue("The source must remain intact after copy interruption.", source.isFile)
        } finally {
            source.delete()
            destination.delete()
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

    @Test
    fun unsupportedArchiveFormatIsRejectedBeforePrivateStaging() = runBlocking {
        val source = createValidDatabase("unsupported-format")
        val backup = validatedBackup(source, formatVersion = BackupArchiveCodec.CURRENT_FORMAT_VERSION + 1)
        val stagedBefore = stagedRestoreDatabaseNames()
        try {
            val failure = runCatching { BackupRestoreValidator(context).validate(backup) }.exceptionOrNull()
            assertNotNull(failure)
            assertEquals(stagedBefore, stagedRestoreDatabaseNames())
            assertTrue(source.isFile)
        } finally {
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun invalidApplicationVersionIsRejectedBeforePrivateStaging() = runBlocking {
        val source = createValidDatabase("invalid-app-version")
        val backup = validatedBackup(source, appVersion = "invalid version!")
        val stagedBefore = stagedRestoreDatabaseNames()
        try {
            val failure = runCatching { BackupRestoreValidator(context).validate(backup) }.exceptionOrNull()
            assertNotNull(failure)
            assertEquals(stagedBefore, stagedRestoreDatabaseNames())
            assertTrue(source.isFile)
        } finally {
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun nonPositiveCreationTimestampIsRejectedBeforePrivateStaging() = runBlocking {
        val source = createValidDatabase("invalid-timestamp")
        val backup = validatedBackup(source, createdAtEpochMillis = 0L)
        val stagedBefore = stagedRestoreDatabaseNames()
        try {
            val failure = runCatching { BackupRestoreValidator(context).validate(backup) }.exceptionOrNull()
            assertNotNull(failure)
            assertEquals(stagedBefore, stagedRestoreDatabaseNames())
            assertTrue(source.isFile)
        } finally {
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun malformedChecksumEncodingsAreRejectedBeforePrivateStaging() = runBlocking {
        val source = createValidDatabase("malformed-checksum")
        val validDigest = source.sha256()
        val invalidDigests = listOf(
            "",
            validDigest.dropLast(1),
            validDigest.uppercase(),
            "g" + validDigest.drop(1),
            " ".repeat(64),
            "sha256:$validDigest"
        )
        val stagedBefore = stagedRestoreDatabaseNames()
        try {
            invalidDigests.forEach { digest ->
                val backup = validatedBackup(source, checksum = digest)
                val failure = runCatching { BackupRestoreValidator(context).validate(backup) }.exceptionOrNull()
                assertNotNull("Malformed checksum encoding must be rejected: '$digest'", failure)
                assertEquals(stagedBefore, stagedRestoreDatabaseNames())
            }
            assertTrue(source.isFile)
        } finally {
            source.delete()
            deleteSidecars(source)
        }
    }

    @Test
    fun streamsChecksumAcrossMultipleBufferBoundariesForLargeDatabase() = runBlocking {
        val source = createValidDatabase("large-streaming-checksum")
        val writable = SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            writable.execSQL("CREATE TABLE streaming_probe (payload BLOB NOT NULL)")
            writable.execSQL("INSERT INTO streaming_probe(payload) VALUES (zeroblob(262144))")
        } finally {
            writable.close()
        }
        val backup = validatedBackup(source)
        val originalDigest = backup.metadata.databaseSha256
        try {
            assertTrue("Fixture must exceed several 64 KiB checksum buffers.", source.length() > 192 * 1024)
            val validated = BackupRestoreValidator(context).validate(backup)
            try {
                assertTrue(validated.file.isFile)
                assertEquals(
                    "Streaming checksum validation must not modify the extracted source database.",
                    originalDigest,
                    source.sha256()
                )
                // The production Room factory uses BundledSQLiteDriver, so its
                // SupportSQLiteOpenHelper is intentionally unavailable. Inspect the
                // closed, checkpointed staging file with Android's SQLite API instead.
                val stagedDatabase = SQLiteDatabase.openDatabase(
                    validated.file.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY
                )
                try {
                    stagedDatabase.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                        assertTrue("SQLite integrity_check must return a row.", cursor.moveToFirst())
                        assertEquals("ok", cursor.getString(0))
                    }
                    stagedDatabase.rawQuery("PRAGMA user_version", null).use { cursor ->
                        assertTrue("SQLite user_version must return a row.", cursor.moveToFirst())
                        assertEquals(
                            BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                            cursor.getInt(0)
                        )
                    }
                } finally {
                    stagedDatabase.close()
                }
            } finally {
                validated.close()
            }
        } finally {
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
        schemaVersion: Int = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
        formatVersion: Int = BackupArchiveCodec.CURRENT_FORMAT_VERSION,
        appVersion: String = "1.0.0",
        createdAtEpochMillis: Long = 1_800_000_000_000L,
        checksum: String = file.sha256()
    ) = ValidatedBackup(
        metadata = BackupMetadata(
            formatVersion = formatVersion,
            schemaVersion = schemaVersion,
            appVersion = appVersion,
            createdAtEpochMillis = createdAtEpochMillis,
            databaseSha256 = checksum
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
