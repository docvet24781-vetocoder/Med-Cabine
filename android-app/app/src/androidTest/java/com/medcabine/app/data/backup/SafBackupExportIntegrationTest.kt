package com.medcabine.app.data.backup

import android.content.Context
import android.net.Uri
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
import java.io.OutputStream
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SafBackupExportIntegrationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun roomArchiveIsExportedThroughSafBoundaryAndCanBeValidatedAndReopened() = runBlocking {
        val liveName = "saf-export-live-${UUID.randomUUID()}.db".also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val workspace = WorkspaceEntity(
            id = "saf-export-workspace",
            name = "SAF export workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )
        val databaseDirectory = context.getDatabasePath(liveName).parentFile!!
        val snapshotsBefore = snapshotFiles(databaseDirectory)
        val stagingDirectory = File(context.cacheDir, "saf-export-restore-${UUID.randomUUID()}")
        val destination = Uri.parse("content://backup-test/integration-document")
        val documentStore = InMemoryDocumentStore(destination)

        try {
            liveDatabase.workspaceDao().insert(workspace)

            val archiveService = BackupArchiveService(
                snapshotter = RoomOwnedSqliteSnapshotter(liveDatabase, context),
                operationGate = DatabaseOperationGate(1L),
                schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                appVersion = "0.1.0"
            )
            val exporter = SafBackupExporter(
                documentStore = documentStore,
                archiveWriter = BackupArchiveWriter { output, createdAt ->
                    archiveService.writeArchive(output, createdAt)
                }
            )

            val metadata = exporter.exportToNewDocument(destination, 1_800_000_000_000L)

            assertEquals(BackupRestoreValidator.CURRENT_SCHEMA_VERSION, metadata.schemaVersion)
            assertTrue("SAF destination must contain a non-empty archive", documentStore.output.size() > 0)
            assertTrue("Exporter must close the document stream it owns", documentStore.output.wasClosed)
            assertFalse("Successful export must preserve the created document", documentStore.deleted)
            assertEquals("Snapshot database and sidecars must be removed after export", snapshotsBefore, snapshotFiles(databaseDirectory))

            val extracted = BackupArchiveCodec.validateAndExtract(
                source = ByteArrayInputStream(documentStore.output.toByteArray()),
                stagingDirectory = stagingDirectory,
                supportedSchemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION
            )
            val validated = BackupRestoreValidator(context).validate(extracted)
            val validatedName = validated.file.name
            try {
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
        } finally {
            liveDatabase.close()
            stagingDirectory.deleteRecursively()
        }
    }

    private fun snapshotFiles(directory: File): Set<String> =
        directory.listFiles()
            .orEmpty()
            .filter { it.name.startsWith("med-cabine-snapshot-") }
            .map { it.name }
            .toSet()

    private class InMemoryDocumentStore(
        private val expectedDestination: Uri
    ) : BackupDocumentStore {
        val output = CloseTrackingOutputStream()
        var deleted: Boolean = false
            private set

        override fun openOutputStream(uri: Uri): OutputStream {
            assertEquals(expectedDestination, uri)
            return output
        }

        override fun deleteDocument(uri: Uri) {
            assertEquals(expectedDestination, uri)
            deleted = true
        }
    }

    private class CloseTrackingOutputStream : ByteArrayOutputStream() {
        var wasClosed: Boolean = false
            private set

        override fun close() {
            wasClosed = true
            super.close()
        }
    }
}
