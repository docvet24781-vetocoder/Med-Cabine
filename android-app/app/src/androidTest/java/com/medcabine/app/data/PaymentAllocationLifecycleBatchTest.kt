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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Payment allocation lifecycle scenarios using real Room transactions and persisted purchase rows.
 */
@RunWith(AndroidJUnit4::class)
class PaymentAllocationLifecycleBatchTest {
    private lateinit var db: MedCabineDatabase
    private lateinit var repository: OperationRepository
    private var sequence = 0

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        workspace(SOURCE)
        workspace(OTHER)
        product(SOURCE, PRODUCT)
        product(OTHER, OTHER_PRODUCT)
        repository = OperationRepository(db, db.operationDao(), db.productDao()) { NOW }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    private suspend fun workspace(id: String) {
        db.workspaceDao().insert(
            WorkspaceEntity(id, id, "wallet", "emerald", "DZD", NOW, NOW)
        )
    }

    private suspend fun product(workspaceId: String, id: String) {
        db.productDao().insertProduct(
            ProductEntity(id, workspaceId, id, null, "unit", null, null, NOW, NOW)
        )
    }

    private suspend fun purchase(
        workspaceId: String = SOURCE,
        amount: Long = 1_000L,
        productId: String = PRODUCT
    ): String {
        val row = repository.recordPurchase(
            workspaceId,
            listOf(PurchaseLineDraft(productId, 1_000L, amount)),
            occurredAt = NOW + (++sequence),
            requestId = "payment-purchase-$sequence"
        )
        return row.id
    }

    @Test
    fun paymentRejectsBlankWorkspace() = runBlocking {
        val p = purchase()
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(" ", listOf(p), 100L) }.isFailure)
    }

    @Test
    fun paymentRejectsEmptyPurchaseSelection() = runBlocking {
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, emptyList(), 100L) }.isFailure)
    }

    @Test
    fun paymentRejectsBlankPurchaseIdentifier() = runBlocking {
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(" "), 100L) }.isFailure)
    }

    @Test
    fun paymentRejectsDuplicatePurchaseIdentifiers() = runBlocking {
        val p = purchase()
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p, p), 100L) }.isFailure)
    }

    @Test
    fun paymentRejectsZeroAmount() = runBlocking {
        val p = purchase()
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 0L) }.isFailure)
    }

    @Test
    fun paymentRejectsNegativeAmount() = runBlocking {
        val p = purchase()
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), -1L) }.isFailure)
    }

    @Test
    fun paymentRejectsInvalidDate() = runBlocking {
        val p = purchase()
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 100L, occurredAt = 0L) }.isFailure)
    }

    @Test
    fun paymentRejectsNoteAboveMaximumLength() = runBlocking {
        val p = purchase()
        assertTrue(runCatching {
            repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 100L, note = "n".repeat(2_001))
        }.isFailure)
    }

    @Test
    fun paymentRejectsUnknownPurchaseWithoutWritingPayment() = runBlocking {
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf("missing"), 100L) }.isFailure)
        assertEquals(0, db.operationDao().observePage(SOURCE, 50, 0).first().size)
    }

    @Test
    fun paymentRejectsPurchaseFromAnotherWorkspace() = runBlocking {
        val foreign = purchase(OTHER, 1_000L, OTHER_PRODUCT)
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(foreign), 100L) }.isFailure)
        assertEquals(0, db.operationDao().observePage(SOURCE, 50, 0).first().size)
    }

    @Test
    fun paymentRejectsAmountAboveOutstandingAndDoesNotPersist() = runBlocking {
        val p = purchase(amount = 500L)
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 501L) }.isFailure)
        assertEquals(0, db.operationDao().observePage(SOURCE, 50, 0).first().count { row -> row.operationType == OperationType.PAYMENT.name })
    }

    @Test
    fun exactPaymentSettlesSinglePurchase() = runBlocking {
        val p = purchase(amount = 700L)
        val payment = repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 700L)
        val allocations = db.operationDao().getPaymentAllocationsForOperation(SOURCE, payment.id)
        assertEquals(1, allocations.size)
        assertEquals(700L, allocations.single().amountMinor)
        assertEquals(p, allocations.single().purchaseOperationId)
    }

    @Test
    fun partialPaymentLeavesCorrectOutstandingAmount() = runBlocking {
        val p = purchase(amount = 1_000L)
        val payment = repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 350L)
        assertEquals(350L, db.operationDao().getPaymentAllocationsForOperation(SOURCE, payment.id).single().amountMinor)
        val next = repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 650L)
        assertEquals(650L, db.operationDao().getPaymentAllocationsForOperation(SOURCE, next.id).single().amountMinor)
    }

    @Test
    fun multiPurchasePaymentAllocatesOldestPurchaseFirst() = runBlocking {
        val oldest = purchase(amount = 400L)
        val newest = purchase(amount = 900L)
        val payment = repository.recordPaymentAcrossPurchases(SOURCE, listOf(newest, oldest), 600L)
        val allocations = db.operationDao().getPaymentAllocationsForOperation(SOURCE, payment.id)
        assertEquals(2, allocations.size)
        assertEquals(400L, allocations.single { it.purchaseOperationId == oldest }.amountMinor)
        assertEquals(200L, allocations.single { it.purchaseOperationId == newest }.amountMinor)
    }

    @Test
    fun multiPurchasePaymentDoesNotOverAllocateSelectedPurchases() = runBlocking {
        val first = purchase(amount = 250L)
        val second = purchase(amount = 750L)
        val payment = repository.recordPaymentAcrossPurchases(SOURCE, listOf(first, second), 500L)
        val allocations = db.operationDao().getPaymentAllocationsForOperation(SOURCE, payment.id)
        assertEquals(500L, allocations.sumOf { it.amountMinor })
        assertEquals(250L, allocations.single { it.purchaseOperationId == first }.amountMinor)
        assertEquals(250L, allocations.single { it.purchaseOperationId == second }.amountMinor)
    }

    @Test
    fun fullyPaidPurchaseCannotBeSelectedAgain() = runBlocking {
        val p = purchase(amount = 300L)
        repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 300L)
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 1L) }.isFailure)
    }

    @Test
    fun voidedPurchaseCannotReceivePayment() = runBlocking {
        val p = purchase(amount = 300L)
        db.operationDao().setVoided(SOURCE, p, true)
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 100L) }.isFailure)
    }

    @Test
    fun archivedWorkspaceCannotReceivePayment() = runBlocking {
        val p = purchase(amount = 300L)
        db.workspaceDao().archive(SOURCE, NOW + 1_000L)
        assertTrue(runCatching { repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 100L) }.isFailure)
    }

    @Test
    fun paymentNoteIsTrimmedBeforePersisting() = runBlocking {
        val p = purchase(amount = 500L)
        val payment = repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 100L, note = "  cash  ")
        assertEquals("cash", payment.note)
    }

    @Test
    fun voidingPaymentRestoresPurchaseOutstandingBalance() = runBlocking {
        val p = purchase(amount = 800L)
        val payment = repository.recordPaymentAcrossPurchases(SOURCE, listOf(p), 300L)
        repository.voidLinkedOperation(SOURCE, payment.id)
        assertTrue(db.operationDao().getById(SOURCE, payment.id)!!.isVoided)
        val balance = db.operationDao().getOpenPurchaseBalancesForFifo(SOURCE).single()
        assertEquals(p, balance.purchaseOperationId)
        assertEquals(800L, balance.outstandingAmountMinor)
    }

    @Test
    fun purchaseSaleAndPartialPaymentKeepStockAndOutstandingBalancesIndependent() = runBlocking {
        val purchaseId = purchase(amount = 1_000L)
        val saleRepository = SaleRepository(
            database = db,
            operationDao = db.operationDao(),
            productDao = db.productDao(),
            stockMovementDao = db.stockMovementDao()
        ) { NOW + 10L }

        val sale = saleRepository.recordSale(
            workspaceId = SOURCE,
            lines = listOf(SaleLineDraft(PRODUCT, 400L, 250L)),
            occurredAt = NOW + 20L,
            requestId = "purchase-sale-payment-integration"
        )
        assertEquals(600L, db.stockMovementDao().getBalance(SOURCE, PRODUCT))
        assertEquals(OperationType.SALE.name, sale.operationType)

        val payment = repository.recordPaymentAcrossPurchases(
            SOURCE,
            listOf(purchaseId),
            350L,
            occurredAt = NOW + 30L,
            note = "partial settlement"
        )
        val allocations = db.operationDao().getPaymentAllocationsForOperation(SOURCE, payment.id)
        assertEquals(350L, allocations.single().amountMinor)
        assertEquals(purchaseId, allocations.single().purchaseOperationId)

        val outstanding = db.operationDao().getOpenPurchaseBalancesForFifo(SOURCE).single()
        assertEquals(purchaseId, outstanding.purchaseOperationId)
        assertEquals(650L, outstanding.outstandingAmountMinor)
        assertEquals(600L, db.stockMovementDao().getBalance(SOURCE, PRODUCT))
        assertEquals(0, db.operationDao().observePage(OTHER, 50, 0).first().size)
    }

    @Test
    fun cancellingSaleRestoresStockWithoutChangingPurchasePaymentBalance() = runBlocking {
        val purchaseId = purchase(amount = 1_000L)
        val saleRepository = SaleRepository(
            database = db,
            operationDao = db.operationDao(),
            productDao = db.productDao(),
            stockMovementDao = db.stockMovementDao()
        ) { NOW + 10L }

        val sale = saleRepository.recordSale(
            workspaceId = SOURCE,
            lines = listOf(SaleLineDraft(PRODUCT, 400L, 250L)),
            occurredAt = NOW + 20L,
            requestId = "purchase-sale-cancel-payment-integration"
        )
        val payment = repository.recordPaymentAcrossPurchases(
            SOURCE,
            listOf(purchaseId),
            350L,
            occurredAt = NOW + 30L,
            note = "partial settlement"
        )

        assertEquals(600L, db.stockMovementDao().getBalance(SOURCE, PRODUCT))
        assertEquals(650L, db.operationDao().getOpenPurchaseBalancesForFifo(SOURCE).single().outstandingAmountMinor)

        val cancelled = saleRepository.cancelSale(SOURCE, sale.id)

        assertTrue(cancelled.isVoided)
        assertEquals(1_000L, db.stockMovementDao().getBalance(SOURCE, PRODUCT))
        assertEquals(650L, db.operationDao().getOpenPurchaseBalancesForFifo(SOURCE).single().outstandingAmountMinor)

        // A repeated cancellation must be a no-op: no second stock reversal or financial change.
        val replayedCancellation = saleRepository.cancelSale(SOURCE, sale.id)
        assertTrue(replayedCancellation.isVoided)
        assertEquals(1_000L, db.stockMovementDao().getBalance(SOURCE, PRODUCT))
        assertEquals(2, db.stockMovementDao().getBySourceOperation(SOURCE, sale.id).size)
        assertEquals(650L, db.operationDao().getOpenPurchaseBalancesForFifo(SOURCE).single().outstandingAmountMinor)
        val allocations = db.operationDao().getPaymentAllocationsForOperation(SOURCE, payment.id)
        assertEquals(350L, allocations.single().amountMinor)
        assertEquals(purchaseId, allocations.single().purchaseOperationId)
        assertEquals(true, db.operationDao().getById(SOURCE, sale.id)?.isVoided)
        assertEquals(0, db.operationDao().observePage(OTHER, 50, 0).first().size)
    }

    private companion object {
        const val SOURCE = "payment-source"
        const val OTHER = "payment-other"
        const val PRODUCT = "payment-product"
        const val OTHER_PRODUCT = "payment-other-product"
        const val NOW = 1_800_000_000_000L
    }

}
