package com.medcabine.app.data.local

import android.content.Context
import androidx.room.useWriterConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.readString
import com.medcabine.app.data.withWriterTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Test-only architecture probe. It deliberately uses Room's single writer connection
 * for VACUUM INTO; it does not open a second driver against the live database.
 *
 * This is not yet the production backup implementation. The test must pass on API 26
 * and API 35 before a production snapshot component or SAF flow is introduced.
 */
@RunWith(AndroidJUnit4::class)
class RoomOwnedSnapshotProbeTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun writerOwnedVacuumIntoWaitsForRoomWriteAndProducesReadableSnapshot() = runBlocking {
        val liveName = newDatabaseName("snapshot-live")
        val snapshotName = newDatabaseName("snapshot-copy")
        val snapshotFile = context.getDatabasePath(snapshotName)
        assertFalse("Snapshot destination must not exist before VACUUM INTO", snapshotFile.exists())

        val liveDatabase = MedCabineDatabaseFactory.create(context, liveName)
        val workspace = WorkspaceEntity(
            id = "snapshot-workspace",
            name = "Snapshot workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )
        val laterWorkspace = workspace.copy(
            id = "snapshot-later-workspace",
            name = "Later workspace"
        )
        val writerEntered = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()
        val snapshotCreated = CompletableDeferred<Unit>()
        val releaseSnapshot = CompletableDeferred<Unit>()
        var snapshotTask: Deferred<Unit>? = null
        var queuedWriteTask: Deferred<Unit>? = null

        val writer = launch {
            liveDatabase.withWriterTransaction {
                liveDatabase.workspaceDao().insert(workspace)
                writerEntered.complete(Unit)
                releaseWriter.await()
            }
        }

        try {
            writerEntered.await()

            snapshotTask = async {
                liveDatabase.useWriterConnection { connection ->
                    assertFalse(
                        "Snapshot must execute outside an existing SQL transaction",
                        connection.inTransaction()
                    )
                    connection.usePrepared("VACUUM INTO ?") { statement ->
                        statement.bindText(1, snapshotFile.absolutePath)
                        assertFalse("VACUUM INTO must not return result rows", statement.step())
                    }
                    snapshotCreated.complete(Unit)
                    releaseSnapshot.await()
                }
            }

            delay(150)
            assertFalse(
                "Snapshot must wait until Room's active writer transaction completes",
                snapshotTask!!.isCompleted
            )

            releaseWriter.complete(Unit)
            writer.join()
            snapshotCreated.await()
            assertTrue("VACUUM INTO must create a non-empty snapshot", snapshotFile.isFile && snapshotFile.length() > 0L)

            queuedWriteTask = async {
                liveDatabase.withWriterTransaction {
                    liveDatabase.workspaceDao().insert(laterWorkspace)
                }
            }
            delay(150)
            assertFalse(
                "Room writes must wait while the snapshot owns the writer connection",
                queuedWriteTask!!.isCompleted
            )

            releaseSnapshot.complete(Unit)
            snapshotTask!!.await()
            queuedWriteTask!!.await()

            val snapshotDatabase = MedCabineDatabaseFactory.create(context, snapshotName)
            try {
                assertEquals(workspace, snapshotDatabase.workspaceDao().getById(workspace.id))
                assertEquals(null, snapshotDatabase.workspaceDao().getById(laterWorkspace.id))
                assertEquals("ok", snapshotDatabase.readString("PRAGMA integrity_check"))
                assertEquals(1, snapshotDatabase.workspaceDao().countActive())
            } finally {
                snapshotDatabase.close()
            }

            assertEquals(workspace, liveDatabase.workspaceDao().getById(workspace.id))
            assertEquals(laterWorkspace, liveDatabase.workspaceDao().getById(laterWorkspace.id))
            assertEquals(2, liveDatabase.workspaceDao().countActive())
        } finally {
            if (!releaseWriter.isCompleted) releaseWriter.complete(Unit)
            if (!releaseSnapshot.isCompleted) releaseSnapshot.complete(Unit)
            writer.join()
            snapshotTask?.let { runCatching { it.await() } }
            queuedWriteTask?.let { runCatching { it.await() } }
            liveDatabase.close()
        }
    }

    private fun newDatabaseName(prefix: String): String =
        "$prefix-${UUID.randomUUID()}.db".also(databaseNames::add)
}
