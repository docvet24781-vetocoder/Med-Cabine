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
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SaleDraftPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "sale-draft-" + UUID.randomUUID() + ".db"

    @After
    fun cleanUp() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun saleDraftSurvivesRoomCloseAndReopen() = runBlocking {
        var database = MedCabineDatabaseFactory.create(context, databaseName)
        val workspaceId = "draft-persistence-workspace"
        val productId = "draft-persistence-product"
        try {
            database.workspaceDao().insert(
                WorkspaceEntity(workspaceId, "Draft Workspace", "wallet", "green", "DZD", 10L, 10L)
            )
            database.productDao().insertProduct(
                ProductEntity(productId, workspaceId, "Draft Product", null, "piece", null, null, 10L, 10L)
            )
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
        } finally {
            database.close()
        }

        database = MedCabineDatabaseFactory.create(context, databaseName)
        try {
            val restored = SaleRepository(
                database,
                database.operationDao(),
                database.productDao(),
                database.stockMovementDao()
            ).loadSaleDraft(workspaceId)
            assertNotNull(restored)
            assertEquals("durable-draft-request", restored!!.requestId)
            assertEquals("Client", restored.customerName)
            assertEquals("Saved before leaving", restored.note)
            assertEquals(productId, restored.lines.single().product.id)
            assertEquals("1.250", restored.lines.single().quantity)
            assertEquals("12.50", restored.lines.single().unitPrice)
        } finally {
            database.close()
        }
    }
}
