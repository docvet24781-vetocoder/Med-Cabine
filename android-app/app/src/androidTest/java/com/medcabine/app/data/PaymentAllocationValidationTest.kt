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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaymentAllocationValidationTest {
    private lateinit var database: MedCabineDatabase
    private lateinit var repository: OperationRepository

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        database.workspaceDao().insert(workspace(SOURCE))
        database.productDao().insertProduct(product(SOURCE, PRODUCT))
        repository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao()
        ) { RECORDED_AT }
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun singlePaymentRejectsZeroDateWithoutCreatingRows() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected { repository.recordPayment(SOURCE, purchase.id, 500L, 0L) }
        assertEquals(1, operationCount())
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
    }

    @Test
    fun singlePaymentRejectsNegativeDateWithoutCreatingRows() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected { repository.recordPayment(SOURCE, purchase.id, 500L, -1L) }
        assertEquals(1, operationCount())
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
    }

    @Test
    fun singlePaymentRejectsZeroAmountWithoutCreatingRows() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected { repository.recordPayment(SOURCE, purchase.id, 0L, OCCURRED_AT) }
        assertEquals(1, operationCount())
    }

    @Test
    fun singlePaymentRejectsNegativeAmountWithoutCreatingRows() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected { repository.recordPayment(SOURCE, purchase.id, -1L, OCCURRED_AT) }
        assertEquals(1, operationCount())
    }

    @Test
    fun singlePaymentRejectsBlankWorkspaceId() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected { repository.recordPayment(" ", purchase.id, 500L, OCCURRED_AT) }
        assertEquals(1, operationCount())
    }

    @Test
    fun singlePaymentRejectsBlankPurchaseId() = runBlocking {
        purchase(2_000L)
        assertRejected { repository.recordPayment(SOURCE, " ", 500L, OCCURRED_AT) }
        assertEquals(1, operationCount())
    }

    @Test
    fun singlePaymentRejectsUnknownWorkspace() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected { repository.recordPayment("missing-workspace", purchase.id, 500L, OCCURRED_AT) }
        assertEquals(1, operationCount())
    }

    @Test
    fun singlePaymentRejectsPurchaseFromAnotherWorkspace() = runBlocking {
        database.workspaceDao().insert(workspace(OTHER))
        database.productDao().insertProduct(product(OTHER, "other-product"))
        val foreignPurchase = repository.recordPurchase(
            OTHER, listOf(PurchaseLineDraft("other-product", 1_000L, 2_000L)), OCCURRED_AT
        )
        assertRejected { repository.recordPayment(SOURCE, foreignPurchase.id, 500L, OCCURRED_AT) }
        assertEquals(0, operationCount(SOURCE))
        assertEquals(1, operationCount(OTHER))
    }

    @Test
    fun singlePaymentCannotBeAllocatedToAnExpense() = runBlocking {
        val expense = repository.recordExpense(SOURCE, 2_000L, OCCURRED_AT, "not a purchase")
        assertRejected { repository.recordPayment(SOURCE, expense.id, 500L, OCCURRED_AT + 1) }
        assertEquals(1, operationCount(SOURCE))
    }

    @Test
    fun singlePaymentCannotBeAllocatedToAVoidedPurchase() = runBlocking {
        val purchase = purchase(2_000L)
        repository.voidPurchase(SOURCE, purchase.id)
        assertRejected { repository.recordPayment(SOURCE, purchase.id, 500L, OCCURRED_AT + 1) }
        assertEquals(1, database.operationDao().getById(SOURCE, purchase.id)?.let { if (it.isVoided) 1 else 0 })
    }

    @Test
    fun singlePaymentRejectsAmountAboveOutstandingBalance() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected { repository.recordPayment(SOURCE, purchase.id, 2_001L, OCCURRED_AT) }
        assertEquals(0L, database.operationDao().allocatedAmount(purchase.id))
        assertEquals(1, operationCount())
    }

    @Test
    fun singlePaymentAcceptsExactOutstandingBalance() = runBlocking {
        val purchase = purchase(2_000L)
        val payment = repository.recordPayment(SOURCE, purchase.id, 2_000L, OCCURRED_AT + 1)
        assertEquals(2_000L, payment.amountMinor)
        assertEquals(2_000L, database.operationDao().allocatedAmount(purchase.id))
        assertTrue(repository.observeOpenPurchaseBalances(SOURCE).first().isEmpty())
        val settledBalance = repository.observePurchaseBalances(SOURCE).first().single()
        assertEquals(2_000L, settledBalance.paidAmountMinor)
        assertEquals(0L, settledBalance.outstandingAmountMinor)
    }

    @Test
    fun singlePartialPaymentLeavesExactRemainingBalance() = runBlocking {
        val purchase = purchase(2_000L)
        repository.recordPayment(SOURCE, purchase.id, 650L, OCCURRED_AT + 1)
        val balance = repository.observePurchaseBalances(SOURCE).first().single()
        assertEquals(650L, balance.paidAmountMinor)
        assertEquals(1_350L, balance.outstandingAmountMinor)
    }

    @Test
    fun consecutivePartialPaymentsAccumulateWithoutExceedingPurchaseTotal() = runBlocking {
        val purchase = purchase(2_000L)
        repository.recordPayment(SOURCE, purchase.id, 700L, OCCURRED_AT + 1)
        repository.recordPayment(SOURCE, purchase.id, 800L, OCCURRED_AT + 2)
        val balance = repository.observePurchaseBalances(SOURCE).first().single()
        assertEquals(1_500L, balance.paidAmountMinor)
        assertEquals(500L, balance.outstandingAmountMinor)
    }

    @Test
    fun fullyPaidPurchaseRejectsAnyAdditionalPayment() = runBlocking {
        val purchase = purchase(2_000L)
        repository.recordPayment(SOURCE, purchase.id, 2_000L, OCCURRED_AT + 1)
        assertRejected { repository.recordPayment(SOURCE, purchase.id, 1L, OCCURRED_AT + 2) }
        assertEquals(2_000L, database.operationDao().allocatedAmount(purchase.id))
        assertEquals(2, operationCount())
    }

    @Test
    fun multiPurchasePaymentRejectsEmptySelection() = runBlocking {
        assertRejected { repository.recordPaymentAcrossPurchases(SOURCE, emptyList(), 500L, OCCURRED_AT) }
        assertEquals(0, operationCount())
    }

    @Test
    fun multiPurchasePaymentRejectsDuplicatePurchaseIds() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(purchase.id, purchase.id), 500L, OCCURRED_AT + 1
            )
        }
        assertEquals(1, operationCount())
    }

    @Test
    fun multiPurchasePaymentRejectsBlankPurchaseReference() = runBlocking {
        purchase(2_000L)
        assertRejected {
            repository.recordPaymentAcrossPurchases(SOURCE, listOf(" "), 500L, OCCURRED_AT + 1)
        }
        assertEquals(1, operationCount())
    }

    @Test
    fun multiPurchasePaymentRejectsZeroAmount() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected {
            repository.recordPaymentAcrossPurchases(SOURCE, listOf(purchase.id), 0L, OCCURRED_AT + 1)
        }
        assertEquals(1, operationCount())
    }

    @Test
    fun multiPurchasePaymentRejectsTotalAboveCombinedOutstandingBalance() = runBlocking {
        val first = purchase(1_000L, OCCURRED_AT)
        val second = purchase(1_500L, OCCURRED_AT + 1)
        assertRejected {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(first.id, second.id), 2_501L, OCCURRED_AT + 2
            )
        }
        assertEquals(0L, database.operationDao().allocatedAmount(first.id))
        assertEquals(0L, database.operationDao().allocatedAmount(second.id))
        assertEquals(2, operationCount())
    }

    @Test
    fun multiPurchasePaymentAllocatesOldestPurchaseFirst() = runBlocking {
        val oldest = purchase(1_000L, OCCURRED_AT)
        val newest = purchase(1_500L, OCCURRED_AT + 10)
        val payment = repository.recordPaymentAcrossPurchases(
            SOURCE, listOf(newest.id, oldest.id), 1_200L, OCCURRED_AT + 20
        )
        val allocations = repository.getPaymentAllocationDetails(SOURCE, payment.id)
        assertEquals(2, allocations.size)
        assertEquals(oldest.id, allocations[0].purchaseOperationId)
        assertEquals(1_000L, allocations[0].allocatedAmountMinor)
        assertEquals(newest.id, allocations[1].purchaseOperationId)
        assertEquals(200L, allocations[1].allocatedAmountMinor)
    }

    @Test
    fun multiPurchasePartialAllocationLeavesCorrectBalanceOnEachPurchase() = runBlocking {
        val first = purchase(1_000L, OCCURRED_AT)
        val second = purchase(1_500L, OCCURRED_AT + 10)
        repository.recordPaymentAcrossPurchases(
            SOURCE, listOf(first.id, second.id), 1_200L, OCCURRED_AT + 20
        )
        val balances = repository.observePurchaseBalances(SOURCE).first().associateBy { it.purchaseOperationId }
        assertEquals(0L, balances.getValue(first.id).outstandingAmountMinor)
        assertEquals(1_300L, balances.getValue(second.id).outstandingAmountMinor)
    }

    @Test
    fun multiPurchasePaymentRejectsSelectionContainingFullyPaidPurchase() = runBlocking {
        val paid = purchase(1_000L, OCCURRED_AT)
        val open = purchase(1_500L, OCCURRED_AT + 10)
        repository.recordPayment(SOURCE, paid.id, 1_000L, OCCURRED_AT + 20)
        assertRejected {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(paid.id, open.id), 500L, OCCURRED_AT + 30
            )
        }
        assertEquals(0L, database.operationDao().allocatedAmount(open.id))
    }


    @Test
    fun multiPurchasePaymentRejectsBlankWorkspaceWithoutCreatingRows() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected {
            repository.recordPaymentAcrossPurchases(" ", listOf(purchase.id), 500L, OCCURRED_AT + 1)
        }
        assertEquals(1, operationCount())
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
    }

    @Test
    fun multiPurchasePaymentRejectsUnknownWorkspaceWithoutCreatingRows() = runBlocking {
        val purchase = purchase(2_000L)
        assertRejected {
            repository.recordPaymentAcrossPurchases("missing-workspace", listOf(purchase.id), 500L, OCCURRED_AT + 1)
        }
        assertEquals(1, operationCount())
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
    }

    @Test
    fun multiPurchasePaymentRejectsForeignWorkspacePurchaseWithoutPartialWrites() = runBlocking {
        database.workspaceDao().insert(workspace(OTHER))
        database.productDao().insertProduct(product(OTHER, "other-product"))
        val local = purchase(1_000L)
        val foreign = repository.recordPurchase(
            OTHER, listOf(PurchaseLineDraft("other-product", 1_000L, 1_000L)), OCCURRED_AT + 1
        )
        assertRejected {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(local.id, foreign.id), 1_500L, OCCURRED_AT + 2
            )
        }
        assertEquals(0L, database.operationDao().allocatedAmount(local.id))
        assertEquals(0L, database.operationDao().allocatedAmount(foreign.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'",
            bind = { it.bindText(1, SOURCE) }
        ))
    }

    @Test
    fun multiPurchasePaymentRejectsVoidedPurchaseWithoutAllocatingToOtherSelection() = runBlocking {
        val voided = purchase(1_000L, OCCURRED_AT)
        val active = purchase(1_500L, OCCURRED_AT + 10)
        repository.voidPurchase(SOURCE, voided.id)
        assertRejected {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(voided.id, active.id), 500L, OCCURRED_AT + 20
            )
        }
        assertEquals(0L, database.operationDao().allocatedAmount(active.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
            bind = { it.bindText(1, SOURCE) }
        ))
    }

    @Test
    fun multiPurchasePaymentAllocatesOldestPartiallyPaidBalanceBeforeNewerPurchase() = runBlocking {
        val oldest = purchase(1_000L, OCCURRED_AT)
        val newest = purchase(1_500L, OCCURRED_AT + 10)
        repository.recordPayment(SOURCE, oldest.id, 400L, OCCURRED_AT + 15)
        val payment = repository.recordPaymentAcrossPurchases(
            SOURCE, listOf(newest.id, oldest.id), 800L, OCCURRED_AT + 20
        )
        val allocations = repository.getPaymentAllocationDetails(SOURCE, payment.id)
        assertEquals(2, allocations.size)
        assertEquals(oldest.id, allocations[0].purchaseOperationId)
        assertEquals(600L, allocations[0].allocatedAmountMinor)
        assertEquals(newest.id, allocations[1].purchaseOperationId)
        assertEquals(200L, allocations[1].allocatedAmountMinor)
        val balances = repository.observePurchaseBalances(SOURCE).first().associateBy { it.purchaseOperationId }
        assertEquals(0L, balances.getValue(oldest.id).outstandingAmountMinor)
        assertEquals(1_300L, balances.getValue(newest.id).outstandingAmountMinor)
    }

    private suspend fun purchase(amountMinor: Long, occurredAt: Long = OCCURRED_AT) =
        repository.recordPurchase(
            workspaceId = SOURCE,
            lines = listOf(PurchaseLineDraft(PRODUCT, 1_000L, amountMinor)),
            occurredAt = occurredAt,
            requestId = "purchase-${nextPurchaseId++}"
        )

    private suspend fun operationCount(workspaceId: String = SOURCE): Int =
        repository.observeOperations(workspaceId).first().size

    private suspend fun assertRejected(block: suspend () -> Any) {
        val failure = runCatching { block() }.exceptionOrNull()
        assertNotNull("Expected this invalid payment request to be rejected", failure)
    }

    private fun workspace(id: String) = WorkspaceEntity(
        id = id, name = id, iconKey = "wallet", colorKey = "green",
        currencyCode = "DZD", createdAt = RECORDED_AT, updatedAt = RECORDED_AT
    )

    private fun product(workspaceId: String, id: String) = ProductEntity(
        id = id, workspaceId = workspaceId, name = id, internalCode = null,
        unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
        createdAt = RECORDED_AT, updatedAt = RECORDED_AT
    )

    private var nextPurchaseId = 1

    private companion object {
        const val SOURCE = "payment-validation-source"
        const val OTHER = "payment-validation-other"
        const val PRODUCT = "payment-validation-product"
        const val OCCURRED_AT = 1_800_000_000_000L
        const val RECORDED_AT = 1_800_000_100_000L
    }
}
