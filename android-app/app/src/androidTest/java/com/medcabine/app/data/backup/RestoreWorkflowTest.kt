package com.medcabine.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseReplacementOutcome
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreWorkflowTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val metadata = BackupMetadata(
        formatVersion = BackupArchiveCodec.CURRENT_FORMAT_VERSION,
        schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
        appVersion = "1.0.0",
        createdAtEpochMillis = 1_800_000_000_000L,
        databaseSha256 = "a".repeat(64)
    )

    @Test
    fun validatesAndPublishesStagedCopyBeforeQuiescingAndCommitsBeforeReturning() = runBlocking {
        val operationId = UUID.randomUUID().toString()
        val importDirectory = newDirectory("workflow-import")
        val extracted = File(importDirectory, "validated-database.sqlite").apply { writeText("archive") }
        val databaseName = "restore-workflow-preflight-${UUID.randomUUID()}.db"
        val validatedFile = context.getDatabasePath(databaseName).apply { writeText("preflight") }
        val stagedDirectory = newDirectory("workflow-staged")
        val stagedFile = File(
            stagedDirectory,
            ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        ).apply { writeText("durable-staged-copy") }
        val events = mutableListOf<String>()

        try {
            val workflow = RestoreWorkflow(
                importBackup = { uri ->
                    assertEquals(Uri.parse("content://test/backup"), uri)
                    events += "import"
                    ImportedBackup(ValidatedBackup(metadata, extracted), importDirectory)
                },
                validateBackup = { backup ->
                    events += "preflight"
                    assertTrue(backup.databaseFile.isFile)
                    ValidatedRestoreDatabase(validatedFile, metadata, context, databaseName)
                },
                stageDatabase = { validated, id ->
                    events += "stage"
                    assertTrue(validated.file.isFile)
                    assertEquals(operationId, id)
                    StagedRestoreDatabase(id, stagedFile, metadata)
                },
                replaceSession = { replaceFiles, beforePublish ->
                    events += "quiesce-and-close-room"
                    val outcome = replaceFiles()
                    events += "open-and-validate-room"
                    beforePublish(outcome)
                    events += "publish-session"
                    outcome
                },
                installCandidate = { id ->
                    events += "install"
                    assertEquals(operationId, id)
                    DatabaseReplacementOutcome.Installed
                },
                commitCandidate = { outcome ->
                    events += "commit-journal"
                    assertEquals(DatabaseReplacementOutcome.Installed, outcome)
                },
                operationIdFactory = { operationId }
            )

            val result = workflow.restore(Uri.parse("content://test/backup"))

            assertEquals(DatabaseReplacementOutcome.Installed, result)
            assertEquals(
                listOf(
                    "import",
                    "preflight",
                    "stage",
                    "quiesce-and-close-room",
                    "install",
                    "open-and-validate-room",
                    "commit-journal",
                    "publish-session"
                ),
                events
            )
            assertFalse("Imported archive staging must be closed after durable candidate staging.", importDirectory.exists())
            assertFalse("Preflight database must be closed after durable candidate staging.", validatedFile.exists())
            assertTrue("Operation-scoped candidate must remain available to the move protocol.", stagedFile.isFile)
        } finally {
            importDirectory.deleteRecursively()
            stagedDirectory.deleteRecursively()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun invalidStagedIdentityFailsBeforeDatabaseQuiescenceAndClosesPreflightResources() = runBlocking {
        val operationId = UUID.randomUUID().toString()
        val importDirectory = newDirectory("workflow-invalid-import")
        val extracted = File(importDirectory, "validated-database.sqlite").apply { writeText("archive") }
        val databaseName = "restore-workflow-invalid-${UUID.randomUUID()}.db"
        val validatedFile = context.getDatabasePath(databaseName).apply { writeText("preflight") }
        val stagedDirectory = newDirectory("workflow-invalid-staged")
        val wrongStagedFile = File(stagedDirectory, "wrong-operation.db").apply { writeText("candidate") }
        var replacementStarted = false

        try {
            val workflow = RestoreWorkflow(
                importBackup = {
                    ImportedBackup(ValidatedBackup(metadata, extracted), importDirectory)
                },
                validateBackup = {
                    ValidatedRestoreDatabase(validatedFile, metadata, context, databaseName)
                },
                stageDatabase = { _, _ ->
                    StagedRestoreDatabase(operationId, wrongStagedFile, metadata)
                },
                replaceSession = { _, _ ->
                    replacementStarted = true
                    throw AssertionError("Database replacement must not start for a mismatched staged candidate.")
                },
                installCandidate = { throw AssertionError("Install must not be called.") },
                commitCandidate = { throw AssertionError("Commit must not be called.") },
                operationIdFactory = { operationId }
            )

            var observed: IOException? = null
            try {
                workflow.restore(Uri.parse("content://test/backup"))
            } catch (failure: IOException) {
                observed = failure
            }

            assertTrue("Mismatched staging identity must be rejected.", observed != null)
            assertFalse(replacementStarted)
            assertFalse(importDirectory.exists())
            assertFalse(validatedFile.exists())
            assertTrue("Do not delete a published candidate speculatively after a staging-contract violation.", wrongStagedFile.isFile)
        } finally {
            importDirectory.deleteRecursively()
            stagedDirectory.deleteRecursively()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun uncertainReplacementFailurePreservesPublishedCandidateForStartupRecovery() = runBlocking {
        val operationId = UUID.randomUUID().toString()
        val importDirectory = newDirectory("workflow-failure-import")
        val extracted = File(importDirectory, "validated-database.sqlite").apply { writeText("archive") }
        val databaseName = "restore-workflow-failure-${UUID.randomUUID()}.db"
        val validatedFile = context.getDatabasePath(databaseName).apply { writeText("preflight") }
        val stagedDirectory = newDirectory("workflow-failure-staged")
        val stagedFile = File(
            stagedDirectory,
            ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        ).apply { writeText("candidate") }

        try {
            val workflow = RestoreWorkflow(
                importBackup = { ImportedBackup(ValidatedBackup(metadata, extracted), importDirectory) },
                validateBackup = { ValidatedRestoreDatabase(validatedFile, metadata, context, databaseName) },
                stageDatabase = { _, id -> StagedRestoreDatabase(id, stagedFile, metadata) },
                replaceSession = { _, _ -> throw IOException("Injected uncertain session transition.") },
                installCandidate = { throw AssertionError("Install callback must not run.") },
                commitCandidate = { throw AssertionError("Commit callback must not run.") },
                operationIdFactory = { operationId }
            )

            var observed: IOException? = null
            try {
                workflow.restore(Uri.parse("content://test/backup"))
            } catch (failure: IOException) {
                observed = failure
            }

            assertTrue(observed != null)
            assertTrue("Candidate must be preserved for startup reconciliation.", stagedFile.isFile)
            assertFalse(importDirectory.exists())
            assertFalse(validatedFile.exists())
        } finally {
            importDirectory.deleteRecursively()
            stagedDirectory.deleteRecursively()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun concurrentRestoreRequestsAreSerializedAcrossTheEntireWorkflow() = runBlocking {
        val firstReplacementEntered = CompletableDeferred<Unit>()
        val releaseFirstReplacement = CompletableDeferred<Unit>()
        val secondRequestStarted = CompletableDeferred<Unit>()
        val importCount = java.util.concurrent.atomic.AtomicInteger()
        val replacementOrder = mutableListOf<String>()
        val stagedFiles = mutableListOf<File>()
        val importDirectories = mutableListOf<File>()
        val preflightFiles = mutableListOf<File>()
        val operationIds = listOf(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        val operationIndex = java.util.concurrent.atomic.AtomicInteger()

        val workflow = RestoreWorkflow(
            importBackup = { uri ->
                importCount.incrementAndGet()
                val directory = newDirectory("workflow-concurrent-import")
                importDirectories += directory
                val extracted = File(directory, "validated-database.sqlite").apply { writeText("archive") }
                ImportedBackup(ValidatedBackup(metadata, extracted), directory)
            },
            validateBackup = {
                val name = "restore-workflow-concurrent-${UUID.randomUUID()}.db"
                val file = context.getDatabasePath(name).apply { writeText("preflight") }
                preflightFiles += file
                ValidatedRestoreDatabase(file, metadata, context, name)
            },
            stageDatabase = { _, id ->
                val directory = newDirectory("workflow-concurrent-staged")
                val file = File(directory, ValidatedRestoreDatabaseStager.stagedDatabaseName(id))
                    .apply { writeText("candidate") }
                stagedFiles += file
                StagedRestoreDatabase(id, file, metadata)
            },
            replaceSession = { replaceFiles, beforePublish ->
                val id = operationIds[replacementOrder.size]
                replacementOrder += id
                if (replacementOrder.size == 1) {
                    firstReplacementEntered.complete(Unit)
                    releaseFirstReplacement.await()
                }
                val outcome = replaceFiles()
                beforePublish(outcome)
                outcome
            },
            installCandidate = { DatabaseReplacementOutcome.Installed },
            commitCandidate = { },
            operationIdFactory = {
                operationIds[operationIndex.getAndIncrement()]
            }
        )

        try {
            val first = async { workflow.restore(Uri.parse("content://test/first")) }
            firstReplacementEntered.await()

            val second = launch {
                secondRequestStarted.complete(Unit)
                workflow.restore(Uri.parse("content://test/second"))
            }
            secondRequestStarted.await()

            // The second caller has started, but the first still owns the workflow lock.
            // It must not even import/allocate resources until the first transaction exits.
            assertEquals(1, importCount.get())
            assertEquals(1, replacementOrder.size)

            releaseFirstReplacement.complete(Unit)
            assertEquals(DatabaseReplacementOutcome.Installed, first.await())
            second.join()

            assertEquals(2, importCount.get())
            assertEquals(operationIds, replacementOrder)
            assertEquals(2, operationIndex.get())
        } finally {
            if (!releaseFirstReplacement.isCompleted) releaseFirstReplacement.complete(Unit)
            importDirectories.forEach { it.deleteRecursively() }
            preflightFiles.forEach { context.deleteDatabase(it.name) }
            stagedFiles.mapNotNull { it.parentFile }.distinct().forEach { it.deleteRecursively() }
        }
    }

    @Test
    fun journalCommitFailurePreventsSessionPublicationAndPreservesStagedCandidate() = runBlocking {
        val operationId = UUID.randomUUID().toString()
        val importDirectory = newDirectory("workflow-commit-failure-import")
        val extracted = File(importDirectory, "validated-database.sqlite").apply { writeText("archive") }
        val databaseName = "restore-workflow-commit-failure-${UUID.randomUUID()}.db"
        val validatedFile = context.getDatabasePath(databaseName).apply { writeText("preflight") }
        val stagedDirectory = newDirectory("workflow-commit-failure-staged")
        val stagedFile = File(
            stagedDirectory,
            ValidatedRestoreDatabaseStager.stagedDatabaseName(operationId)
        ).apply { writeText("durable-candidate") }
        val events = mutableListOf<String>()

        try {
            val workflow = RestoreWorkflow(
                importBackup = {
                    ImportedBackup(ValidatedBackup(metadata, extracted), importDirectory)
                },
                validateBackup = {
                    ValidatedRestoreDatabase(validatedFile, metadata, context, databaseName)
                },
                stageDatabase = { _, id ->
                    assertEquals(operationId, id)
                    StagedRestoreDatabase(id, stagedFile, metadata)
                },
                replaceSession = { replaceFiles, beforePublish ->
                    events += "close-room-and-install"
                    val outcome = replaceFiles()
                    events += "open-and-validate-room"
                    beforePublish(outcome)
                    events += "publish-session"
                    outcome
                },
                installCandidate = { DatabaseReplacementOutcome.Installed },
                commitCandidate = {
                    events += "commit-journal"
                    throw IOException("Injected durable COMMITTED journal failure.")
                },
                operationIdFactory = { operationId }
            )

            var observed: IOException? = null
            try {
                workflow.restore(Uri.parse("content://test/backup"))
            } catch (failure: IOException) {
                observed = failure
            }

            assertEquals("Injected durable COMMITTED journal failure.", observed?.message)
            assertEquals(
                listOf("close-room-and-install", "open-and-validate-room", "commit-journal"),
                events
            )
            assertTrue(
                "The staged candidate must remain available for startup reconciliation after an uncertain commit.",
                stagedFile.isFile
            )
            assertTrue(
                "The workflow must not delete the staged candidate after commit failure.",
                stagedFile.readText() == "durable-candidate"
            )
        } finally {
            importDirectory.deleteRecursively()
            stagedDirectory.deleteRecursively()
            context.deleteDatabase(databaseName)
        }
    }

    private fun newDirectory(prefix: String): File =
        File(context.noBackupFilesDir, "$prefix-${UUID.randomUUID()}").apply {
            check(mkdirs())
        }
}
