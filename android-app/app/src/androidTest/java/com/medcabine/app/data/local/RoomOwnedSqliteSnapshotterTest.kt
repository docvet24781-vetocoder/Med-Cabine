package com.medcabine.app.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.backup.RoomOwnedSqliteSnapshotter
import com.medcabine.app.data.readString
import com.medcabine.app.data.withWriterTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomOwnedSqliteSnapshotterTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun productionSnapshotterReturnsRoomValidatedTemporaryDatabaseAndDeletesItOnClose() = runBlocking {
        val liveName = "snapshotter-live-${UUID.randomUUID()}.db".also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val workspace = WorkspaceEntity(
            id = "snapshotter-workspace",
            name = "Snapshotter workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )

        try {
            liveDatabase.workspaceDao().insert(workspace)
            val snapshot = RoomOwnedSqliteSnapshotter(liveDatabase, context).createSnapshot()
            val snapshotName = snapshot.file.name
            try {
                assertTrue(snapshot.file.isFile)
                assertTrue(snapshot.file.length() > 0L)

                val validationDatabase = MedCabineDatabaseFactory.create(context, snapshotName)
                try {
                    assertEquals(workspace, validationDatabase.workspaceDao().getById(workspace.id))
                    assertEquals("ok", validationDatabase.readString("PRAGMA integrity_check"))
                } finally {
                    validationDatabase.close()
                }
            } finally {
                snapshot.close()
            }

            assertFalse("Temporary snapshot must be deleted after close", context.getDatabasePath(snapshotName).exists())
        } finally {
            liveDatabase.close()
        }
    }

    @Test
    fun productionSnapshotterWaitsForWriterAndBlocksLaterWritesUntilSnapshotIsReleased() = runBlocking {
        val liveName = ("snapshotter-concurrent-" + UUID.randomUUID() + ".db").also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val firstWorkspace = WorkspaceEntity(
            id = "snapshotter-before",
            name = "Before snapshot",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )
        val laterWorkspace = firstWorkspace.copy(
            id = "snapshotter-after",
            name = "After snapshot"
        )
        val writerEntered = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()
        val snapshotAttemptingWriter = CompletableDeferred<Unit>()
        val snapshotWriterHeld = CompletableDeferred<java.io.File>()
        val releaseSnapshotWriter = CompletableDeferred<Unit>()
        var snapshotTask: Deferred<com.medcabine.app.data.backup.TemporaryDatabaseSnapshot>? = null
        var laterWriteTask: Deferred<Unit>? = null

        val writerTask = launch {
            liveDatabase.withWriterTransaction {
                liveDatabase.workspaceDao().insert(firstWorkspace)
                writerEntered.complete(Unit)
                releaseWriter.await()
            }
        }
        try {
            writerEntered.await()
            val snapshotter = RoomOwnedSqliteSnapshotter(liveDatabase, context).apply {
                beforeWriterConnectionForTest = { snapshotAttemptingWriter.complete(Unit) }
                afterVacuumIntoForTest = { file ->
                    snapshotWriterHeld.complete(file)
                    releaseSnapshotWriter.await()
                }
            }
            snapshotTask = async(start = CoroutineStart.UNDISPATCHED) { snapshotter.createSnapshot() }

            snapshotAttemptingWriter.await()
            assertNull(
                "Production snapshotter must wait for the active Room writer transaction",
                withTimeoutOrNull(1_000) { snapshotWriterHeld.await() }
            )

            releaseWriter.complete(Unit)
            writerTask.join()
            val snapshotFile = snapshotWriterHeld.await()
            databaseNames += snapshotFile.name

            laterWriteTask = async(start = CoroutineStart.UNDISPATCHED) {
                liveDatabase.withWriterTransaction {
                    liveDatabase.workspaceDao().insert(laterWorkspace)
                }
            }
            assertFalse(
                "A later Room write must wait while the production snapshot owns the writer connection",
                laterWriteTask!!.isCompleted
            )

            releaseSnapshotWriter.complete(Unit)
            val snapshot = snapshotTask!!.await()
            try {
                val snapshotDatabase = MedCabineDatabaseFactory.create(context, snapshot.file.name)
                try {
                    assertEquals(firstWorkspace, snapshotDatabase.workspaceDao().getById(firstWorkspace.id))
                    assertEquals(null, snapshotDatabase.workspaceDao().getById(laterWorkspace.id))
                    assertEquals("ok", snapshotDatabase.readString("PRAGMA integrity_check"))
                } finally {
                    snapshotDatabase.close()
                }
            } finally {
                snapshot.close()
            }
            laterWriteTask!!.await()
            assertEquals(laterWorkspace, liveDatabase.workspaceDao().getById(laterWorkspace.id))
        } finally {
            if (!releaseWriter.isCompleted) releaseWriter.complete(Unit)
            if (!releaseSnapshotWriter.isCompleted) releaseSnapshotWriter.complete(Unit)
            writerTask.join()
            snapshotTask?.let { runCatching { it.await().close() } }
            laterWriteTask?.let { runCatching { it.await() } }
            liveDatabase.close()
        }
    }

    @Test
    fun cancellationAfterVacuumIntoRemovesUnpublishedSnapshotAndSidecars() = runBlocking {
        val liveName = ("snapshotter-cancel-" + UUID.randomUUID() + ".db").also(databaseNames::add)
        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val snapshotFileReady = CompletableDeferred<java.io.File>()
        val neverRelease = CompletableDeferred<Unit>()
        var snapshotTask: Deferred<com.medcabine.app.data.backup.TemporaryDatabaseSnapshot>? = null
        try {
            val snapshotter = RoomOwnedSqliteSnapshotter(liveDatabase, context).apply {
                afterWriterConnectionForTest = { file ->
                    snapshotFileReady.complete(file)
                    neverRelease.await()
                }
            }
            snapshotTask = async(start = CoroutineStart.UNDISPATCHED) { snapshotter.createSnapshot() }
            // Surface a failure that happens before VACUUM INTO reaches the cancellation
            // barrier instead of leaving this test suspended forever on snapshotFileReady.
            snapshotTask!!.invokeOnCompletion { cause ->
                if (!snapshotFileReady.isCompleted) {
                    snapshotFileReady.completeExceptionally(
                        cause ?: AssertionError("Snapshot completed before reaching the VACUUM INTO cancellation barrier.")
                    )
                }
            }
            val snapshotFile = kotlinx.coroutines.withTimeout(30_000) {
                snapshotFileReady.await()
            }
            databaseNames += snapshotFile.name

            snapshotTask!!.cancel()
            var cancellationObserved = false
            try {
                snapshotTask!!.await()
            } catch (_: CancellationException) {
                cancellationObserved = true
            }
            assertTrue("Snapshot cancellation must propagate to the caller", cancellationObserved)
            assertFalse("Cancelled snapshot database must be removed", snapshotFile.exists())
            for (suffix in listOf("-wal", "-shm", "-journal", ".lck")) {
                assertFalse(
                    "Cancelled snapshot sidecar $suffix must be removed",
                    java.io.File(snapshotFile.absolutePath + suffix).exists()
                )
            }
        } finally {
            neverRelease.cancel()
            snapshotTask?.cancel()
            snapshotTask?.let { withTimeoutOrNull(5_000) { it.join() } }
            liveDatabase.close()
        }
    }

}
