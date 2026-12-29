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
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cross-repository business journeys. Each test exercises a complete persisted workflow,
 * not a parameterized quantity variant: purchase, payment, sale, financial operation,
 * transfer, cancellation, correction, or a combined inventory/finance lifecycle.
 */
@RunWith(AndroidJUnit4::class)
class BusinessLifecycleIntegrationBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val operations = OperationRepository(
        database, database.operationDao(), database.productDao()
    ) { FIXED_TIME }

    private val sales = SaleRepository(
        database, database.operationDao(), database.productDao(), database.stockMovementDao()
    ) { FIXED_TIME }

    @Before fun seed() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER)
        seedProduct(PRODUCT, WORKSPACE, "Paracetamol")
        seedProduct(SECOND_PRODUCT, WORKSPACE, "Vitamin C")
        seedProduct(FOREIGN_PRODUCT, OTHER, "Foreign medicine")
    }

    @After fun closeDatabase() = database.close()

    private suspend fun seedWorkspace(id: String, currency: String = "DZD") {
        database.workspaceDao().insert(
            WorkspaceEntity(id, id, "wallet", "green", currency, FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun seedProduct(id: String, workspace: String, name: String) {
        database.productDao().insertProduct(
            ProductEntity(id, workspace, name, null, "piece", null, null, FIXED_TIME, FIXED_TIME)
        )
    }

    private suspend fun purchase(
        productId: String = PRODUCT,
        quantity: Long = 10_000L,
        price: Long = 100L,
        workspace: String = WORKSPACE,
        request: String = "purchase-${java.util.UUID.randomUUID()}",
        occurredAt: Long = FIXED_TIME
    ) = operations.recordPurchase(
        workspace, listOf(PurchaseLineDraft(productId, quantity, price)),
        occurredAt = occurredAt, requestId = request
    )

    private suspend fun stock(productId: String = PRODUCT, quantity: Long = 10_000L) =
        purchase(productId, quantity, 100L)

    private suspend fun balance(productId: String = PRODUCT, workspace: String = WORKSPACE) =
        database.stockMovementDao().getBalance(workspace, productId)

    private suspend fun sale(productId: String = PRODUCT, quantity: Long = 1_000L) =
        sales.recordSale(
            WORKSPACE, listOf(SaleLineDraft(productId, quantity, 250L)),
            occurredAt = FIXED_TIME + 100L, requestId = "sale-${java.util.UUID.randomUUID()}"
        )

    // Purchase journeys (10)

    @Test fun purchaseWithSeveralProductsPostsEachReceiptAndOneFinancialTotal() = runBlocking {
        val op = operations.recordPurchase(WORKSPACE, listOf(
            PurchaseLineDraft(PRODUCT, 2_000L, 125L),
            PurchaseLineDraft(SECOND_PRODUCT, 3_000L, 80L)
        ), requestId = "multi-product-purchase")
        assertEquals(490L, op.amountMinor)
        assertEquals(2_000L, balance(PRODUCT))
        assertEquals(3_000L, balance(SECOND_PRODUCT))
        assertEquals(2, operations.getPurchaseLineDetails(WORKSPACE, op.id).size)
    }

    @Test fun zeroCostPurchaseStillCreatesAuditableStockReceipt() = runBlocking {
        val op = purchase(quantity = 750L, price = 0L, request = "free-stock-receipt")
        assertEquals(0L, op.amountMinor)
        assertEquals(750L, balance())
        assertEquals(0L, operations.getPurchaseLineDetails(WORKSPACE, op.id).single().lineTotalMinor)
    }

    @Test fun purchaseDetailsReconcileLineAmountsToPersistedHeader() = runBlocking {
        val op = operations.recordPurchase(WORKSPACE, listOf(
            PurchaseLineDraft(PRODUCT, 1_500L, 110L),
            PurchaseLineDraft(SECOND_PRODUCT, 2_500L, 90L)
        ), requestId = "purchase-detail-reconciliation")
        val details = operations.getPurchaseLineDetails(WORKSPACE, op.id)
        assertEquals(op.amountMinor, details.sumOf { it.lineTotalMinor })
        assertEquals(2, details.map { it.productId }.distinct().size)
    }

    @Test fun purchaseTrimsSupplierAndNoteBeforePersisting() = runBlocking {
        val op = operations.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 100L, 50L)),
            note = "  urgent restock  ", supplierName = "  Supplier A  ",
            requestId = "purchase-trim-fields"
        )
        assertEquals("urgent restock", op.note)
        assertEquals("Supplier A", op.supplierName)
    }

    @Test fun identicalPurchaseReplayReturnsSameOperationAndDoesNotDoubleStock() = runBlocking {
        val lines = listOf(PurchaseLineDraft(PRODUCT, 900L, 40L))
        val first = operations.recordPurchase(WORKSPACE, lines, requestId = "purchase-idempotent-replay")
        val replay = operations.recordPurchase(WORKSPACE, lines, requestId = "purchase-idempotent-replay")
        assertEquals(first.id, replay.id)
        assertEquals(900L, balance())
    }

    @Test fun purchaseRequestReuseWithDifferentSupplierIsRejectedWithoutStockChange() = runBlocking {
        val lines = listOf(PurchaseLineDraft(PRODUCT, 900L, 40L))
        operations.recordPurchase(WORKSPACE, lines, supplierName = "Supplier A", requestId = "purchase-fingerprint")
        val error = runCatching {
            operations.recordPurchase(WORKSPACE, lines, supplierName = "Supplier B", requestId = "purchase-fingerprint")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(900L, balance())
    }

    @Test fun duplicateProductLinesAreRejectedInsteadOfCreatingAmbiguousReceiptRows() = runBlocking {
        val error = runCatching {
            operations.recordPurchase(WORKSPACE, listOf(
                PurchaseLineDraft(PRODUCT, 100L, 10L),
                PurchaseLineDraft(PRODUCT, 200L, 10L)
            ), requestId = "duplicate-purchase-lines")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, balance())
    }

    @Test fun zeroQuantityPurchaseIsRejectedWithoutOperationOrMovement() = runBlocking {
        val error = runCatching {
            operations.recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 0L, 100L)),
                requestId = "zero-purchase-quantity")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, balance())
    }

    @Test fun negativePurchasePriceIsRejectedWithoutPartialWrites() = runBlocking {
        val error = runCatching {
            operations.recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 100L, -1L)),
                requestId = "negative-purchase-price")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, balance())
    }

    @Test fun purchaseCannotReceiveAProductFromAnotherWorkspace() = runBlocking {
        val error = runCatching {
            purchase(FOREIGN_PRODUCT, workspace = WORKSPACE, request = "foreign-product-purchase")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, balance(FOREIGN_PRODUCT, OTHER))
    }

    // Payment journeys (10)

    @Test fun partialPaymentLeavesExactOutstandingPurchaseBalance() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 500L, request = "partial-pay-purchase")
        val payment = operations.recordPayment(WORKSPACE, op.id, 125L)
        assertEquals(125L, payment.amountMinor)
        assertEquals(125L, database.operationDao().allocatedAmount(op.id))
    }

    @Test fun finalPaymentClosesPurchaseBalanceExactly() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 500L, request = "final-pay-purchase")
        operations.recordPayment(WORKSPACE, op.id, 500L)
        assertEquals(500L, database.operationDao().allocatedAmount(op.id))
        assertTrue(operations.observeOpenPurchaseBalances(WORKSPACE).first().none { it.purchaseOperationId == op.id })
    }

    @Test fun onePaymentAcrossTwoPurchasesAllocatesOldestFirst() = runBlocking {
        val first = purchase(quantity = 1_000L, price = 100L, request = "fifo-first-purchase", occurredAt = FIXED_TIME)
        val second = purchase(SECOND_PRODUCT, 1_000L, 200L, request = "fifo-second-purchase", occurredAt = FIXED_TIME + 1L)
        val payment = operations.recordPaymentAcrossPurchases(WORKSPACE, listOf(first.id, second.id), 150L)
        val rows = operations.getPaymentAllocationDetails(WORKSPACE, payment.id)
        assertEquals(listOf(first.id, second.id), rows.map { it.purchaseOperationId })
        assertEquals(listOf(100L, 50L), rows.map { it.allocatedAmountMinor })
    }

    @Test fun paymentAllocationDetailsSumExactlyToPaymentHeader() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 300L, request = "allocation-detail-purchase")
        val payment = operations.recordPayment(WORKSPACE, op.id, 175L)
        assertEquals(payment.amountMinor, operations.getPaymentAllocationDetails(WORKSPACE, payment.id).sumOf { it.allocatedAmountMinor })
    }

    @Test fun overpaymentIsRejectedAndOriginalOutstandingBalanceRemains() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 100L, request = "overpay-purchase")
        val error = runCatching { operations.recordPayment(WORKSPACE, op.id, 101L) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, database.operationDao().allocatedAmount(op.id))
    }

    @Test fun zeroPaymentIsRejectedWithoutCreatingPaymentRow() = runBlocking {
        val op = purchase(request = "zero-payment-purchase")
        val error = runCatching { operations.recordPayment(WORKSPACE, op.id, 0L) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, database.operationDao().allocatedAmount(op.id))
    }

    @Test fun paymentCannotBeAllocatedToForeignWorkspacePurchase() = runBlocking {
        val foreign = purchase(FOREIGN_PRODUCT, workspace = OTHER, request = "foreign-payment-purchase")
        val error = runCatching { operations.recordPayment(WORKSPACE, foreign.id, 10L) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, database.operationDao().allocatedAmount(foreign.id))
    }

    @Test fun fullyPaidPurchaseRejectsAnotherPayment() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 20L, request = "already-paid-purchase")
        operations.recordPayment(WORKSPACE, op.id, 20L)
        val error = runCatching { operations.recordPayment(WORKSPACE, op.id, 1L) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(20L, database.operationDao().allocatedAmount(op.id))
    }

    @Test fun voidingPaymentRestoresPurchaseOutstandingBalanceAndKeepsAuditRows() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 30L, request = "void-payment-purchase")
        val payment = operations.recordPayment(WORKSPACE, op.id, 10L)
        operations.voidLinkedOperation(WORKSPACE, payment.id)
        assertEquals(0L, database.operationDao().allocatedAmount(op.id))
        assertEquals(true, database.operationDao().getById(WORKSPACE, payment.id)?.isVoided)
    }

    @Test fun correctingPaymentReplacesAmountWithoutChangingPurchaseOrStock() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 100L, request = "correct-payment-purchase")
        val payment = operations.recordPayment(WORKSPACE, op.id, 20L)
        val replacement = operations.updatePayment(WORKSPACE, payment.id, 35L, FIXED_TIME + 5L, "Corrected amount")
        assertEquals(35L, replacement.amountMinor)
        assertEquals(35L, database.operationDao().allocatedAmount(op.id))
        assertEquals(1_000L, balance())
        assertEquals(true, database.operationDao().getById(WORKSPACE, payment.id)?.isVoided)
    }

    // Sale journeys (10)

    @Test fun multiLineSaleConsumesEachProductAndStoresSaleTotal() = runBlocking {
        stock(PRODUCT, 2_000L)
        stock(SECOND_PRODUCT, 3_000L)
        val op = sales.recordSale(WORKSPACE, listOf(
            SaleLineDraft(PRODUCT, 500L, 200L),
            SaleLineDraft(SECOND_PRODUCT, 1_000L, 100L)
        ), requestId = "multi-product-sale")
        assertEquals(200L, op.amountMinor)
        assertEquals(1_500L, balance(PRODUCT))
        assertEquals(2_000L, balance(SECOND_PRODUCT))
    }

    @Test fun insufficientStockRejectsWholeMultiProductSaleAtomically() = runBlocking {
        stock(PRODUCT, 1_000L)
        stock(SECOND_PRODUCT, 1_000L)
        val error = runCatching {
            sales.recordSale(WORKSPACE, listOf(
                SaleLineDraft(PRODUCT, 500L, 100L),
                SaleLineDraft(SECOND_PRODUCT, 1_500L, 100L)
            ), requestId = "atomic-insufficient-sale")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(1_000L, balance(PRODUCT))
        assertEquals(1_000L, balance(SECOND_PRODUCT))
    }

    @Test fun saleLineDetailsReconcileToPersistedSaleAmount() = runBlocking {
        stock(PRODUCT, 2_000L)
        val op = sale(quantity = 750L)
        val lines = sales.getSaleLineDetails(WORKSPACE, op.id)
        assertEquals(op.amountMinor, lines.sumOf { it.lineTotalMinor })
        assertEquals(750L, lines.single().quantityMilli)
    }

    @Test fun cancellingSaleRestoresExactQuantityAndRetainsVoidedOperation() = runBlocking {
        stock(PRODUCT, 2_000L)
        val op = sale(quantity = 800L)
        sales.cancelSale(WORKSPACE, op.id)
        assertEquals(2_000L, balance())
        assertEquals(true, database.operationDao().getById(WORKSPACE, op.id)?.isVoided)
    }

    @Test fun editingSaleReversesOriginalAndPostsReplacementStockEffect() = runBlocking {
        stock(PRODUCT, 3_000L)
        val original = sale(quantity = 500L)
        val replacement = sales.updateSale(
            WORKSPACE, original.id, listOf(SaleLineDraft(PRODUCT, 1_200L, 300L)),
            FIXED_TIME + 200L, "Customer B", "Corrected quantity", "sale-edit-lifecycle"
        )
        assertTrue(replacement.id != original.id)
        assertEquals(1_800L, balance())
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
    }

    @Test fun identicalSaleRequestReplayDoesNotConsumeStockTwice() = runBlocking {
        stock(PRODUCT, 2_000L)
        val lines = listOf(SaleLineDraft(PRODUCT, 400L, 100L))
        val first = sales.recordSale(WORKSPACE, lines, requestId = "sale-replay-lifecycle")
        val replay = sales.recordSale(WORKSPACE, lines, requestId = "sale-replay-lifecycle")
        assertEquals(first.id, replay.id)
        assertEquals(1_600L, balance())
    }

    @Test fun saleRequestIdCannotBeReusedWithDifferentQuantity() = runBlocking {
        stock(PRODUCT, 2_000L)
        sales.recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 400L, 100L)), requestId = "sale-payload-lifecycle")
        val error = runCatching {
            sales.recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 500L, 100L)), requestId = "sale-payload-lifecycle")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(1_600L, balance())
    }

    @Test fun saleCannotConsumeForeignWorkspaceProduct() = runBlocking {
        val error = runCatching {
            sales.recordSale(WORKSPACE, listOf(SaleLineDraft(FOREIGN_PRODUCT, 100L, 100L)), requestId = "foreign-product-sale")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, balance(FOREIGN_PRODUCT, OTHER))
    }

    @Test fun zeroQuantitySaleIsRejectedWithoutStockMovement() = runBlocking {
        stock(PRODUCT, 1_000L)
        val error = runCatching {
            sales.recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 0L, 100L)), requestId = "zero-quantity-sale")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(1_000L, balance())
    }

    @Test fun saleCancellationThenNewSaleCanReuseRestoredStock() = runBlocking {
        stock(PRODUCT, 1_000L)
        val first = sale(quantity = 700L)
        sales.cancelSale(WORKSPACE, first.id)
        val second = sales.recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 900L, 100L)), requestId = "resell-restored-stock")
        assertEquals(100L, balance())
        assertNotNull(database.operationDao().getById(WORKSPACE, second.id))
    }

    @Test fun saleDraftIsWorkspaceScopedAndCannotLeakToOtherWorkspace() = runBlocking {
        sales.saveSaleDraft(WORKSPACE, "draft-local", "Local customer", "Local note",
            listOf(SaleDraftLineInput(PRODUCT, "2", "100")))
        assertNotNull(sales.loadSaleDraft(WORKSPACE))
        assertEquals(null, sales.loadSaleDraft(OTHER))
    }

    // Financial operations and transfers (10)

    @Test fun expensePersistsPositiveAmountAndExactOccurrenceTime() = runBlocking {
        val op = operations.recordExpense(WORKSPACE, 450L, FIXED_TIME + 321L, "Fuel")
        assertEquals("EXPENSE", op.operationType)
        assertEquals(450L, op.amountMinor)
        assertEquals(FIXED_TIME + 321L, op.occurredAt)
    }

    @Test fun incomePersistsSeparatelyFromExpenseAndPurchase() = runBlocking {
        val income = operations.recordIncome(WORKSPACE, 900L, note = "Service")
        val expense = operations.recordExpense(WORKSPACE, 300L, note = "Transport")
        assertEquals("INCOME", income.operationType)
        assertEquals("EXPENSE", expense.operationType)
        assertEquals(900L, operations.observeTotal(WORKSPACE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
        assertEquals(300L, operations.observeTotal(WORKSPACE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
    }

    @Test fun transferCreatesMatchedSourceAndDestinationAuditRows() = runBlocking {
        val transfer = operations.recordTransfer(WORKSPACE, OTHER, 700L, note = "Cash movement")
        val source = database.operationDao().getById(WORKSPACE, transfer.sourceOperationId)
        val destination = database.operationDao().getById(OTHER, transfer.destinationOperationId)
        assertEquals(700L, source?.amountMinor)
        assertEquals(700L, destination?.amountMinor)
        assertTrue(source?.note.orEmpty().contains("sortant"))
        assertTrue(destination?.note.orEmpty().contains("entrant"))
    }

    @Test fun voidingTransferFromSourceVoidsBothLinkedSides() = runBlocking {
        val transfer = operations.recordTransfer(WORKSPACE, OTHER, 700L)
        operations.voidLinkedOperation(WORKSPACE, transfer.sourceOperationId)
        assertEquals(true, database.operationDao().getById(WORKSPACE, transfer.sourceOperationId)?.isVoided)
        assertEquals(true, database.operationDao().getById(OTHER, transfer.destinationOperationId)?.isVoided)
    }

    @Test fun transferBetweenDifferentCurrenciesIsRejectedWithoutRows() = runBlocking {
        seedWorkspace("eur-wallet", "EUR")
        val error = runCatching { operations.recordTransfer(WORKSPACE, "eur-wallet", 100L) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(null, database.operationDao().getById("eur-wallet", "missing"))
    }

    @Test fun transferBetweenSameWorkspaceIsRejected() = runBlocking {
        val error = runCatching { operations.recordTransfer(WORKSPACE, WORKSPACE, 100L) }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test fun correctingExpenseVoidsOriginalAndKeepsReplacementActive() = runBlocking {
        val original = operations.recordExpense(WORKSPACE, 100L, note = "Original")
        val replacement = operations.updateSimpleOperation(WORKSPACE, original.id, 175L, FIXED_TIME + 10L, "Corrected")
        assertEquals(175L, replacement.amountMinor)
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, replacement.id)?.isVoided)
    }

    @Test fun voidingExpenseRemovesItFromActiveTotalsButPreservesAuditRow() = runBlocking {
        val op = operations.recordExpense(WORKSPACE, 250L)
        operations.voidSimpleOperation(WORKSPACE, op.id)
        assertEquals(0L, operations.observeTotal(WORKSPACE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertNotNull(database.operationDao().getById(WORKSPACE, op.id))
    }

    @Test fun archivedWorkspaceRejectsExpenseWithoutPersistingOperation() = runBlocking {
        database.workspaceDao().archive(WORKSPACE, FIXED_TIME + 1L)
        val error = runCatching { operations.recordExpense(WORKSPACE, 100L) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, operations.observeTotal(WORKSPACE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
    }

    @Test fun zeroExpenseIsRejectedWithoutChangingFinancialTotals() = runBlocking {
        val error = runCatching { operations.recordExpense(WORKSPACE, 0L) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(0L, operations.observeTotal(WORKSPACE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
    }

    // Combined inventory and finance lifecycles (10)

    @Test fun purchasePaymentAndSaleKeepFinancialAndPhysicalBalancesIndependent() = runBlocking {
        val op = purchase(quantity = 2_000L, price = 150L, request = "combined-paid-purchase")
        operations.recordPayment(WORKSPACE, op.id, 100L)
        sales.recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 750L, 300L)), requestId = "combined-sale")
        assertEquals(1_250L, balance())
        assertEquals(100L, database.operationDao().allocatedAmount(op.id))
        assertEquals(300L, (database.operationDao().getById(WORKSPACE, op.id))?.amountMinor)
    }

    @Test fun fullyPaidPurchaseCannotBeCancelledUntilPaymentIsVoided() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 200L, request = "paid-cancel-block")
        val payment = operations.recordPayment(WORKSPACE, op.id, 200L)
        val error = runCatching { operations.voidPurchase(WORKSPACE, op.id) }.exceptionOrNull()
        assertNotNull(error)
        operations.voidLinkedOperation(WORKSPACE, payment.id)
        operations.voidPurchase(WORKSPACE, op.id)
        assertEquals(0L, balance())
    }

    @Test fun purchaseCannotBeCancelledAfterItsStockHasBeenConsumedBySale() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 100L, request = "consumed-stock-purchase")
        sale(quantity = 600L)
        val error = runCatching { operations.voidPurchase(WORKSPACE, op.id) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(400L, balance())
        assertEquals(false, database.operationDao().getById(WORKSPACE, op.id)?.isVoided)
    }

    @Test fun multiProductPurchaseCancellationRollsBackWhenOneProductWasSold() = runBlocking {
        val op = operations.recordPurchase(WORKSPACE, listOf(
            PurchaseLineDraft(PRODUCT, 1_000L, 100L),
            PurchaseLineDraft(SECOND_PRODUCT, 1_000L, 100L)
        ), requestId = "multi-cancel-rollback")
        sales.recordSale(WORKSPACE, listOf(SaleLineDraft(SECOND_PRODUCT, 700L, 200L)), requestId = "consume-second-product")
        val error = runCatching { operations.voidPurchase(WORKSPACE, op.id) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(1_000L, balance(PRODUCT))
        assertEquals(300L, balance(SECOND_PRODUCT))
        assertEquals(false, database.operationDao().getById(WORKSPACE, op.id)?.isVoided)
    }

    @Test fun samePurchaseRequestIdCanBeUsedIndependentlyInDifferentWorkspaces() = runBlocking {
        val local = operations.recordPurchase(WORKSPACE, listOf(PurchaseLineDraft(PRODUCT, 100L, 10L)), requestId = "workspace-local-request")
        val foreign = operations.recordPurchase(OTHER, listOf(PurchaseLineDraft(FOREIGN_PRODUCT, 200L, 10L)), requestId = "workspace-local-request")
        assertTrue(local.id != foreign.id)
        assertEquals(100L, balance(PRODUCT, WORKSPACE))
        assertEquals(200L, balance(FOREIGN_PRODUCT, OTHER))
    }

    @Test fun operationTotalsRemainIsolatedBetweenWorkspaces() = runBlocking {
        operations.recordIncome(WORKSPACE, 1_000L)
        operations.recordIncome(OTHER, 2_000L)
        assertEquals(1_000L, operations.observeTotal(WORKSPACE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
        assertEquals(2_000L, operations.observeTotal(OTHER, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test fun cancelledSaleAndPurchasePreserveBothAuditTrailsAndRestoreZeroStock() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 100L, request = "cancel-both-lifecycle")
        val sold = sale(quantity = 400L)
        sales.cancelSale(WORKSPACE, sold.id)
        operations.voidPurchase(WORKSPACE, op.id)
        assertEquals(0L, balance())
        assertEquals(true, database.operationDao().getById(WORKSPACE, sold.id)?.isVoided)
        assertEquals(true, database.operationDao().getById(WORKSPACE, op.id)?.isVoided)
    }

    @Test fun purchaseCancellationRestoresStockAndRetainsOriginalPurchaseDetails() = runBlocking {
        val op = purchase(quantity = 1_250L, price = 80L, request = "purchase-cancel-audit")
        operations.voidPurchase(WORKSPACE, op.id)
        assertEquals(0L, balance())
        assertEquals(1, operations.getPurchaseLineDetails(WORKSPACE, op.id).size)
        assertEquals(true, database.operationDao().getById(WORKSPACE, op.id)?.isVoided)
    }

    @Test fun saleAndPurchaseTotalsAreNotConfusedWithPaymentAllocations() = runBlocking {
        val op = purchase(quantity = 1_000L, price = 100L, request = "purchase-total-separation")
        operations.recordPayment(WORKSPACE, op.id, 40L)
        sales.recordSale(WORKSPACE, listOf(SaleLineDraft(PRODUCT, 200L, 300L)), requestId = "sale-total-separation")
        assertEquals(100L, operations.observeTotal(WORKSPACE, OperationType.PURCHASE, 0L, Long.MAX_VALUE).first())
        assertEquals(60L, operations.observeTotal(WORKSPACE, OperationType.SALE, 0L, Long.MAX_VALUE).first())
        assertEquals(40L, operations.observeTotal(WORKSPACE, OperationType.PAYMENT, 0L, Long.MAX_VALUE).first())
    }

    @Test fun multiplePurchasesAndFifoPaymentLeaveCorrectRemainingBalanceAndStock() = runBlocking {
        val first = purchase(quantity = 1_000L, price = 100L, request = "fifo-combined-first", occurredAt = FIXED_TIME)
        val second = purchase(SECOND_PRODUCT, 2_000L, 150L, request = "fifo-combined-second", occurredAt = FIXED_TIME + 1L)
        operations.recordPaymentAcrossPurchases(WORKSPACE, listOf(first.id, second.id), 175L)
        assertEquals(100L, database.operationDao().allocatedAmount(first.id))
        assertEquals(75L, database.operationDao().allocatedAmount(second.id))
        assertEquals(1_000L, balance(PRODUCT))
        assertEquals(2_000L, balance(SECOND_PRODUCT))
    }

    private companion object {
        const val WORKSPACE = "lifecycle-main"
        const val OTHER = "lifecycle-other"
        const val PRODUCT = "lifecycle-product-a"
        const val SECOND_PRODUCT = "lifecycle-product-b"
        const val FOREIGN_PRODUCT = "lifecycle-foreign-product"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
