package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.WorkspaceDao
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceRepositoryTest {
    @Test
    fun createsAnIndependentWorkspaceWithDefaultCurrency() = runBlocking {
        val dao = FakeWorkspaceDao()
        val repository = WorkspaceRepository(dao) { 1_800_000_000_000L }

        val first = repository.createWorkspace("  Shop  ")
        val second = repository.createWorkspace("Personal")

        assertEquals("Shop", first.name)
        assertEquals("DZD", first.currencyCode)
        assertEquals(1_800_000_000_000L, first.createdAt)
        assertNotEquals(first.id, second.id)
        assertEquals(2, dao.countActive())
    }

    @Test
    fun archivedWorkspaceIsHiddenButNotDeleted() = runBlocking {
        val dao = FakeWorkspaceDao()
        val repository = WorkspaceRepository(dao) { 1_800_000_000_000L }
        val workspace = repository.createWorkspace("Shop")

        repository.archiveWorkspace(workspace.id)

        assertTrue(dao.observeActive().first().isEmpty())
        assertEquals(1, dao.allRows.size)
        assertTrue(dao.allRows.single().isArchived)
    }

    @Test
    fun newWorkspaceStartsUnarchived() = runBlocking {
        val dao = FakeWorkspaceDao()
        val repository = WorkspaceRepository(dao)
        val workspace = repository.createWorkspace("Personal")

        assertFalse(workspace.isArchived)
    }

    @Test
    fun observationLeaseIsHeldForTheEntireRepositoryFlowCollection() = runBlocking {
        val gate = DatabaseOperationGate(1L)
        val repository = WorkspaceRepository(FakeWorkspaceDao(), gate)
        val firstEmission = CompletableDeferred<Unit>()

        assertEquals(0, gate.snapshot().activeObservations)
        val collector = launch {
            repository.observeActive().onEach { firstEmission.complete(Unit) }.collect()
        }

        firstEmission.await()
        assertEquals(1, gate.snapshot().activeObservations)

        val quiescence = launch { gate.awaitQuiescence() }
        yield()
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)

        collector.cancelAndJoin()
        quiescence.join()
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun repositoryRejectsNewWorkspaceWritesAfterQuiescenceStarts() = runBlocking {
        val dao = FakeWorkspaceDao()
        val gate = DatabaseOperationGate(1L)
        val repository = WorkspaceRepository(dao, gate)

        gate.awaitQuiescence()
        val result = runCatching { repository.createWorkspace("Must not be written") }

        assertTrue(result.isFailure)
        assertTrue(dao.allRows.isEmpty())
        assertEquals(0, gate.snapshot().activeOperations)
    }
}

private class FakeWorkspaceDao : WorkspaceDao {
    private val rows = MutableStateFlow<List<WorkspaceEntity>>(emptyList())
    val allRows: List<WorkspaceEntity> get() = rows.value

    override fun observeActive(): Flow<List<WorkspaceEntity>> =
        rows.map { items -> items.filterNot { it.isArchived } }

    override suspend fun getById(id: String): WorkspaceEntity? = rows.value.firstOrNull { it.id == id }

    override suspend fun insert(workspace: WorkspaceEntity) {
        check(rows.value.none { it.id == workspace.id })
        rows.value = rows.value + workspace
    }

    override suspend fun archive(id: String, updatedAt: Long) {
        rows.value = rows.value.map {
            if (it.id == id) it.copy(isArchived = true, updatedAt = updatedAt) else it
        }
    }

    override suspend fun countActive(): Int = rows.value.count { !it.isArchived }
}
