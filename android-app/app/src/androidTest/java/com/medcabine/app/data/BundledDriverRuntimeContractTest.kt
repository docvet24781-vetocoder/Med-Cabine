package com.medcabine.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BundledDriverRuntimeContractTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun freshDatabaseCreatesCurrentSchemaAndCoreTables() = runBlocking {
        val database = openDatabase()
        try {
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, database.readInt("PRAGMA user_version"))
            listOf("workspaces", "products", "operations", "stock_movements", "sale_drafts")
                .forEach { table ->
                    assertEquals(
                        "Expected fresh schema table: $table",
                        1,
                        database.readInt(
                            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
                            bind = { it.bindText(1, table) }
                        )
                    )
                }
        } finally {
            database.close()
        }
    }

    @Test
    fun writerTransactionCommitsMultipleWorkspaceRowsTogether() = runBlocking {
        val database = openDatabase()
        try {
            database.withWriterTransaction {
                database.workspaceDao().insert(workspace("first"))
                database.workspaceDao().insert(workspace("second"))
            }
            assertEquals(2, database.workspaceDao().countActive())
            assertNotNull(database.workspaceDao().getById("first"))
            assertNotNull(database.workspaceDao().getById("second"))
        } finally {
            database.close()
        }
    }

    @Test
    fun writerTransactionRollsBackAllRowsWhenBlockThrows() = runBlocking {
        val database = openDatabase()
        try {
            val failure = runCatching {
                database.withWriterTransaction {
                    database.workspaceDao().insert(workspace("before-failure"))
                    error("injected transaction failure")
                }
            }.exceptionOrNull()

            assertNotNull(failure)
            assertEquals(0, database.workspaceDao().countActive())
            assertEquals(null, database.workspaceDao().getById("before-failure"))
        } finally {
            database.close()
        }
    }

    @Test
    fun writerTransactionRollsBackEarlierInsertWhenLaterInsertViolatesConstraint() = runBlocking {
        val database = openDatabase()
        try {
            val failure = runCatching {
                database.withWriterTransaction {
                    database.workspaceDao().insert(workspace("first-insert"))
                    database.workspaceDao().insert(workspace("first-insert"))
                }
            }.exceptionOrNull()

            assertNotNull(failure)
            assertEquals(0, database.workspaceDao().countActive())
            assertEquals(null, database.workspaceDao().getById("first-insert"))
        } finally {
            database.close()
        }
    }

    @Test
    fun activeWorkspaceFlowEmitsArchiveInvalidation() = runBlocking {
        val database = openDatabase()
        val emissions = Channel<List<WorkspaceEntity>>(Channel.UNLIMITED)
        val collector = launch {
            database.workspaceDao().observeActive().take(3).collect { emissions.send(it) }
        }
        try {
            assertTrue(withTimeout(10_000L) { emissions.receive() }.isEmpty())
            val item = workspace("archive-flow")
            database.workspaceDao().insert(item)
            assertEquals(listOf(item), withTimeout(10_000L) { emissions.receive() })

            database.workspaceDao().archive(item.id, 99L)
            assertTrue(withTimeout(10_000L) { emissions.receive() }.isEmpty())
        } finally {
            collector.cancel()
            emissions.cancel()
            database.close()
        }
    }

    @Test
    fun archivedWorkspaceRemainsReadableAfterDatabaseReopen() = runBlocking {
        val name = newDatabaseName()
        val first = MedCabineDatabaseFactory.create(context, name)
        val item = workspace("archived-reopen")
        try {
            first.workspaceDao().insert(item)
            first.workspaceDao().archive(item.id, 123L)
        } finally {
            first.close()
        }

        val reopened = MedCabineDatabaseFactory.create(context, name)
        try {
            val persisted = reopened.workspaceDao().getById(item.id)
            assertNotNull(persisted)
            assertTrue(persisted!!.isArchived)
            assertEquals(123L, persisted.updatedAt)
            assertEquals(0, reopened.workspaceDao().countActive())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun committedTransactionSurvivesCloseAndReopen() = runBlocking {
        val name = newDatabaseName()
        val first = MedCabineDatabaseFactory.create(context, name)
        try {
            first.withWriterTransaction {
                first.workspaceDao().insert(workspace("durable-a"))
                first.workspaceDao().insert(workspace("durable-b"))
            }
        } finally {
            first.close()
        }

        val reopened = MedCabineDatabaseFactory.create(context, name)
        try {
            assertEquals(2, reopened.workspaceDao().countActive())
            assertNotNull(reopened.workspaceDao().getById("durable-a"))
            assertNotNull(reopened.workspaceDao().getById("durable-b"))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun factoryRejectsBlankDatabaseNameBeforeOpeningDatabase() {
        val failure = runCatching {
            MedCabineDatabaseFactory.create(context, "   ")
        }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure is IllegalArgumentException)
    }

    private fun openDatabase(): MedCabineDatabase =
        MedCabineDatabaseFactory.create(context, newDatabaseName())

    private fun newDatabaseName(): String =
        "bundled-runtime-${UUID.randomUUID()}.db".also(databaseNames::add)

    private fun workspace(id: String) = WorkspaceEntity(
        id = id,
        name = id,
        iconKey = "wallet",
        colorKey = "green",
        currencyCode = "DZD",
        createdAt = 1_800_000_000_000L,
        updatedAt = 1_800_000_000_000L
    )
}
