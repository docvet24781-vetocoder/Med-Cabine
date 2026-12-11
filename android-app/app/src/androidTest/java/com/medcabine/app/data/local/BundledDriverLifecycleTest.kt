package com.medcabine.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BundledDriverLifecycleTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun bundledDriverCreatesTracksFlowInvalidationAndReopensPersistedData() = runBlocking {
        val name = newDatabaseName()
        val workspace = WorkspaceEntity(
            id = "bundled-workspace",
            name = "Bundled workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = 1_800_000_000_000L,
            updatedAt = 1_800_000_000_000L
        )

        val firstDatabase = openDatabase(name)
        val emissions = Channel<List<WorkspaceEntity>>(Channel.UNLIMITED)
        val collector = launch {
            firstDatabase.workspaceDao().observeActive()
                .take(2)
                .collect { emissions.send(it) }
        }

        try {
            assertTrue(
                "Fresh BundledSQLiteDriver database must start empty",
                withTimeout(10_000L) { emissions.receive() }.isEmpty()
            )

            firstDatabase.workspaceDao().insert(workspace)

            val updated = withTimeout(10_000L) { emissions.receive() }
            assertEquals(listOf(workspace), updated)
        } finally {
            collector.cancel()
            emissions.cancel()
            firstDatabase.close()
        }

        val reopenedDatabase = openDatabase(name)
        try {
            assertEquals(workspace, reopenedDatabase.workspaceDao().getById(workspace.id))
            assertEquals(1, reopenedDatabase.workspaceDao().countActive())
        } finally {
            reopenedDatabase.close()
        }
    }

    private fun openDatabase(name: String): MedCabineDatabase =
        Room.databaseBuilder(context, MedCabineDatabase::class.java, name)
            .setDriver(BundledSQLiteDriver())
            .addMigrations(
                MedCabineDatabase.MIGRATION_1_2,
                MedCabineDatabase.MIGRATION_2_3,
                MedCabineDatabase.MIGRATION_3_4,
                MedCabineDatabase.MIGRATION_4_5,
                MedCabineDatabase.MIGRATION_5_6,
                MedCabineDatabase.MIGRATION_6_7
            )
            .build()

    private fun newDatabaseName(): String =
        "bundled-driver-\u0024{UUID.randomUUID()}.db".also(databaseNames::add)
}
