package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceLifecycleIntegrationBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
    private val dao get() = database.workspaceDao()

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test fun createTrimsLeadingAndTrailingWhitespace() = runBlocking {
        val item = repository { 10L }.createWorkspace("  Shop  ")
        assertEquals("Shop", item.name)
    }

    @Test fun createRejectsWhitespaceOnlyNameWithoutPersisting() = runBlocking {
        val result = runCatching { repository { 10L }.createWorkspace("   \t  ") }
        assertTrue(result.isFailure)
        assertEquals(0, dao.countActive())
    }

    @Test fun createRejectsNameLongerThanSixtyCharactersWithoutPersisting() = runBlocking {
        val result = runCatching { repository { 10L }.createWorkspace("x".repeat(61)) }
        assertTrue(result.isFailure)
        assertEquals(0, dao.countActive())
    }

    @Test fun createAcceptsExactlySixtyCharacters() = runBlocking {
        val item = repository { 10L }.createWorkspace("x".repeat(60))
        assertEquals(60, item.name.length)
    }

    @Test fun createGeneratesDifferentIdsForSameName() = runBlocking {
        val repository = repository { 10L }
        val first = repository.createWorkspace("Shop")
        val second = repository.createWorkspace("Shop")
        assertNotEquals(first.id, second.id)
        assertEquals(2, dao.countActive())
    }

    @Test fun createUsesDefaultCurrencyAndPresentationKeys() = runBlocking {
        val item = repository { 10L }.createWorkspace("Personal")
        assertEquals("DZD", item.currencyCode)
        assertEquals("wallet", item.iconKey)
        assertEquals("emerald", item.colorKey)
    }

    @Test fun createUsesOneClockValueForCreatedAndUpdatedTimestamps() = runBlocking {
        val item = repository { 123_456L }.createWorkspace("Personal")
        assertEquals(123_456L, item.createdAt)
        assertEquals(123_456L, item.updatedAt)
    }

    @Test fun createdWorkspaceIsPersistedAndReadableById() = runBlocking {
        val item = repository { 10L }.createWorkspace("Shop")
        assertEquals(item, dao.getById(item.id))
    }

    @Test fun createdWorkspaceIsVisibleInActiveFlow() = runBlocking {
        val item = repository { 10L }.createWorkspace("Shop")
        assertEquals(listOf(item), dao.observeActive().first())
    }

    @Test fun archiveHidesWorkspaceFromActiveFlow() = runBlocking {
        val repository = repository { 10L }
        val item = repository.createWorkspace("Shop")
        repository.archiveWorkspace(item.id)
        assertTrue(dao.observeActive().first().isEmpty())
    }

    @Test fun archivePreservesWorkspaceRow() = runBlocking {
        val repository = repository { 10L }
        val item = repository.createWorkspace("Shop")
        repository.archiveWorkspace(item.id)
        assertEquals(item.id, dao.getById(item.id)?.id)
    }

    @Test fun archiveSetsArchivedFlag() = runBlocking {
        val repository = repository { 10L }
        val item = repository.createWorkspace("Shop")
        repository.archiveWorkspace(item.id)
        assertTrue(dao.getById(item.id)?.isArchived == true)
    }

    @Test fun archiveUpdatesTimestamp() = runBlocking {
        val repository = repository { 20L }
        val item = repository.createWorkspace("Shop")
        repository.archiveWorkspace(item.id)
        assertEquals(20L, dao.getById(item.id)?.updatedAt)
    }

    @Test fun archiveOfUnknownIdDoesNotCreateWorkspace() = runBlocking {
        repository { 10L }.archiveWorkspace("missing")
        assertEquals(0, dao.countActive())
        assertEquals(null, dao.getById("missing"))
    }

    @Test fun archivingSameWorkspaceTwiceRemainsArchived() = runBlocking {
        val repository = repository { 10L }
        val item = repository.createWorkspace("Shop")
        repository.archiveWorkspace(item.id)
        repository.archiveWorkspace(item.id)
        assertTrue(dao.getById(item.id)?.isArchived == true)
        assertEquals(0, dao.countActive())
    }

    @Test fun creatingAfterArchiveKeepsNewWorkspaceActive() = runBlocking {
        val repository = repository { 10L }
        val old = repository.createWorkspace("Old")
        repository.archiveWorkspace(old.id)
        val fresh = repository.createWorkspace("New")
        assertEquals(listOf(fresh), dao.observeActive().first())
    }

    @Test fun activeFlowOrdersMostRecentlyUpdatedWorkspaceFirst() = runBlocking {
        dao.insert(workspace("older", "Older", updatedAt = 10L))
        dao.insert(workspace("newer", "Newer", updatedAt = 20L))
        assertEquals(listOf("newer", "older"), dao.observeActive().first().map { it.id })
    }

    @Test fun activeFlowUsesCaseInsensitiveNameOrderForTimestampTies() = runBlocking {
        dao.insert(workspace("z", "zebra", updatedAt = 20L))
        dao.insert(workspace("a", "Alpha", updatedAt = 20L))
        dao.insert(workspace("b", "beta", updatedAt = 20L))
        assertEquals(listOf("a", "b", "z"), dao.observeActive().first().map { it.id })
    }

    @Test fun activeFlowExcludesArchivedRowsWithoutAffectingOtherRows() = runBlocking {
        dao.insert(workspace("active", "Active", updatedAt = 20L))
        dao.insert(workspace("archived", "Archived", updatedAt = 30L, isArchived = true))
        assertEquals(listOf("active"), dao.observeActive().first().map { it.id })
    }

    @Test fun quiescenceRejectsWorkspaceCreationWithoutWriting() = runBlocking {
        val gate = DatabaseOperationGate(1L)
        val repository = WorkspaceRepository(dao, gate) { 10L }
        gate.awaitQuiescence()
        val result = runCatching { repository.createWorkspace("Blocked") }
        assertTrue(result.isFailure)
        assertEquals(0, dao.countActive())
    }

    private fun repository(now: () -> Long) = WorkspaceRepository(dao, now = now)

    private fun workspace(
        id: String,
        name: String,
        updatedAt: Long,
        isArchived: Boolean = false
    ) = WorkspaceEntity(
        id = id,
        name = name,
        iconKey = "wallet",
        colorKey = "emerald",
        currencyCode = "DZD",
        createdAt = 1L,
        updatedAt = updatedAt,
        isArchived = isArchived
    )
}
