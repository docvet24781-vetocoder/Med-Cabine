package com.medcabine.app.data.local

import android.content.Context
import androidx.room.inTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.readString
import com.medcabine.app.data.withWriterTransaction
import kotlinx.coroutines.CompletableDeferred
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
import java.io.File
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
        val writerEntered = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()

        val writer = launch {
            liveDatabase.withWriterTransaction {
                liveDatabase.workspaceDao().insert(workspace)
                writerEntered.complete(Unit)
                releaseWriter.await()
            }
        }

        try {
            writerEntered.await()

            val snapshot = async {
                liveDatabase.useWriterConnection { connection ->
                    assertFalse(
                        "Snapshot must execute outside an existing SQL transaction",
                        connection.inTransaction()
                    )
                    connection.prepare("VACUUM INTO ?").use { statement ->
                        statement.bindText(1, snapshotFile.absolutePath)
                        assertFalse("VACUUM INTO must not return result rows", statement.step())
                    }
                }
            }

            delay(150)
            assertFalse(
                "Snapshot must wait until Room's active writer transaction completes",
                snapshot.isCompleted
            )

            releaseWriter.complete(Unit)
            writer.join()
            snapshot.await()

            assertTrue("VACUUM INTO must create a non-empty snapshot", snapshotFile.isFile && snapshotFile.length() > 0L)

            val snapshotDatabase = MedCabineDatabaseFactory.create(context, snapshotName)
            try {
                assertEquals(workspace, snapshotDatabase.workspaceDao().getById(workspace.id))
                assertEquals("ok", snapshotDatabase.readString("PRAGMA integrity_check"))
                assertEquals(1, snapshotDatabase.workspaceDao().countActive())
            } finally {
                snapshotDatabase.close()
            }

            assertEquals(workspace, liveDatabase.workspaceDao().getById(workspace.id))
            assertEquals(1, liveDatabase.workspaceDao().countActive())
        } finally {
            if (!releaseWriter.isCompleted) releaseWriter.complete(Unit)
            writer.join()
            liveDatabase.close()
        }
    }

    private fun newDatabaseName(prefix: String): String =
        "$prefix-${UUID.randomUUID()}.db".also(databaseNames::add)
}
