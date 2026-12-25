package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaymentAllocationRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = OperationRepository(
        database,
        database.operationDao(),
        database.productDao()
    ) { RECORDED_AT }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun partialAndFinalPaymentsUpdateBalanceWithoutCountingAsPurchases() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("product-1", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE,
            listOf(PurchaseLineDraft(product.id, 1_000L, 10_000L)),
            occurredAt = PURCHASE_AT
        )

        val firstPayment = repository.recordPayment(
            WORKSPACE, purchase.id, 3_500L, PAYMENT_AT, "Acompte"
        )
        assertEquals(OperationType.PAYMENT.name, firstPayment.operationType)
        assertEquals(3_500L, firstPayment.amountMinor)

        val partial = repository.observeOpenPurchaseBalances(WORKSPACE).first().single()
        assertEquals(purchase.id, partial.purchaseOperationId)
        assertEquals(10_000L, partial.purchaseAmountMinor)
        assertEquals(3_500L, partial.paidAmountMinor)
        assertEquals(6_500L, partial.outstandingAmountMinor)

        assertEquals(
            10_000L,
            repository.observeTotal(WORKSPACE, OperationType.PURCHASE, 0L, Long.MAX_VALUE).first()
        )
        assertEquals(
            3_500L,
            repository.observeTotal(WORKSPACE, OperationType.PAYMENT, 0L, Long.MAX_VALUE).first()
        )

        repository.recordPayment(WORKSPACE, purchase.id, 6_500L, PAYMENT_AT + 1L)
        assertTrue(repository.observeOpenPurchaseBalances(WORKSPACE).first().isEmpty())
        val retainedPaidPurchase = repository.observePurchaseBalances(WORKSPACE).first().single()
        assertEquals(purchase.id, retainedPaidPurchase.purchaseOperationId)
        assertEquals(10_000L, retainedPaidPurchase.paidAmountMinor)
        assertEquals(0L, retainedPaidPurchase.outstandingAmountMinor)
        assertEquals(10_000L, database.operationDao().allocatedAmount(purchase.id))
    }

    @Test
    fun rejectsOverpaymentAndForeignWorkspacePurchaseWithoutPartialWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val product = seedProduct("product-local", WORKSPACE)
        val foreignProduct = seedProduct("product-foreign", OTHER_WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L))
        )
        val foreignPurchase = repository.recordPurchase(
            OTHER_WORKSPACE, listOf(PurchaseLineDraft(foreignProduct.id, 1_000L, 9_000L))
        )

        val overpayment = runCatching {
            repository.recordPayment(WORKSPACE, purchase.id, 2_001L, PAYMENT_AT)
        }.exceptionOrNull()
        assertNotNull(overpayment)

        val foreignAllocation = runCatching {
            repository.recordPayment(WORKSPACE, foreignPurchase.id, 100L, PAYMENT_AT)
        }.exceptionOrNull()
        assertNotNull(foreignAllocation)

        assertEquals(
            0,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(
            0,
            database.readInt("SELECT COUNT(*) FROM payment_allocations")
        )
        val remaining = repository.observeOpenPurchaseBalances(WORKSPACE).first().single()
        assertEquals(2_000L, remaining.outstandingAmountMinor)
    }

    @Test
    fun concurrentPurchaseCancellationAndPaymentCannotCommitInAnInvalidOrder() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("payment-cancel-race-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE,
            listOf(PurchaseLineDraft(product.id, 2_000L, 350L)),
            occurredAt = PURCHASE_AT,
            requestId = "payment-cancel-race-purchase"
        )
        // Separate gates force the race to be protected by the shared Room writer transaction.
        val cancellationRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(2L),
            now = { RECORDED_AT }
        )
        val start = CompletableDeferred<Unit>()

        val cancellationAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { cancellationRepository.voidPurchase(WORKSPACE, purchase.id) }
        }
        val paymentAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { repository.recordPayment(WORKSPACE, purchase.id, 400L, PAYMENT_AT) }
        }
        start.complete(Unit)

        val cancellation = cancellationAttempt.await()
        val payment = paymentAttempt.await()
        assertTrue(
            "Exactly one of cancellation or payment may commit first.",
            cancellation.isSuccess.xor(payment.isSuccess)
        )

        val storedPurchase = database.operationDao().getById(WORKSPACE, purchase.id)
        assertNotNull(storedPurchase)
        val paymentCount = database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
            bind = { it.bindText(1, WORKSPACE) }
        )
        val allocationCount = database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND purchaseOperationId = ?",
            bind = {
                it.bindText(1, WORKSPACE)
                it.bindText(2, purchase.id)
            }
        )
        val reversalCount = database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, purchase.id) }
        )

        if (payment.isSuccess) {
            assertTrue("A committed payment must keep its purchase active.", storedPurchase!!.isVoided.not())
            assertTrue("Cancellation must be rejected when a payment is active.",
                cancellation.exceptionOrNull()?.message.orEmpty().contains("active linked payments"))
            assertEquals(1, paymentCount)
            assertEquals(1, allocationCount)
            assertEquals(0, reversalCount)
            assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(400L, database.operationDao().allocatedAmount(purchase.id))
            val balance = repository.observePurchaseBalances(WORKSPACE).first().single()
            assertEquals(400L, balance.paidAmountMinor)
            assertEquals(300L, balance.outstandingAmountMinor)
        } else {
            assertTrue("A committed cancellation must leave the purchase voided.", storedPurchase!!.isVoided)
            assertTrue("Payment must reject a cancelled purchase.",
                payment.exceptionOrNull()?.message.orEmpty().contains("valid purchase"))
            assertEquals(0, paymentCount)
            assertEquals(0, allocationCount)
            assertEquals(1, reversalCount)
            assertEquals(0L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
            assertEquals(0L, database.operationDao().allocatedAmount(purchase.id))
            assertTrue(repository.observePurchaseBalances(WORKSPACE).first().isEmpty())
        }

        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ? AND sourceOperationId = ? AND movementType = 'PURCHASE'",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, purchase.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND purchaseOperationId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, purchase.id) }
        ))
    }

    @Test
    fun concurrentMultiPurchasePaymentsCannotOverAllocateSharedPurchaseBalances() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("concurrent-multi-payment-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 4_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 4_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val firstRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(2L),
            now = { RECORDED_AT }
        )
        val secondRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(3L),
            now = { RECORDED_AT }
        )
        val selectedPurchases = listOf(oldest.id, newest.id)
        val start = CompletableDeferred<Unit>()

        val firstAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                firstRepository.recordPaymentAcrossPurchases(
                    WORKSPACE, selectedPurchases, 6_000L, PAYMENT_AT, "Concurrent payment A"
                )
            }
        }
        val secondAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.recordPaymentAcrossPurchases(
                    WORKSPACE, selectedPurchases, 6_000L, PAYMENT_AT + 1L, "Concurrent payment B"
                )
            }
        }
        start.complete(Unit)

        val firstResult = firstAttempt.await()
        val secondResult = secondAttempt.await()
        assertTrue(
            "Only one concurrent payment may consume the shared 8,000 minor-unit balance.",
            firstResult.isSuccess.xor(secondResult.isSuccess)
        )

        val paymentCount = database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
            bind = { it.bindText(1, WORKSPACE) }
        )
        val allocationCount = database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE) }
        )
        val allocatedTotal = database.readLong(
            "SELECT COALESCE(SUM(amountMinor), 0) FROM payment_allocations WHERE workspaceId = ?",
            bind = { it.bindText(1, WORKSPACE) }
        )
        assertEquals(1, paymentCount)
        assertEquals(2, allocationCount)
        assertEquals(6_000L, allocatedTotal)
        assertEquals(4_000L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(2_000L, database.operationDao().allocatedAmount(newest.id))

        val balances = repository.observePurchaseBalances(WORKSPACE).first().associateBy {
            it.purchaseOperationId
        }
        assertEquals(0L, balances.getValue(oldest.id).outstandingAmountMinor)
        assertEquals(2_000L, balances.getValue(newest.id).outstandingAmountMinor)
        assertEquals(6_000L, balances.values.sumOf { it.paidAmountMinor })
        assertEquals(2_000L, balances.values.sumOf { it.outstandingAmountMinor })
        assertEquals(8_000L, balances.values.sumOf { it.purchaseAmountMinor })
    }

    @Test
    fun concurrentMultiPurchasePaymentCorrectionAndVoidCannotBothCommit() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("concurrent-payment-correction-void-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val original = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT, "Original multi-purchase payment"
        )
        val correctionRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(4L),
            now = { RECORDED_AT }
        )
        val voidRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(5L),
            now = { RECORDED_AT }
        )
        val start = CompletableDeferred<Unit>()

        val correctionAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                correctionRepository.updatePayment(
                    WORKSPACE, original.id, 7_000L, PAYMENT_AT + 2L, "Concurrent correction"
                )
            }
        }
        val voidAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { voidRepository.voidLinkedOperation(WORKSPACE, original.id) }
        }
        start.complete(Unit)

        val correction = correctionAttempt.await()
        val voiding = voidAttempt.await()
        assertTrue(
            "Correction and cancellation of the same payment must be mutually exclusive.",
            correction.isSuccess.xor(voiding.isSuccess)
        )

        val storedOriginal = database.operationDao().getById(WORKSPACE, original.id)
        assertNotNull(storedOriginal)
        assertTrue("The original payment must remain in audit history.", storedOriginal!!.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, original.id) }
        ))

        val correctionCount = database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT' AND note LIKE 'Correction of payment %' AND isVoided = 0",
            bind = { it.bindText(1, WORKSPACE) }
        )
        val activeAllocationTotal = database.readLong(
            """SELECT COALESCE(SUM(a.amountMinor), 0)
               FROM payment_allocations a
               INNER JOIN operations o ON o.workspaceId = a.workspaceId AND o.id = a.paymentOperationId
               WHERE a.workspaceId = ? AND o.operationType = 'PAYMENT' AND o.isVoided = 0""",
            bind = { it.bindText(1, WORKSPACE) }
        )

        if (correction.isSuccess) {
            assertEquals(1, correctionCount)
            assertEquals(7_000L, activeAllocationTotal)
            assertEquals(7_000L, correction.getOrThrow().amountMinor)
            assertEquals(5_000L, database.operationDao().allocatedAmount(oldest.id))
            assertEquals(2_000L, database.operationDao().allocatedAmount(newest.id))
            assertTrue(
                "A correction committed first must make the competing void reject the already-voided original.",
                voiding.exceptionOrNull()?.message.orEmpty().contains("already voided")
            )
        } else {
            assertEquals(0, correctionCount)
            assertEquals(0L, activeAllocationTotal)
            assertTrue(
                "A void committed first must make correction reject the inactive payment.",
                correction.exceptionOrNull()?.message.orEmpty().contains("active payment")
            )
            assertEquals(0L, database.operationDao().allocatedAmount(oldest.id))
            assertEquals(0L, database.operationDao().allocatedAmount(newest.id))
        }

        val balances = repository.observePurchaseBalances(WORKSPACE).first().associateBy {
            it.purchaseOperationId
        }
        assertEquals(8_000L, balances.values.sumOf { it.purchaseAmountMinor })
        assertEquals(activeAllocationTotal, balances.values.sumOf { it.paidAmountMinor })
        assertEquals(8_000L - activeAllocationTotal, balances.values.sumOf { it.outstandingAmountMinor })
    }

    @Test
    fun concurrentMultiPurchasePaymentCorrectionAndNewPaymentCannotOverAllocateBalances() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("concurrent-correction-new-payment-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val original = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 4_000L, PAYMENT_AT, "Original payment"
        )
        val correctionRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(6L),
            now = { RECORDED_AT }
        )
        val newPaymentRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(7L),
            now = { RECORDED_AT }
        )
        val selected = listOf(oldest.id, newest.id)
        val start = CompletableDeferred<Unit>()

        val correctionAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                correctionRepository.updatePayment(
                    WORKSPACE, original.id, 7_000L, PAYMENT_AT + 2L, "Concurrent correction"
                )
            }
        }
        val newPaymentAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                newPaymentRepository.recordPaymentAcrossPurchases(
                    WORKSPACE, selected, 2_000L, PAYMENT_AT + 3L, "Concurrent new payment"
                )
            }
        }
        start.complete(Unit)

        val correction = correctionAttempt.await()
        val newPayment = newPaymentAttempt.await()
        assertTrue(
            "A 7,000 correction and a competing 2,000 payment cannot both consume an 8,000 balance.",
            correction.isSuccess.xor(newPayment.isSuccess)
        )

        val storedOriginal = database.operationDao().getById(WORKSPACE, original.id)
        assertNotNull(storedOriginal)
        val activePayments = database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT' AND isVoided = 0",
            bind = { it.bindText(1, WORKSPACE) }
        )
        val activeAllocationTotal = database.readLong(
            """SELECT COALESCE(SUM(a.amountMinor), 0)
               FROM payment_allocations a
               INNER JOIN operations o ON o.workspaceId = a.workspaceId AND o.id = a.paymentOperationId
               WHERE a.workspaceId = ? AND o.operationType = 'PAYMENT' AND o.isVoided = 0""",
            bind = { it.bindText(1, WORKSPACE) }
        )

        if (correction.isSuccess) {
            assertTrue("The replaced payment must remain in audit history as voided.", storedOriginal!!.isVoided)
            assertEquals(7_000L, correction.getOrThrow().amountMinor)
            assertEquals(1, activePayments)
            assertEquals(7_000L, activeAllocationTotal)
            assertTrue(
                "The competing payment must be rejected after correction consumes the balance.",
                newPayment.exceptionOrNull()?.message.orEmpty().contains("outstanding")
            )
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, original.id) }
            ))
        } else {
            assertTrue("A failed correction must roll back the original payment void.", storedOriginal!!.isVoided.not())
            assertEquals(2, activePayments)
            assertEquals(6_000L, activeAllocationTotal)
            assertTrue(
                "The correction must reject when the competing payment leaves insufficient balance.",
                correction.exceptionOrNull()?.message.orEmpty().contains("outstanding")
            )
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, original.id) }
            ))
            assertEquals(2_000L, newPayment.getOrThrow().amountMinor)
        }

        val balances = repository.observePurchaseBalances(WORKSPACE).first()
        assertEquals(8_000L, balances.sumOf { it.purchaseAmountMinor })
        assertEquals(activeAllocationTotal, balances.sumOf { it.paidAmountMinor })
        assertEquals(8_000L - activeAllocationTotal, balances.sumOf { it.outstandingAmountMinor })
        assertTrue(balances.all { it.paidAmountMinor in 0L..it.purchaseAmountMinor })
    }

    @Test
    fun concurrentMultiPurchasePaymentVoidRequestsCreateSingleAuditTransition() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("concurrent-payment-void-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT, "Payment to void"
        )
        val firstRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(8L),
            now = { RECORDED_AT }
        )
        val secondRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(9L),
            now = { RECORDED_AT }
        )
        val start = CompletableDeferred<Unit>()

        val firstAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { firstRepository.voidLinkedOperation(WORKSPACE, payment.id) }
        }
        val secondAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { secondRepository.voidLinkedOperation(WORKSPACE, payment.id) }
        }
        start.complete(Unit)

        val firstResult = firstAttempt.await()
        val secondResult = secondAttempt.await()
        assertTrue(
            "Concurrent void requests for one payment must produce exactly one successful transition.",
            firstResult.isSuccess.xor(secondResult.isSuccess)
        )
        val storedPayment = database.operationDao().getById(WORKSPACE, payment.id)
        assertNotNull(storedPayment)
        assertTrue(storedPayment!!.isVoided)
        assertEquals(
            2,
            database.readInt(
                "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, payment.id) }
            )
        )
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND id = ? AND operationType = 'PAYMENT' AND isVoided = 1",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, payment.id) }
            )
        )
        val losingAttempt = if (firstResult.isSuccess) secondResult else firstResult
        assertTrue(
            "The losing request must observe the already-voided payment.",
            losingAttempt.exceptionOrNull()?.message.orEmpty().contains("already voided")
        )
        assertEquals(0L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(0L, database.operationDao().allocatedAmount(newest.id))

        val balances = repository.observePurchaseBalances(WORKSPACE).first().associateBy {
            it.purchaseOperationId
        }
        assertEquals(5_000L, balances.getValue(oldest.id).outstandingAmountMinor)
        assertEquals(3_000L, balances.getValue(newest.id).outstandingAmountMinor)
        assertEquals(0L, balances.values.sumOf { it.paidAmountMinor })
        assertEquals(8_000L, balances.values.sumOf { it.outstandingAmountMinor })
        assertEquals(8_000L, balances.values.sumOf { it.purchaseAmountMinor })
    }

    @Test
    fun concurrentMultiPurchasePaymentVoidAndNewPaymentCannotOverAllocateBalances() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("concurrent-payment-void-new-payment-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val original = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT, "Original payment"
        )
        val voidRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(10L),
            now = { RECORDED_AT }
        )
        val newPaymentRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(11L),
            now = { RECORDED_AT }
        )
        val start = CompletableDeferred<Unit>()

        val voidAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching { voidRepository.voidLinkedOperation(WORKSPACE, original.id) }
        }
        val newPaymentAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                newPaymentRepository.recordPaymentAcrossPurchases(
                    WORKSPACE, listOf(newest.id), 3_000L,
                    PAYMENT_AT + 1L, "Concurrent replacement payment"
                )
            }
        }
        start.complete(Unit)

        val voidResult = voidAttempt.await()
        val newPaymentResult = newPaymentAttempt.await()
        assertTrue("The original payment void must complete.", voidResult.isSuccess)
        assertTrue(
            "A new payment that wins before the void must be rejected against the remaining 2,000 balance. " +
                "Actual result: " + newPaymentResult.exceptionOrNull()?.javaClass?.name + ": " +
                newPaymentResult.exceptionOrNull()?.message,
            newPaymentResult.isSuccess ||
                newPaymentResult.exceptionOrNull()?.message.orEmpty().contains("exceed")
        )

        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(
            2,
            database.readInt(
                "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, original.id) }
            )
        )
        val activePaymentTotal = database.readLong(
            """SELECT COALESCE(SUM(a.amountMinor), 0)
               FROM payment_allocations a
               INNER JOIN operations o ON o.workspaceId = a.workspaceId AND o.id = a.paymentOperationId
               WHERE a.workspaceId = ? AND o.operationType = 'PAYMENT' AND o.isVoided = 0""",
            bind = { it.bindText(1, WORKSPACE) }
        )
        val activePaymentCount = database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT' AND isVoided = 0",
            bind = { it.bindText(1, WORKSPACE) }
        )
        if (newPaymentResult.isSuccess) {
            assertEquals(1, activePaymentCount)
            assertEquals(3_000L, activePaymentTotal)
            val newPayment = newPaymentResult.getOrThrow()
            assertEquals(3_000L, newPayment.amountMinor)
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, newPayment.id) }
            ))
            assertEquals(0L, database.operationDao().allocatedAmount(oldest.id))
            assertEquals(3_000L, database.operationDao().allocatedAmount(newest.id))
        } else {
            assertEquals(0, activePaymentCount)
            assertEquals(0L, activePaymentTotal)
            assertEquals(0L, database.operationDao().allocatedAmount(oldest.id))
            assertEquals(0L, database.operationDao().allocatedAmount(newest.id))
        }

        val balances = repository.observePurchaseBalances(WORKSPACE).first().associateBy {
            it.purchaseOperationId
        }
        assertEquals(8_000L, balances.values.sumOf { it.purchaseAmountMinor })
        assertEquals(activePaymentTotal, balances.values.sumOf { it.paidAmountMinor })
        assertEquals(8_000L - activePaymentTotal, balances.values.sumOf { it.outstandingAmountMinor })
        assertEquals(8_000L, balances.values.sumOf { it.paidAmountMinor + it.outstandingAmountMinor })
    }

    @Test
    fun correctingPartialPaymentReplacesItsActiveAllocationAndPreservesAuditHistory() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("payment-correction-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE,
            listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)),
            occurredAt = PURCHASE_AT
        )
        val original = repository.recordPayment(
            WORKSPACE, purchase.id, 700L, PAYMENT_AT, "Initial payment"
        )
        val otherPayment = repository.recordPayment(
            WORKSPACE, purchase.id, 400L, PAYMENT_AT + 1L, "Second payment"
        )

        val corrected = repository.updatePayment(
            WORKSPACE, original.id, 900L, PAYMENT_AT + 2L, "Corrected amount"
        )

        assertEquals(OperationType.PAYMENT.name, corrected.operationType)
        assertEquals(900L, corrected.amountMinor)
        assertTrue(corrected.note.orEmpty().startsWith("Correction of payment "))
        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(WORKSPACE, otherPayment.id)?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, corrected.id) }
        ))
        val balance = repository.observePurchaseBalances(WORKSPACE).first().single()
        assertEquals(1_300L, balance.paidAmountMinor)
        assertEquals(700L, balance.outstandingAmountMinor)
        assertEquals(1_300L, database.operationDao().allocatedAmount(purchase.id))
    }

    @Test
    fun failedPaymentCorrectionRollsBackOriginalVoidAndKeepsExistingBalance() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("payment-correction-overpay-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE,
            listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)),
            occurredAt = PURCHASE_AT
        )
        val original = repository.recordPayment(
            WORKSPACE, purchase.id, 700L, PAYMENT_AT, "Original"
        )
        repository.recordPayment(
            WORKSPACE, purchase.id, 900L, PAYMENT_AT + 1L, "Other active payment"
        )

        val failure = runCatching {
            repository.updatePayment(
                WORKSPACE, original.id, 1_200L, PAYMENT_AT + 2L, "Would exceed remaining balance"
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT' AND note LIKE 'Correction of payment %'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        val balance = repository.observePurchaseBalances(WORKSPACE).first().single()
        assertEquals(1_600L, balance.paidAmountMinor)
        assertEquals(400L, balance.outstandingAmountMinor)
        assertEquals(1_600L, database.operationDao().allocatedAmount(purchase.id))
    }

    @Test
    fun multiplePurchasePaymentAllocatesOldestFirstAndReconcilesExactly() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("fifo-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val middle = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)),
            occurredAt = PURCHASE_AT + 2L
        )

        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, middle.id, newest.id), 7_500L, PAYMENT_AT, "Combined supplier payment"
        )

        assertEquals(OperationType.PAYMENT.name, payment.operationType)
        assertEquals(7_500L, payment.amountMinor)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, payment.id) }
        ))
        assertEquals(7_500L, database.readLong(
            "SELECT COALESCE(SUM(amountMinor), 0) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, payment.id) }
        ))
        assertEquals(5_000L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(2_500L, database.operationDao().allocatedAmount(middle.id))
        assertEquals(0L, database.operationDao().allocatedAmount(newest.id))

        val balances = repository.observePurchaseBalances(WORKSPACE).first().associateBy {
            it.purchaseOperationId
        }
        assertEquals(0L, balances.getValue(oldest.id).outstandingAmountMinor)
        assertEquals(500L, balances.getValue(middle.id).outstandingAmountMinor)
        assertEquals(2_000L, balances.getValue(newest.id).outstandingAmountMinor)
    }

    @Test
    fun multiplePurchasePaymentRejectsAmountAboveAllOpenBalancesWithoutWrites() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("fifo-overpay-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val secondPurchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val secondPurchaseId = secondPurchase.id

        val failure = runCatching {
            repository.recordPaymentAcrossPurchases(WORKSPACE, listOf(oldest.id, secondPurchaseId), 8_001L, PAYMENT_AT)
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(0, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
        assertEquals(0L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(2, repository.observeOpenPurchaseBalances(WORKSPACE).first().size)
    }

    @Test
    fun multiplePurchasePaymentUsesOnlyTheSelectedWorkspace() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val localProduct = seedProduct("fifo-local-product", WORKSPACE)
        val foreignProduct = seedProduct("fifo-foreign-product", OTHER_WORKSPACE)
        val localPurchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(localProduct.id, 1_000L, 1_000L)),
            occurredAt = PURCHASE_AT
        )
        val foreignPurchase = repository.recordPurchase(
            OTHER_WORKSPACE, listOf(PurchaseLineDraft(foreignProduct.id, 1_000L, 9_000L)),
            occurredAt = PURCHASE_AT
        )

        val payment = repository.recordPaymentAcrossPurchases(WORKSPACE, listOf(localPurchase.id), 1_000L, PAYMENT_AT)

        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ? AND purchaseOperationId = ?",
            bind = {
                it.bindText(1, payment.id)
                it.bindText(2, localPurchase.id)
            }
        ))
        assertEquals(0L, database.operationDao().allocatedAmount(foreignPurchase.id))
        assertEquals(1, repository.observeOpenPurchaseBalances(OTHER_WORKSPACE).first().size)
    }

    @Test
    fun correctingMultiPurchasePaymentReallocatesFifoAndPreservesOriginalAllocations() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("fifo-correction-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val middle = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)),
            occurredAt = PURCHASE_AT + 2L
        )
        val original = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, middle.id, newest.id), 7_500L, PAYMENT_AT
        )

        val corrected = repository.updatePayment(
            WORKSPACE, original.id, 7_000L, PAYMENT_AT + 1L, "Corrected multi-payment"
        )

        assertEquals(true, database.operationDao().getById(WORKSPACE, original.id)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, corrected.id) }
        ))
        assertEquals(5_000L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(2_000L, database.operationDao().allocatedAmount(middle.id))
        assertEquals(0L, database.operationDao().allocatedAmount(newest.id))
        assertEquals(7_000L, database.readLong(
            "SELECT COALESCE(SUM(amountMinor), 0) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, corrected.id) }
        ))
    }


    @Test
    fun voidingMultiPurchasePaymentRestoresEveryBalanceAndPreservesAllAllocations() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("fifo-void-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT
        )

        val voided = repository.voidLinkedOperation(WORKSPACE, payment.id)

        assertTrue(voided.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, payment.id) }
        ))
        assertEquals(true, database.operationDao().getById(WORKSPACE, payment.id)?.isVoided)
        val balances = repository.observePurchaseBalances(WORKSPACE).first().associateBy {
            it.purchaseOperationId
        }
        assertEquals(5_000L, balances.getValue(oldest.id).outstandingAmountMinor)
        assertEquals(3_000L, balances.getValue(newest.id).outstandingAmountMinor)
        assertEquals(0L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(0L, database.operationDao().allocatedAmount(newest.id))
    }

    @Test
    fun voidingMultiPurchasePaymentRejectsCorruptAllocationWithoutVoidingPayment() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("fifo-corrupt-void-product", WORKSPACE)
        val first = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val second = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(first.id, second.id), 6_000L, PAYMENT_AT
        )
        val allocation = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)
            .single { it.purchaseOperationId == first.id }
        database.operationDao().updateAllocationAmount(
            WORKSPACE, payment.id, allocation.id, allocation.amountMinor + 1L
        )

        val failure = runCatching {
            repository.voidLinkedOperation(WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(WORKSPACE, payment.id)?.isVoided)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, payment.id) }
        ))
    }

    @Test
    fun paymentAllocationDetailsExposeEveryPurchaseInFifoOrderAndRemainAuditableAfterVoid() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("payment-history-detail-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT, "History breakdown"
        )

        val details = repository.getPaymentAllocationDetails(WORKSPACE, payment.id)

        assertEquals(listOf(oldest.id, newest.id), details.map { it.purchaseOperationId })
        assertEquals(listOf(5_000L, 3_000L), details.map { it.purchaseAmountMinor })
        assertEquals(listOf(5_000L, 1_000L), details.map { it.allocatedAmountMinor })
        assertEquals(6_000L, details.sumOf { it.allocatedAmountMinor })
        assertTrue(details.none { it.purchaseIsVoided })

        repository.voidLinkedOperation(WORKSPACE, payment.id)
        val retainedAuditDetails = repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        assertEquals(listOf(oldest.id, newest.id), retainedAuditDetails.map { it.purchaseOperationId })
        assertEquals(listOf(5_000L, 1_000L), retainedAuditDetails.map { it.allocatedAmountMinor })
    }

    @Test
    fun concurrentPaymentsAcrossIndependentRepositoriesCannotOverpayOnePurchase() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("concurrent-overpayment-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val firstRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(10L),
            now = { RECORDED_AT }
        )
        val secondRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(11L),
            now = { RECORDED_AT }
        )
        val start = CompletableDeferred<Unit>()

        val firstAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                firstRepository.recordPaymentAcrossPurchases(
                    WORKSPACE, listOf(purchase.id), 4_000L, PAYMENT_AT, "Concurrent payment A"
                )
            }
        }
        val secondAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondRepository.recordPaymentAcrossPurchases(
                    WORKSPACE, listOf(purchase.id), 4_000L, PAYMENT_AT + 1L, "Concurrent payment B"
                )
            }
        }
        start.complete(Unit)

        val first = firstAttempt.await()
        val second = secondAttempt.await()
        assertTrue(
            "Only one concurrent 4,000 payment may fit a 5,000 purchase.",
            first.isSuccess.xor(second.isSuccess)
        )
        val winningPayment = if (first.isSuccess) first.getOrThrow() else second.getOrThrow()
        val losingFailure = if (first.isFailure) first.exceptionOrNull() else second.exceptionOrNull()
        assertTrue(
            "The losing payment must be rejected because only 1,000 remains.",
            losingFailure?.message.orEmpty().contains("exceeds")
        )
        assertEquals(4_000L, winningPayment.amountMinor)
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(4_000L, database.operationDao().allocatedAmount(purchase.id))
        val balance = repository.observePurchaseBalances(WORKSPACE).first().single()
        assertEquals(5_000L, balance.purchaseAmountMinor)
        assertEquals(4_000L, balance.paidAmountMinor)
        assertEquals(1_000L, balance.outstandingAmountMinor)
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun concurrentCorrectionsOfSameMultiPurchasePaymentCreateSingleReplacement() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("concurrent-same-payment-correction-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val original = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT,
            "Original payment for competing corrections"
        )
        val firstCorrectionRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(10L),
            now = { RECORDED_AT }
        )
        val secondCorrectionRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(11L),
            now = { RECORDED_AT }
        )
        val start = CompletableDeferred<Unit>()

        val firstAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                firstCorrectionRepository.updatePayment(
                    WORKSPACE, original.id, 6_500L, PAYMENT_AT + 2L, "Correction A"
                )
            }
        }
        val secondAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                secondCorrectionRepository.updatePayment(
                    WORKSPACE, original.id, 7_000L, PAYMENT_AT + 3L, "Correction B"
                )
            }
        }
        start.complete(Unit)

        val first = firstAttempt.await()
        val second = secondAttempt.await()
        assertTrue(
            "Two concurrent corrections of one payment must not both commit.",
            first.isSuccess.xor(second.isSuccess)
        )
        val winner = if (first.isSuccess) first.getOrThrow() else second.getOrThrow()
        val loser = if (first.isFailure) first else second
        assertTrue(
            "The losing correction must observe that the original payment is no longer active.",
            loser.exceptionOrNull()?.message.orEmpty().contains("active payment")
        )

        val storedOriginal = database.operationDao().getById(WORKSPACE, original.id)
        assertNotNull(storedOriginal)
        assertTrue(storedOriginal!!.isVoided)
        assertEquals(
            "Original allocation rows must remain available for audit.",
            2,
            database.readInt(
                "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
                bind = { it.bindText(1, WORKSPACE); it.bindText(2, original.id) }
            )
        )
        assertEquals(
            1,
            database.readInt(
                """SELECT COUNT(*) FROM operations
                   WHERE workspaceId = ? AND operationType = 'PAYMENT'
                     AND note LIKE 'Correction of payment %' AND isVoided = 0""",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT' AND isVoided = 0",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE workspaceId = ? AND paymentOperationId = ?",
            bind = { it.bindText(1, WORKSPACE); it.bindText(2, winner.id) }
        ))
        val winnerAmount = winner.amountMinor
        assertTrue(winnerAmount == 6_500L || winnerAmount == 7_000L)
        assertEquals(winnerAmount, database.readLong(
            """SELECT COALESCE(SUM(a.amountMinor), 0)
               FROM payment_allocations a
               INNER JOIN operations o
                 ON o.workspaceId = a.workspaceId AND o.id = a.paymentOperationId
               WHERE a.workspaceId = ? AND o.operationType = 'PAYMENT' AND o.isVoided = 0""",
            bind = { it.bindText(1, WORKSPACE) }
        ))
        assertEquals(5_000L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(winnerAmount - 5_000L, database.operationDao().allocatedAmount(newest.id))

        val balances = repository.observePurchaseBalances(WORKSPACE).first().associateBy {
            it.purchaseOperationId
        }
        assertEquals(8_000L, balances.values.sumOf { it.purchaseAmountMinor })
        assertEquals(winnerAmount, balances.values.sumOf { it.paidAmountMinor })
        assertEquals(8_000L - winnerAmount, balances.values.sumOf { it.outstandingAmountMinor })
        assertEquals(0L, balances.getValue(oldest.id).outstandingAmountMinor)
        assertEquals(8_000L - winnerAmount, balances.getValue(newest.id).outstandingAmountMinor)
    }

    @Test
    fun correctingMultiPurchasePaymentRejectsCorruptAllocationWithoutVoidingOrReplacingPayment() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("corrupt-correction-allocation-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val original = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT,
            "Payment whose allocation will be corrupted"
        )
        val originalAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, original.id)
        assertEquals(2, originalAllocations.size)
        val oldestAllocation = originalAllocations.single {
            it.purchaseOperationId == oldest.id
        }
        database.operationDao().updateAllocationAmount(
            WORKSPACE, original.id, oldestAllocation.id, oldestAllocation.amountMinor + 1L
        )
        val corruptedAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, original.id)
        assertEquals(6_001L, corruptedAllocations.sumOf { it.amountMinor })

        val failure = runCatching {
            repository.updatePayment(
                WORKSPACE, original.id, 6_500L, PAYMENT_AT + 2L,
                "Correction must reject inconsistent source allocations"
            )
        }.exceptionOrNull()

        assertNotNull("A correction must reject an allocation total that differs from its payment.", failure)
        assertTrue(
            "The failure must identify the corrupt allocation total.",
            failure?.message.orEmpty().contains("allocation total does not match")
        )
        val storedOriginal = database.operationDao().getById(WORKSPACE, original.id)
        assertNotNull(storedOriginal)
        assertTrue("Failed correction must not void the original payment.", !storedOriginal!!.isVoided)
        val allocationsAfterFailure = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, original.id)
        assertEquals(corruptedAllocations, allocationsAfterFailure)
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(
            0,
            database.readInt(
                """SELECT COUNT(*) FROM operations
                   WHERE workspaceId = ? AND operationType = 'PAYMENT'
                     AND note LIKE 'Correction of payment %'""",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(5_001L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(1_000L, database.operationDao().allocatedAmount(newest.id))
        assertEquals(
            6_001L,
            database.operationDao().allocatedAmount(oldest.id) +
                database.operationDao().allocatedAmount(newest.id)
        )
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(2, database.readInt(
            """SELECT COUNT(*) FROM stock_movements
               WHERE workspaceId = ? AND movementType = 'PURCHASE'""",
            bind = { it.bindText(1, WORKSPACE) }
        ))
    }

    @Test
    fun paymentAllocationDetailsRejectCorruptTotalsWithoutChangingPaymentOrAuditRows() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("corrupt-detail-allocation-product", WORKSPACE)
        val oldest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val newest = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
            occurredAt = PURCHASE_AT + 1L
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(oldest.id, newest.id), 6_000L, PAYMENT_AT,
            "Payment with corrupted detail allocation"
        )
        val originalAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        assertEquals(2, originalAllocations.size)
        val oldestAllocation = originalAllocations.single {
            it.purchaseOperationId == oldest.id
        }
        database.operationDao().updateAllocationAmount(
            WORKSPACE, payment.id, oldestAllocation.id, oldestAllocation.amountMinor + 1L
        )
        val corruptedAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        assertEquals(6_001L, corruptedAllocations.sumOf { it.amountMinor })

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull("Payment details must reject allocations whose total differs from the payment.", failure)
        assertTrue(
            "The detail validation must identify the inconsistent allocation total.",
            failure?.message.orEmpty().contains("Payment allocation total does not match")
        )
        assertEquals(false, database.operationDao().getById(WORKSPACE, payment.id)?.isVoided)
        assertEquals(
            corruptedAllocations,
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(5_001L, database.operationDao().allocatedAmount(oldest.id))
        assertEquals(1_000L, database.operationDao().allocatedAmount(newest.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectNonPositiveRowsWithoutChangingPaymentOrAuditRows() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("non-positive-detail-allocation-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT,
            "Payment with non-positive detail allocation"
        )
        val originalAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        assertEquals(1, originalAllocations.size)
        val allocation = originalAllocations.single()
        database.operationDao().updateAllocationAmount(
            WORKSPACE, payment.id, allocation.id, 0L
        )
        val corruptedAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        assertEquals(0L, corruptedAllocations.single().amountMinor)

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull("Payment details must reject a zero-value allocation row.", failure)
        assertTrue(
            "The detail validation must identify a non-positive allocation.",
            failure?.message.orEmpty().contains("Payment allocation contains a non-positive amount")
        )
        assertEquals(false, database.operationDao().getById(WORKSPACE, payment.id)?.isVoided)
        assertEquals(
            corruptedAllocations,
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        assertEquals(1, database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id).size)
        assertEquals(2_000L, database.operationDao().getById(WORKSPACE, payment.id)?.amountMinor)
        assertEquals(0L, database.operationDao().allocatedAmount(purchase.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectForeignWorkspaceWithoutChangingPaymentOrAllocations() = runBlocking {
        seedWorkspace(WORKSPACE)
        seedWorkspace(OTHER_WORKSPACE)
        val product = seedProduct("foreign-payment-detail-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT, "Workspace isolation"
        )
        val originalDetails = repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        val originalAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)

        val failure = runCatching {
            repository.getPaymentAllocationDetails(OTHER_WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull("A payment must not be readable from another workspace.", failure)
        assertTrue(
            "Foreign-workspace lookup must behave as a missing payment.",
            failure?.message.orEmpty().contains("Payment was not found in this workspace")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(null, database.operationDao().getById(OTHER_WORKSPACE, payment.id))
        assertEquals(originalDetails, repository.getPaymentAllocationDetails(WORKSPACE, payment.id))
        assertEquals(
            originalAllocations,
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        assertEquals(1, database.operationDao().countPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(0, database.operationDao().countPaymentAllocationsForOperation(OTHER_WORKSPACE, payment.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(0L, database.stockMovementDao().getBalance(OTHER_WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectNonPaymentOperationsWithoutChangingPurchaseOrStock() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("non-payment-detail-operation-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, purchase.id)
        }.exceptionOrNull()

        assertNotNull("Allocation details must not be exposed for a purchase operation.", failure)
        assertTrue(
            "The failure must identify that allocation details are payment-only.",
            failure?.message.orEmpty().contains("Allocation details are available only for payments")
        )
        val storedPurchase = database.operationDao().getById(WORKSPACE, purchase.id)
        assertNotNull(storedPurchase)
        assertEquals("PURCHASE", storedPurchase?.operationType)
        assertEquals(false, storedPurchase?.isVoided)
        assertEquals(
            0,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertTrue(
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, purchase.id).isEmpty()
        )
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM stock_movements WHERE workspaceId = ?",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
    }

    @Test
    fun paymentAllocationDetailsRejectBlankWorkspaceWithoutChangingPaymentOrAllocations() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("blank-workspace-detail-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT, "Blank workspace guard"
        )
        val originalDetails = repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        val originalAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)

        val failure = runCatching {
            repository.getPaymentAllocationDetails("   ", payment.id)
        }.exceptionOrNull()

        assertNotNull("Payment details must reject a blank workspace identifier.", failure)
        assertTrue(
            "Blank workspace must be rejected before any payment lookup.",
            failure?.message.orEmpty().contains("Workspace is required")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(originalDetails, repository.getPaymentAllocationDetails(WORKSPACE, payment.id))
        assertEquals(
            originalAllocations,
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        assertEquals(1, database.operationDao().countPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectBlankPaymentReferenceWithoutChangingPaymentOrAllocations() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("blank-payment-reference-detail-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT, "Blank payment reference guard"
        )
        val originalDetails = repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        val originalAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, "   ")
        }.exceptionOrNull()

        assertNotNull("Payment details must reject a blank payment reference.", failure)
        assertTrue(
            "Blank payment reference must be rejected before any payment lookup.",
            failure?.message.orEmpty().contains("Payment reference is required")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(originalDetails, repository.getPaymentAllocationDetails(WORKSPACE, payment.id))
        assertEquals(
            originalAllocations,
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        assertEquals(1, database.operationDao().countPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectMissingPaymentReferenceWithoutChangingPaymentOrAllocations() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("missing-payment-reference-detail-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT, "Missing payment reference guard"
        )
        val originalDetails = repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        val originalAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, "missing-payment-reference")
        }.exceptionOrNull()

        assertNotNull("Payment details must reject a reference that does not exist.", failure)
        assertTrue(
            "A missing payment reference must be reported as not found in this workspace.",
            failure?.message.orEmpty().contains("Payment was not found in this workspace")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(originalDetails, repository.getPaymentAllocationDetails(WORKSPACE, payment.id))
        assertEquals(
            originalAllocations,
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        assertEquals(1, database.operationDao().countPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectRowsLinkedToNonPurchaseOperationsWithoutChangingPaymentOrStock() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("wrong-type-allocation-link-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT, "Wrong allocation target type"
        )
        val paymentUsedAsPurchase = OperationEntity(
            id = "payment-used-as-purchase-link",
            workspaceId = WORKSPACE,
            operationType = OperationType.PAYMENT.name,
            amountMinor = 2_000L,
            occurredAt = PAYMENT_AT + 1L,
            createdAt = RECORDED_AT,
            note = "Invalid allocation target"
        )
        database.operationDao().insert(paymentUsedAsPurchase)
        assertEquals(
            1,
            database.operationDao().deletePaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(
                id = "wrong-purchase-operation-type-allocation",
                workspaceId = WORKSPACE,
                paymentOperationId = payment.id,
                purchaseOperationId = paymentUsedAsPurchase.id,
                amountMinor = payment.amountMinor
            )
        )

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull("Payment details must reject allocation rows linked to a non-purchase operation.", failure)
        assertTrue(
            "Invalid purchase target type must not be exposed as a valid allocation detail.",
            failure?.message.orEmpty().contains("Payment allocation details are missing")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(paymentUsedAsPurchase, database.operationDao().getById(WORKSPACE, paymentUsedAsPurchase.id))
        assertEquals(1, database.operationDao().countPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(
            payment.amountMinor,
            database.operationDao().getPaymentAllocationsForOperation(WORKSPACE, payment.id).single().amountMinor
        )
        assertEquals(0L, database.operationDao().allocatedAmount(purchase.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(
            2,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
    }

    @Test
    fun paymentAllocationDetailsRejectMixedValidAndInvalidPurchaseReferencesWithoutChangingPaymentOrStock() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("mixed-invalid-allocation-reference-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT, "Mixed allocation references"
        )
        val paymentUsedAsPurchase = OperationEntity(
            id = "mixed-invalid-allocation-target",
            workspaceId = WORKSPACE,
            operationType = OperationType.PAYMENT.name,
            amountMinor = 1L,
            occurredAt = PAYMENT_AT + 1L,
            createdAt = RECORDED_AT,
            note = "Invalid allocation target"
        )
        database.operationDao().insert(paymentUsedAsPurchase)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(
                id = "mixed-invalid-allocation-row",
                workspaceId = WORKSPACE,
                paymentOperationId = payment.id,
                purchaseOperationId = paymentUsedAsPurchase.id,
                amountMinor = 1L
            )
        )

        val storedRows = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        assertEquals(2, storedRows.size)
        assertEquals(payment.amountMinor + 1L, storedRows.sumOf { it.amountMinor })

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull(
            "Payment details must reject invalid rows even when a valid joined row reconciles to the payment total.",
            failure
        )
        assertTrue(
            "A hidden invalid allocation row must be reported rather than silently omitted.",
            failure?.message.orEmpty().contains("missing or invalid purchase references")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(storedRows, database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(2_000L, database.operationDao().allocatedAmount(purchase.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectDuplicatePurchaseReferencesWithoutChangingPaymentOrStock() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("duplicate-payment-allocation-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT,
            "Duplicate purchase allocation references"
        )
        assertEquals(
            1,
            database.operationDao().deletePaymentAllocationsForOperation(WORKSPACE, payment.id)
        )
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(
                id = "duplicate-purchase-allocation-first",
                workspaceId = WORKSPACE,
                paymentOperationId = payment.id,
                purchaseOperationId = purchase.id,
                amountMinor = 1_000L
            )
        )
        database.operationDao().insertAllocation(
            PaymentAllocationEntity(
                id = "duplicate-purchase-allocation-second",
                workspaceId = WORKSPACE,
                paymentOperationId = payment.id,
                purchaseOperationId = purchase.id,
                amountMinor = 1_000L
            )
        )

        val corruptedAllocations = database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id)
        assertEquals(2, corruptedAllocations.size)
        assertEquals(2_000L, corruptedAllocations.sumOf { it.amountMinor })

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull("Payment details must reject duplicate references to the same purchase.", failure)
        assertTrue(
            "Duplicate purchase references must be reported as invalid allocation details.",
            failure?.message.orEmpty().contains("Payment allocation contains duplicate purchase references")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(corruptedAllocations, database.operationDao()
            .getPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(2_000L, database.operationDao().allocatedAmount(purchase.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
    }

    @Test
    fun paymentAllocationDetailsRejectMissingRowsWithoutChangingPaymentPurchaseOrStock() = runBlocking {
        seedWorkspace(WORKSPACE)
        val product = seedProduct("missing-payment-allocation-rows-product", WORKSPACE)
        val purchase = repository.recordPurchase(
            WORKSPACE, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
            occurredAt = PURCHASE_AT
        )
        val payment = repository.recordPaymentAcrossPurchases(
            WORKSPACE, listOf(purchase.id), 2_000L, PAYMENT_AT, "Payment with missing allocation rows"
        )
        assertEquals(1, database.operationDao().countPaymentAllocationsForOperation(WORKSPACE, payment.id))

        assertEquals(
            1,
            database.operationDao().deletePaymentAllocationsForOperation(WORKSPACE, payment.id)
        )

        val failure = runCatching {
            repository.getPaymentAllocationDetails(WORKSPACE, payment.id)
        }.exceptionOrNull()

        assertNotNull("Payment details must reject a payment with no allocation rows.", failure)
        assertTrue(
            "The failure must identify missing allocation details.",
            failure?.message.orEmpty().contains("Payment allocation details are missing")
        )
        assertEquals(payment, database.operationDao().getById(WORKSPACE, payment.id))
        assertEquals(0, database.operationDao().countPaymentAllocationsForOperation(WORKSPACE, payment.id))
        assertEquals(0L, database.operationDao().allocatedAmount(purchase.id))
        assertEquals(1_000L, database.stockMovementDao().getBalance(WORKSPACE, product.id))
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PAYMENT'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
        assertEquals(
            1,
            database.readInt(
                "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND operationType = 'PURCHASE'",
                bind = { it.bindText(1, WORKSPACE) }
            )
        )
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = id,
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = RECORDED_AT,
                updatedAt = RECORDED_AT
            )
        )
    }

    private suspend fun seedProduct(id: String, workspaceId: String) =
        ProductEntity(
            id = id,
            workspaceId = workspaceId,
            name = id,
            internalCode = null,
            unit = "unité",
            latestPurchasePriceMinor = null,
            latestPurchaseAt = null,
            createdAt = RECORDED_AT,
            updatedAt = RECORDED_AT
        ).also { database.productDao().insertProduct(it) }

    private companion object {
        const val WORKSPACE = "payments-workspace"
        const val OTHER_WORKSPACE = "payments-other-workspace"
        const val PURCHASE_AT = 1_799_000_000_000L
        const val PAYMENT_AT = 1_800_000_000_000L
        const val RECORDED_AT = 1_800_000_100_000L
    }
}
