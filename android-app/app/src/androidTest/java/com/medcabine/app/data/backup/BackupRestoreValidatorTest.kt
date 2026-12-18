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
}
