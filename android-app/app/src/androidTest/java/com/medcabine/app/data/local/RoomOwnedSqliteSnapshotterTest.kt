package com.medcabine.app.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.backup.RoomOwnedSqliteSnapshotter
import com.medcabine.app.data.readString
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
