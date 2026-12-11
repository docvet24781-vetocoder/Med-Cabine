package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogueRepositoryGateTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val gate = DatabaseOperationGate(1L)
    private val repository = CatalogueRepository(
        database = database,
        productDao = database.productDao(),
        productCodeDao = database.productCodeDao(),
        operationGate = gate
    )

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun catalogueObservationHoldsLeaseUntilCollectorIsCancelled() = runBlocking {
        seedWorkspace()
        repository.createProduct(WORKSPACE_ID, "Observation test", "unit")
        val firstEmission = CompletableDeferred<Unit>()

        val collector = launch {
            repository.observeCatalogue(WORKSPACE_ID)
                .onEach { firstEmission.complete(Unit) }
                .collect()
        }

        firstEmission.await()
        assertEquals(1, gate.snapshot().activeObservations)

        val quiescence = launch { gate.awaitQuiescence() }
        yield()
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        assertTrue(quiescence.isActive)

        collector.cancelAndJoin()
        quiescence.join()

        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun catalogueWritesAreRejectedAfterQuiescenceBegins() = runBlocking {
        seedWorkspace()
        gate.awaitQuiescence()

        val result = runCatching {
            repository.createProduct(WORKSPACE_ID, "Must not be inserted", "unit")
        }

        assertTrue(result.isFailure)
        assertTrue(database.productDao().observeCatalogue(WORKSPACE_ID, "", false, 10).let { flow ->
            runBlocking { flow.first().isEmpty() }
        })
        assertEquals(0, gate.snapshot().activeOperations)
    }

    private suspend fun seedWorkspace() {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = WORKSPACE_ID,
                name = "Catalogue gate test",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
        )
    }

    private companion object {
        const val WORKSPACE_ID = "catalogue-gate-workspace"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
