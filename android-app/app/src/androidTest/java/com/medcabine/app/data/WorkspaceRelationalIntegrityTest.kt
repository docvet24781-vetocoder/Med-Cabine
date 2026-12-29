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
import com.medcabine.app.data.local.SaleLineEntity
import com.medcabine.app.data.local.SaleRequestEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.PurchaseLineEntity
import com.medcabine.app.data.local.TransferEntity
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

        database.operationDao().insertTransfer(
            TransferEntity(
                id = "valid-transfer",
                sourceWorkspaceId = WORKSPACE_A,
                destinationWorkspaceId = WORKSPACE_B,
                sourceOperationId = "transfer-source-a",
                destinationOperationId = "transfer-destination-b",
                amountMinor = 500L,
                occurredAt = NOW,
                createdAt = NOW,
                note = null
            )
        )

        val invalidSource = runCatching {
            database.operationDao().insertTransfer(
                TransferEntity(
                    id = "invalid-source-transfer",
                    sourceWorkspaceId = WORKSPACE_B,
                    destinationWorkspaceId = WORKSPACE_A,
                    sourceOperationId = "transfer-source-a",
                    destinationOperationId = "transfer-destination-b",
                    amountMinor = 500L,
                    occurredAt = NOW,
                    createdAt = NOW,
                    note = null
                )
            )
        }.exceptionOrNull()
        assertNotNull("Source operation must belong to source workspace", invalidSource)

        val invalidDestination = runCatching {
            database.operationDao().insertTransfer(
                TransferEntity(
                    id = "invalid-destination-transfer",
                    sourceWorkspaceId = WORKSPACE_A,
                    destinationWorkspaceId = WORKSPACE_A,
                    sourceOperationId = "transfer-source-a",
                    destinationOperationId = "transfer-destination-b",
                    amountMinor = 500L,
                    occurredAt = NOW,
                    createdAt = NOW,
                    note = null
                )
            )
        }.exceptionOrNull()
        assertNotNull("Destination operation must belong to destination workspace", invalidDestination)

        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id = 'valid-transfer'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id LIKE 'invalid-%'"))
    }


    @Test
    fun saleLineCannotReferenceOperationFromAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        seedProduct("line-product-a", WORKSPACE_A)
        database.operationDao().insert(operation("sale-operation-b", WORKSPACE_B, "SALE"))

        val error = runCatching {
            database.operationDao().insertSaleLines(
                listOf(SaleLineEntity("line-cross-operation", WORKSPACE_A, "sale-operation-b", "line-product-a", 1_000L, 100L, 100L))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines WHERE id = 'line-cross-operation'"))
    }

    @Test
    fun saleLineCannotReferenceProductFromAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        seedProduct("line-product-b", WORKSPACE_B)
        database.operationDao().insert(operation("sale-operation-a", WORKSPACE_A, "SALE"))

        val error = runCatching {
            database.operationDao().insertSaleLines(
                listOf(SaleLineEntity("line-cross-product", WORKSPACE_A, "sale-operation-a", "line-product-b", 1_000L, 100L, 100L))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_lines WHERE id = 'line-cross-product'"))
    }

    @Test
    fun saleRequestCannotReferenceOperationFromAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        database.operationDao().insert(operation("request-operation-b", WORKSPACE_B, "SALE"))

        val error = runCatching {
            database.operationDao().insertSaleRequest(
                SaleRequestEntity(WORKSPACE_A, "cross-workspace-request", "request-operation-b", "fingerprint", null)
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM sale_requests WHERE requestId = 'cross-workspace-request'"))
    }

    @Test
    fun oneSaleOperationCannotHaveTwoRequestAuditRecords() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        database.operationDao().insert(operation("single-request-operation", WORKSPACE_A, "SALE"))
        database.operationDao().insertSaleRequest(
            SaleRequestEntity(WORKSPACE_A, "first-request", "single-request-operation", "fingerprint-1", null)
        )

        val duplicate = runCatching {
            database.operationDao().insertSaleRequest(
                SaleRequestEntity(WORKSPACE_A, "second-request", "single-request-operation", "fingerprint-2", null)
            )
        }.exceptionOrNull()

        assertNotNull(duplicate)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM sale_requests WHERE workspaceId = '$WORKSPACE_A'"))
    }

    @Test
    fun stockMovementCannotReferenceProductFromAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        seedProduct("movement-product-b", WORKSPACE_B)

        val error = runCatching {
            database.stockMovementDao().insertAll(
                listOf(stockMovement("cross-product-movement", WORKSPACE_A, "movement-product-b"))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE id = 'cross-product-movement'"))
    }

    @Test
    fun stockMovementCannotReferenceSourceOperationFromAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        seedProduct("movement-product-a", WORKSPACE_A)
        database.operationDao().insert(operation("movement-source-b", WORKSPACE_B, "SALE"))

        val error = runCatching {
            database.stockMovementDao().insertAll(
                listOf(stockMovement("cross-operation-movement", WORKSPACE_A, "movement-product-a", "movement-source-b"))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE id = 'cross-operation-movement'"))
    }

    @Test
    fun stockMovementCannotReverseMovementFromAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        seedProduct("reversal-product-a", WORKSPACE_A)
        seedProduct("reversal-product-b", WORKSPACE_B)
        database.stockMovementDao().insertAll(
            listOf(stockMovement("original-movement-b", WORKSPACE_B, "reversal-product-b"))
        )

        val error = runCatching {
            database.stockMovementDao().insertAll(
                listOf(stockMovement("cross-workspace-reversal", WORKSPACE_A, "reversal-product-a", reversalOfMovementId = "original-movement-b"))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE id = 'cross-workspace-reversal'"))
    }

    @Test
    fun stockMovementRejectsUnknownProductWithoutWritingLedgerRow() = runBlocking {
        seedWorkspace(WORKSPACE_A)

        val error = runCatching {
            database.stockMovementDao().insertAll(
                listOf(stockMovement("unknown-product-movement", WORKSPACE_A, "missing-product"))
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE id = 'unknown-product-movement'"))
    }

    @Test
    fun stockMovementIdempotencyKeyIsUniqueWithinWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedProduct("idempotency-product-a", WORKSPACE_A)
        database.stockMovementDao().insertAll(
            listOf(stockMovement("idempotency-first", WORKSPACE_A, "idempotency-product-a", idempotencyKey = "same-key"))
        )

        val duplicate = runCatching {
            database.stockMovementDao().insertAll(
                listOf(stockMovement("idempotency-second", WORKSPACE_A, "idempotency-product-a", idempotencyKey = "same-key"))
            )
        }.exceptionOrNull()

        assertNotNull(duplicate)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = '$WORKSPACE_A' AND idempotencyKey = 'same-key'"))
    }

    @Test
    fun stockMovementIdempotencyKeyCanBeReusedInAnotherWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE_A)
        seedWorkspace(WORKSPACE_B)
        seedProduct("idempotency-product-a2", WORKSPACE_A)
        seedProduct("idempotency-product-b2", WORKSPACE_B)

        database.stockMovementDao().insertAll(
            listOf(
                stockMovement("idempotency-workspace-a", WORKSPACE_A, "idempotency-product-a2", idempotencyKey = "shared-key"),
                stockMovement("idempotency-workspace-b", WORKSPACE_B, "idempotency-product-b2", idempotencyKey = "shared-key")
            )
        )

        assertEquals(2, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE idempotencyKey = 'shared-key'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = '$WORKSPACE_A' AND idempotencyKey = 'shared-key'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId = '$WORKSPACE_B' AND idempotencyKey = 'shared-key'"))
    }

    private fun stockMovement(
        id: String,
        workspaceId: String,
        productId: String,
        sourceOperationId: String? = null,
        reversalOfMovementId: String? = null,
        idempotencyKey: String = id
    ) = StockMovementEntity(
        id = id,
        workspaceId = workspaceId,
        productId = productId,
        quantityDeltaMilli = 1_000L,
        quantityBeforeMilli = 0L,
        quantityAfterMilli = 1_000L,
        movementType = "ADJUSTMENT",
        sourceOperationId = sourceOperationId,
        sourceLineId = null,
        reversalOfMovementId = reversalOfMovementId,
        idempotencyKey = idempotencyKey,
        occurredAt = NOW,
        createdAt = NOW,
        note = null
    )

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
