package com.medcabine.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidRestoreStartupInspectorTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun newDirectory(): File =
        File(context.noBackupFilesDir, "restore-startup-inspector-${UUID.randomUUID()}").apply {
            check(mkdirs())
        }

    @Test
    fun freshInstallWithoutDatabaseOrRestoreArtifactsAllowsNormalStartup() = runBlocking {
        val directory = newDirectory()
        try {
            val decision = AndroidRestoreStartupInspector(directory).inspect()
            assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, decision.journalDecision?.action)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun missingPrivateDatabaseDirectoryIsCreatedForFreshInstall() = runBlocking {
        val parent = newDirectory()
        val directory = File(parent, "databases")
        try {
            assertTrue(!directory.exists())
            val decision = AndroidRestoreStartupInspector(directory).inspect()
            assertTrue(directory.isDirectory)
            assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, decision.journalDecision?.action)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun existingLiveDatabaseWithoutJournalIsNormalStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, "med-cabine.db").writeBytes(byteArrayOf(1, 2, 3))
            val decision = AndroidRestoreStartupInspector(directory).inspect()
            assertEquals(RestoreRecoveryAction.NO_PENDING_RESTORE, decision.journalDecision?.action)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun orphanStagedDatabaseWithoutJournalBlocksStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, "med-cabine-restore-orphan.db").writeBytes(byteArrayOf(1))
            val decision = AndroidRestoreStartupInspector(directory).inspect()
            assertEquals(
                RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.journalDecision?.action
            )
            assertTrue(File(directory, "med-cabine-restore-orphan.db").isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun orphanMoveLedgerWithoutJournalBlocksStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, "database-move-orphan.ledger").writeBytes(byteArrayOf(1))
            val decision = AndroidRestoreStartupInspector(directory).inspect()
            assertEquals(
                RestoreRecoveryAction.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.journalDecision?.action
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun uncommittedJournalTemporaryFileBlocksStartup() = runBlocking {
        val directory = newDirectory()
        try {
            File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).writeText("partial")
            val decision = AndroidRestoreStartupInspector(directory).inspect()
            assertEquals(
                UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.route
            )
            assertTrue(File(directory, RestoreJournalStore.TEMPORARY_FILE_NAME).isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun corruptCommittedJournalBlocksStartupAndIsPreserved() = runBlocking {
        val directory = newDirectory()
        try {
            val journal = File(directory, RestoreJournalStore.JOURNAL_FILE_NAME)
            journal.writeText("formatVersion=999\n")
            val decision = AndroidRestoreStartupInspector(directory).inspect()
            assertEquals(
                UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                decision.route
            )
            assertTrue(journal.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }
}
