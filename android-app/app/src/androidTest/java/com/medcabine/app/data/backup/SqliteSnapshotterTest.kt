package com.medcabine.app.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import com.medcabine.app.data.local.MedCabineDatabase
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SqliteSnapshotterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "snapshot-${UUID.randomUUID()}.db"
    private val stagingDirectory = File(context.cacheDir, "snapshot's-${UUID.randomUUID()}")
    private lateinit var database: MedCabineDatabase

    @After
    fun cleanUp() {
        if (::database.isInitialized) database.close()
        context.deleteDatabase(databaseName)
        stagingDirectory.deleteRecursively()
    }

    @Test
    fun createsConsistentSnapshotWhileRoomHasAnUncommittedWriteTransaction() {
        openDatabase()
        createProbeTables()
        insertCommittedPair(1L)

        val transactionEntered = CountDownLatch(1)
        val releaseTransaction = CountDownLatch(1)
        val writer = Executors.newSingleThreadExecutor()
        val writerFuture = writer.submit {
            database.runInTransaction {
                val sql = database.openHelper.writableDatabase
                sql.execSQL("INSERT INTO snapshot_parent(batchId, marker) VALUES (2, 'parent')")
                transactionEntered.countDown()
                check(releaseTransaction.await(20, TimeUnit.SECONDS)) {
                    "Timed out waiting to finish the controlled write transaction."
                }
                sql.execSQL("INSERT INTO snapshot_child(batchId, marker) VALUES (2, 'child')")
            }
        }

        try {
            assertTrue(transactionEntered.await(10, TimeUnit.SECONDS))

            val destination = File(stagingDirectory.apply { mkdirs() }, "backup'snapshot.db")
            val snapshot = SqliteSnapshotter().createSnapshot(
                context.getDatabasePath(databaseName),
                destination
            )

            releaseTransaction.countDown()
            writerFuture.get(20, TimeUnit.SECONDS)

            assertTrue(snapshot.isFile)
            assertTrue(snapshot.length() > 0L)
            openSnapshot(snapshot).use { connection ->
                assertEquals(1L, countRows(connection, "snapshot_parent", 1L))
                assertEquals(1L, countRows(connection, "snapshot_child", 1L))
                assertEquals(0L, countRows(connection, "snapshot_parent", 2L))
                assertEquals(0L, countRows(connection, "snapshot_child", 2L))
            }

            val live = database.openHelper.readableDatabase
            assertEquals(1, countRows(live, "snapshot_parent", 2L))
            assertEquals(1, countRows(live, "snapshot_child", 2L))
            assertTrue(live.query("PRAGMA integrity_check").use { it.moveToFirst() && it.getString(0) == "ok" })

            val roomSnapshotName = "room-snapshot-${UUID.randomUUID()}.db"
            val roomSnapshotFile = context.getDatabasePath(roomSnapshotName)
            snapshot.copyTo(roomSnapshotFile, overwrite = false)
            val reopenedRoom = buildDatabase(roomSnapshotName)
            try {
                val reopenedSql = reopenedRoom.openHelper.readableDatabase
                assertEquals(1, countRows(reopenedSql, "snapshot_parent", 1L))
                assertEquals(0, countRows(reopenedSql, "snapshot_parent", 2L))
                assertTrue(reopenedSql.query("PRAGMA integrity_check").use {
                    it.moveToFirst() && it.getString(0) == "ok"
                })
            } finally {
                reopenedRoom.close()
                context.deleteDatabase(roomSnapshotName)
            }
        } finally {
            releaseTransaction.countDown()
            writer.shutdownNow()
            writer.awaitTermination(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun refusesToOverwriteAnExistingDestination() {
        openDatabase()
        createProbeTables()
        insertCommittedPair(1L)

        val destination = File(stagingDirectory.apply { mkdirs() }, "existing.db")
        val originalBytes = "keep this existing file".toByteArray()
        destination.writeBytes(originalBytes)

        assertThrows(IllegalArgumentException::class.java) {
            SqliteSnapshotter().createSnapshot(context.getDatabasePath(databaseName), destination)
        }
        assertArrayEquals(originalBytes, destination.readBytes())
    }

    private fun openDatabase() {
        database = buildDatabase(databaseName)
        database.openHelper.writableDatabase
    }

    private fun buildDatabase(name: String): MedCabineDatabase =
        Room.databaseBuilder(context, MedCabineDatabase::class.java, name)
            .addMigrations(
                MedCabineDatabase.MIGRATION_1_2,
                MedCabineDatabase.MIGRATION_2_3,
                MedCabineDatabase.MIGRATION_3_4,
                MedCabineDatabase.MIGRATION_4_5,
                MedCabineDatabase.MIGRATION_5_6,
                MedCabineDatabase.MIGRATION_6_7
            )
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()

    private fun createProbeTables() {
        val sql = database.openHelper.writableDatabase
        sql.execSQL(
            "CREATE TABLE snapshot_parent (" +
                "batchId INTEGER NOT NULL PRIMARY KEY, marker TEXT NOT NULL)"
        )
        sql.execSQL(
            "CREATE TABLE snapshot_child (" +
                "batchId INTEGER NOT NULL PRIMARY KEY, marker TEXT NOT NULL, " +
                "FOREIGN KEY(batchId) REFERENCES snapshot_parent(batchId) ON DELETE CASCADE)"
        )
    }

    private fun insertCommittedPair(batchId: Long) {
        database.runInTransaction {
            val sql = database.openHelper.writableDatabase
            sql.execSQL("INSERT INTO snapshot_parent(batchId, marker) VALUES ($batchId, 'parent')")
            sql.execSQL("INSERT INTO snapshot_child(batchId, marker) VALUES ($batchId, 'child')")
        }
    }

    private fun openSnapshot(file: File): SQLiteConnection =
        androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(file.absolutePath)

    private fun countRows(connection: SQLiteConnection, table: String, batchId: Long): Long =
        connection.prepare("SELECT COUNT(*) FROM $table WHERE batchId = $batchId").use { statement ->
            check(statement.step())
            statement.getLong(0)
        }

    private fun countRows(
        database: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
        batchId: Long
    ): Int = database.query(
        "SELECT COUNT(*) FROM $table WHERE batchId = $batchId"
    ).use { cursor ->
        check(cursor.moveToFirst())
        cursor.getInt(0)
    }
}
