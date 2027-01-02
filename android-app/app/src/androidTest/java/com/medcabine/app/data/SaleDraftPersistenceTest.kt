package com.medcabine.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SaleDraftPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "sale-draft-" + UUID.randomUUID() + ".db"
    private val database = MedCabineDatabaseFactory.create(context, databaseName)

    @After
    fun cleanUp() {
        database.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun saleDraftSurvivesRoomCloseAndReopen() = runBlocking {
        val workspaceId = "draft-persistence-workspace"
        val productId = "draft-persistence-product"
        seedWorkspace(workspaceId)
        seedProduct(workspaceId, productId)
        SaleRepository(
            database,
            database.operationDao(),
            database.productDao(),
            database.stockMovementDao()
        ).saveSaleDraft(
            workspaceId = workspaceId,
            requestId = "durable-draft-request",
            customerName = "Client",
            note = "Saved before leaving",
            lines = listOf(SaleDraftLineInput(productId, "1.250", "12.50"))
        )
        database.close()

        val reopened = MedCabineDatabaseFactory.create(context, databaseName)
        try {
            val restored = repository(reopened).loadSaleDraft(workspaceId)
            assertNotNull(restored)
            assertEquals("durable-draft-request", restored!!.requestId)
            assertEquals("Client", restored.customerName)
            assertEquals("Saved before leaving", restored.note)
            assertEquals(productId, restored.lines.single().product.id)
            assertEquals("1.250", restored.lines.single().quantity)
            assertEquals("12.50", restored.lines.single().unitPrice)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun emptyDraftDeletesPreviouslySavedDraft() = runBlocking {
        val workspaceId = "draft-delete-workspace"
        seedWorkspace(workspaceId)
        val repo = repository()
        repo.saveSaleDraft(workspaceId, "before-delete", "Client", "Keep until cleared", emptyList())

        repo.saveSaleDraft(workspaceId, "clear-request", "", "  ", emptyList())

        assertNull(repo.loadSaleDraft(workspaceId))
    }

    @Test
    fun emptyDraftDoesNotCreateARecordForNewWorkspace() = runBlocking {
        val workspaceId = "draft-empty-workspace"
        seedWorkspace(workspaceId)

        repository().saveSaleDraft(workspaceId, "empty-request", " ", "", emptyList())

        assertNull(repository().loadSaleDraft(workspaceId))
    }

    @Test
    fun customerOnlyDraftIsPreservedWithoutLines() = runBlocking {
        val workspaceId = "draft-customer-only"
        seedWorkspace(workspaceId)

        repository().saveSaleDraft(workspaceId, "customer-only", "Walk-in customer", "", emptyList())

        val restored = repository().loadSaleDraft(workspaceId)
        assertNotNull(restored)
        assertEquals("Walk-in customer", restored!!.customerName)
        assertEquals("", restored.note)
        assertEquals(0, restored.lines.size)
    }

    @Test
    fun noteOnlyDraftIsPreservedWithoutLines() = runBlocking {
        val workspaceId = "draft-note-only"
        seedWorkspace(workspaceId)

        repository().saveSaleDraft(workspaceId, "note-only", "", "Call customer later", emptyList())

        val restored = repository().loadSaleDraft(workspaceId)
        assertNotNull(restored)
        assertEquals("", restored!!.customerName)
        assertEquals("Call customer later", restored.note)
        assertEquals(0, restored.lines.size)
    }

    @Test
    fun savingDraftReplacesPreviousSnapshotForSameWorkspace() = runBlocking {
        val workspaceId = "draft-replace-workspace"
        seedWorkspace(workspaceId)
        seedProduct(workspaceId, "draft-replace-product")
        val repo = repository()
        repo.saveSaleDraft(
            workspaceId, "first-request", "First customer", "Old note",
            listOf(SaleDraftLineInput("draft-replace-product", "1", "10"))
        )

        repo.saveSaleDraft(
            workspaceId, "second-request", "Second customer", "Updated note",
            listOf(SaleDraftLineInput("draft-replace-product", "2.5", "12.00"))
        )

        val restored = repo.loadSaleDraft(workspaceId)
        assertNotNull(restored)
        assertEquals("second-request", restored!!.requestId)
        assertEquals("Second customer", restored.customerName)
        assertEquals("Updated note", restored.note)
        assertEquals("2.5", restored.lines.single().quantity)
        assertEquals("12.00", restored.lines.single().unitPrice)
    }

    @Test
    fun saleDraftsRemainIsolatedBetweenWorkspaces() = runBlocking {
        val firstWorkspace = "draft-isolation-first"
        val secondWorkspace = "draft-isolation-second"
        seedWorkspace(firstWorkspace)
        seedWorkspace(secondWorkspace)
        seedProduct(firstWorkspace, "draft-isolation-product-first")
        seedProduct(secondWorkspace, "draft-isolation-product-second")
        val repo = repository()

        repo.saveSaleDraft(
            firstWorkspace, "first-workspace-request", "First", "",
            listOf(SaleDraftLineInput("draft-isolation-product-first", "1", "5"))
        )
        repo.saveSaleDraft(
            secondWorkspace, "second-workspace-request", "Second", "",
            listOf(SaleDraftLineInput("draft-isolation-product-second", "2", "7"))
        )

        assertEquals("first-workspace-request", repo.loadSaleDraft(firstWorkspace)!!.requestId)
        assertEquals("draft-isolation-product-first", repo.loadSaleDraft(firstWorkspace)!!.lines.single().product.id)
        assertEquals("second-workspace-request", repo.loadSaleDraft(secondWorkspace)!!.requestId)
        assertEquals("draft-isolation-product-second", repo.loadSaleDraft(secondWorkspace)!!.lines.single().product.id)
    }

    @Test
    fun archivedWorkspaceCannotSaveDraftAndDoesNotCreatePartialRecord() = runBlocking {
        val workspaceId = "draft-archived-workspace"
        seedWorkspace(workspaceId, archived = true)

        val result = runCatching {
            repository().saveSaleDraft(workspaceId, "archived-request", "Client", "Note", emptyList())
        }

        assertEquals(true, result.isFailure)
        assertNull(repository().loadSaleDraft(workspaceId))
    }

    @Test
    fun unknownWorkspaceCannotSaveDraft() = runBlocking {
        val result = runCatching {
            repository().saveSaleDraft("missing-draft-workspace", "missing-request", "Client", "", emptyList())
        }

        assertEquals(true, result.isFailure)
    }

    @Test
    fun productFromAnotherWorkspaceCannotBeSavedInDraft() = runBlocking {
        val workspaceId = "draft-owner-workspace"
        val otherWorkspaceId = "draft-foreign-workspace"
        seedWorkspace(workspaceId)
        seedWorkspace(otherWorkspaceId)
        seedProduct(otherWorkspaceId, "draft-foreign-product")

        val result = runCatching {
            repository().saveSaleDraft(
                workspaceId, "foreign-product-request", "Client", "",
                listOf(SaleDraftLineInput("draft-foreign-product", "1", "10"))
            )
        }

        assertEquals(true, result.isFailure)
        assertNull(repository().loadSaleDraft(workspaceId))
    }

    @Test
    fun invalidReplacementProductDoesNotOverwriteExistingDraft() = runBlocking {
        val workspaceId = "draft-atomic-replacement"
        seedWorkspace(workspaceId)
        seedProduct(workspaceId, "draft-valid-product")
        val repo = repository()
        repo.saveSaleDraft(
            workspaceId, "preserved-request", "Preserved customer", "Preserved note",
            listOf(SaleDraftLineInput("draft-valid-product", "3", "4.50"))
        )

        val result = runCatching {
            repo.saveSaleDraft(
                workspaceId, "invalid-replacement", "Wrong customer", "Must roll back",
                listOf(SaleDraftLineInput("missing-product", "9", "99"))
            )
        }

        assertEquals(true, result.isFailure)
        val restored = repo.loadSaleDraft(workspaceId)
        assertNotNull(restored)
        assertEquals("preserved-request", restored!!.requestId)
        assertEquals("Preserved customer", restored.customerName)
        assertEquals("Preserved note", restored.note)
        assertEquals("draft-valid-product", restored.lines.single().product.id)
        assertEquals("3", restored.lines.single().quantity)
        assertEquals("4.50", restored.lines.single().unitPrice)
    }

    private fun repository(target: com.medcabine.app.data.local.MedCabineDatabase = database) =
        SaleRepository(target, target.operationDao(), target.productDao(), target.stockMovementDao())

    private suspend fun seedWorkspace(id: String, archived: Boolean = false) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id, "Draft Workspace $id", "wallet", "green", "DZD",
                1_800_000_000_000L, 1_800_000_000_000L, archived
            )
        )
    }

    private suspend fun seedProduct(workspaceId: String, productId: String) {
        database.productDao().insertProduct(
            ProductEntity(
                productId, workspaceId, "Draft Product $productId", null, "piece",
                null, null, 1_800_000_000_000L, 1_800_000_000_000L
            )
        )
    }
}
