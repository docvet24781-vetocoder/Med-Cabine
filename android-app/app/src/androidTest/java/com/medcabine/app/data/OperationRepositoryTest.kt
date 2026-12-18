package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationRepositoryTest {
    private data class PurchaseLineRow(val productId: String, val quantityMilli: Long, val unitPriceMinor: Long, val lineTotalMinor: Long)
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = OperationRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao()
    ) { FIXED_RECORDED_AT }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun recordsMultiLinePurchaseSupplierAndImmutablePriceHistoryAtomically() = runBlocking {
        seedWorkspace()
        val first = seedProduct("product-1", "Produit A")
        val second = seedProduct("product-2", "Produit B")

        val purchase = repository.recordPurchase(
            workspaceId = WORKSPACE_ID,
            lines = listOf(
                PurchaseLineDraft(first.id, quantityMilli = 1_500L, unitPriceMinor = 1_250L),
                PurchaseLineDraft(second.id, quantityMilli = 2_000L, unitPriceMinor = 500L)
            ),
            occurredAt = PURCHASE_DATE,
            supplierName = "  Fournisseur Alpha  ",
            note = "  Facture 2026-001  "
        )

        assertEquals(OperationType.PURCHASE.name, purchase.operationType)
        assertEquals(2_875L, purchase.amountMinor)
        assertEquals(PURCHASE_DATE, purchase.occurredAt)
        assertEquals(FIXED_RECORDED_AT, purchase.createdAt)
        assertEquals("Fournisseur Alpha", purchase.supplierName)
        assertEquals("Facture 2026-001", purchase.note)

        val lines = database.readRows(
            "SELECT productId, quantityMilli, unitPriceMinor, lineTotalMinor FROM purchase_lines WHERE operationId = ? ORDER BY productId",
            bind = { it.bindText(1, purchase.id) }
        ) { statement ->
            PurchaseLineRow(
                productId = statement.getText(0),
                quantityMilli = statement.getLong(1),
                unitPriceMinor = statement.getLong(2),
                lineTotalMinor = statement.getLong(3)
            )
        }
        assertEquals(2, lines.size)
        assertEquals(PurchaseLineRow(first.id, 1_500L, 1_250L, 1_875L), lines[0])
        assertEquals(PurchaseLineRow(second.id, 2_000L, 500L, 1_000L), lines[1])

        val firstUpdated = database.productDao().getProduct(WORKSPACE_ID, first.id)
        val secondUpdated = database.productDao().getProduct(WORKSPACE_ID, second.id)
        assertEquals(1_250L, firstUpdated?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE, firstUpdated?.latestPurchaseAt)
        assertEquals(500L, secondUpdated?.latestPurchasePriceMinor)
        assertEquals(PURCHASE_DATE, secondUpdated?.latestPurchaseAt)

        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE purchaseOperationId = ?",
            bind = { it.bindText(1, purchase.id) }
        ))

        assertEquals(1_500L, database.stockMovementDao().getBalance(WORKSPACE_ID, first.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE_ID, second.id))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, purchase.id) }
        ))
    }

    @Test
    fun rejectsDuplicateForeignWorkspaceAndArchivedProductsWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val active = seedProduct("active-product", "Produit actif")
        val foreign = seedProduct("foreign-product", "Produit étranger", "other-workspace")
        val archived = seedProduct("archived-product", "Produit archivé")
        database.productDao().setArchived(WORKSPACE_ID, archived.id, true, FIXED_RECORDED_AT)

        val duplicateError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(
                    PurchaseLineDraft(active.id, 1_000L, 100L),
                    PurchaseLineDraft(active.id, 2_000L, 200L)
                )
            )
        }.exceptionOrNull()
        assertNotNull(duplicateError)

        val foreignError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(PurchaseLineDraft(foreign.id, 1_000L, 100L))
            )
        }.exceptionOrNull()
        assertNotNull(foreignError)

        val archivedError = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(PurchaseLineDraft(archived.id, 1_000L, 100L))
            )
        }.exceptionOrNull()
        assertNotNull(archivedError)

        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ?", bind = { it.bindText(1, WORKSPACE_ID) }))
        assertEquals(null, database.productDao().getProduct(WORKSPACE_ID, active.id)?.latestPurchasePriceMinor)
    }

    @Test
    fun overflowInPurchaseTotalRollsBackAllWrites() = runBlocking {
        seedWorkspace()
        val product = seedProduct("overflow-product", "Produit overflow")

        val error = runCatching {
            repository.recordPurchase(
                WORKSPACE_ID,
                listOf(
                    PurchaseLineDraft(product.id, Long.MAX_VALUE, Long.MAX_VALUE)
                )
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE_ID) }
        ))
    }

    @Test
    fun purchaseHistoryAndTotalsRemainWorkspaceScoped() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val product = seedProduct("local-product", "Produit local")
        val foreign = seedProduct("foreign-product", "Produit autre", "other-workspace")

        repository.recordPurchase(WORKSPACE_ID, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)))
        repository.recordPurchase("other-workspace", listOf(PurchaseLineDraft(foreign.id, 1_000L, 9_000L)))

        val localPurchases = repository.observeOperations(WORKSPACE_ID).first()
        assertEquals(1, localPurchases.size)
        assertEquals(1_000L, localPurchases.single().amountMinor)
        assertEquals(
            1_000L,
            repository.observeTotal(
                WORKSPACE_ID,
                OperationType.PURCHASE,
                FIXED_RECORDED_AT - 1_000L,
                FIXED_RECORDED_AT + 1_000L
            ).first()
        )
    }

    private suspend fun seedWorkspace(id: String = WORKSPACE_ID) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = "Workspace $id",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = FIXED_RECORDED_AT,
                updatedAt = FIXED_RECORDED_AT
            )
        )
    }

    private suspend fun seedProduct(
        id: String,
        name: String,
        workspaceId: String = WORKSPACE_ID
    ): ProductEntity = ProductEntity(
        id = id,
        workspaceId = workspaceId,
        name = name,
        internalCode = null,
        unit = "unité",
        latestPurchasePriceMinor = null,
        latestPurchaseAt = null,
        createdAt = FIXED_RECORDED_AT,
        updatedAt = FIXED_RECORDED_AT
    ).also { database.productDao().insertProduct(it) }

    private companion object {
        const val WORKSPACE_ID = "purchase-workspace"
        const val PURCHASE_DATE = 1_799_000_000_000L
        const val FIXED_RECORDED_AT = 1_800_000_000_000L
    }
}
