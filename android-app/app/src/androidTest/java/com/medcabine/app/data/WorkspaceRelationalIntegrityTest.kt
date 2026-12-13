package com.medcabine.app.data

import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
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
import org.junit.Assert.assertEquals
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

    @Test
    fun transferOperationsMustBelongToTheirDeclaredSourceAndDestinationWorkspaces() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        database.operationDao().insert(operation("transfer-source-a", WORKSPACE_A, "TRANSFER_OUT"))
        database.operationDao().insert(operation("transfer-destination-b", WORKSPACE_B, "TRANSFER_IN"))

        database.useWriterConnection { connection ->
            connection.execSQL("""
                INSERT INTO workspace_transfers
                    (id, sourceWorkspaceId, destinationWorkspaceId, sourceOperationId,
                     destinationOperationId, amountMinor, occurredAt, createdAt, note)
                VALUES ('valid-transfer', '$WORKSPACE_A', '$WORKSPACE_B',
                        'transfer-source-a', 'transfer-destination-b', 500, $NOW, $NOW, NULL)
            """.trimIndent())
        }

        val invalidSource = runCatching {
            database.useWriterConnection { connection ->
                connection.execSQL("""
                    INSERT INTO workspace_transfers
                        (id, sourceWorkspaceId, destinationWorkspaceId, sourceOperationId,
                         destinationOperationId, amountMinor, occurredAt, createdAt, note)
                    VALUES ('invalid-source-transfer', '$WORKSPACE_B', '$WORKSPACE_A',
                            'transfer-source-a', 'transfer-destination-b', 500, $NOW, $NOW, NULL)
                """.trimIndent())
            }
        }.exceptionOrNull()
        assertNotNull("Source operation must belong to source workspace", invalidSource)

        val invalidDestination = runCatching {
            database.useWriterConnection { connection ->
                connection.execSQL("""
                    INSERT INTO workspace_transfers
                        (id, sourceWorkspaceId, destinationWorkspaceId, sourceOperationId,
                         destinationOperationId, amountMinor, occurredAt, createdAt, note)
                    VALUES ('invalid-destination-transfer', '$WORKSPACE_A', '$WORKSPACE_A',
                            'transfer-source-a', 'transfer-destination-b', 500, $NOW, $NOW, NULL)
                """.trimIndent())
            }
        }.exceptionOrNull()
        assertNotNull("Destination operation must belong to destination workspace", invalidDestination)

        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id = 'valid-transfer'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id LIKE 'invalid-%'"))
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
