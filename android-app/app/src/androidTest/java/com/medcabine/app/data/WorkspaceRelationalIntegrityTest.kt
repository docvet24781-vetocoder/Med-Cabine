package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
import com.medcabine.app.data.local.PriceHistoryEntity
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.PurchaseLineEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceRelationalIntegrityTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun compositeForeignKeysRejectCrossWorkspacePurchasePriceAndPaymentLinks() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        seedProduct("product-a", WORKSPACE_A)
        seedProduct("product-b", WORKSPACE_B)

        val purchaseA = operation("purchase-a", WORKSPACE_A, "PURCHASE")
        val purchaseB = operation("purchase-b", WORKSPACE_B, "PURCHASE")
        val paymentA = operation("payment-a", WORKSPACE_A, "PAYMENT")
        database.operationDao().insert(purchaseA)
        database.operationDao().insert(purchaseB)
        database.operationDao().insert(paymentA)

        val invalidPurchaseLine = runCatching {
            database.operationDao().insertPurchaseLines(
                listOf(
                    PurchaseLineEntity(
                        id = "cross-workspace-line",
                        workspaceId = WORKSPACE_A,
                        operationId = purchaseA.id,
                        productId = "product-b",
                        quantityMilli = 1_000L,
                        unitPriceMinor = 100L,
                        lineTotalMinor = 100L
                    )
                )
            )
        }.exceptionOrNull()
        assertNotNull("Purchase line must not reference a product in another workspace", invalidPurchaseLine)

        val invalidPriceHistory = runCatching {
            database.productDao().insertPriceHistory(
                PriceHistoryEntity(
                    id = "cross-workspace-price",
                    workspaceId = WORKSPACE_A,
                    productId = "product-b",
                    purchaseOperationId = purchaseA.id,
                    priceMinor = 100L,
                    purchaseAt = NOW,
                    recordedAt = NOW
                )
            )
        }.exceptionOrNull()
        assertNotNull("Price history must not cross workspace boundaries", invalidPriceHistory)

        val invalidPaymentAllocation = runCatching {
            database.operationDao().insertAllocation(
                PaymentAllocationEntity(
                    id = "cross-workspace-allocation",
                    workspaceId = WORKSPACE_A,
                    paymentOperationId = paymentA.id,
                    purchaseOperationId = purchaseB.id,
                    amountMinor = 100L
                )
            )
        }.exceptionOrNull()
        assertNotNull("Payment allocation must not cross workspace boundaries", invalidPaymentAllocation)

        assertNull(database.readRows("SELECT id FROM purchase_lines WHERE id = 'cross-workspace-line'") { it.getText(0) }.singleOrNull())
        assertNull(database.readRows("SELECT id FROM price_history WHERE id = 'cross-workspace-price'") { it.getText(0) }.singleOrNull())
        assertNull(database.readRows("SELECT id FROM payment_allocations WHERE id = 'cross-workspace-allocation'") { it.getText(0) }.singleOrNull())
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = id,
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = NOW,
                updatedAt = NOW
            )
        )
    }

    private suspend fun seedProduct(id: String, workspaceId: String) {
        database.productDao().insertProduct(
            ProductEntity(
                id = id,
                workspaceId = workspaceId,
                name = id,
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = NOW,
                updatedAt = NOW
            )
        )
    }

    private fun operation(id: String, workspaceId: String, type: String) =
        OperationEntity(
            id = id,
            workspaceId = workspaceId,
            operationType = type,
            amountMinor = 1_000L,
            occurredAt = NOW,
            createdAt = NOW,
            note = null
        )

    private companion object {
        const val WORKSPACE_A = "workspace-a"
        const val WORKSPACE_B = "workspace-b"
        const val NOW = 1_800_000_000_000L
    }
}
