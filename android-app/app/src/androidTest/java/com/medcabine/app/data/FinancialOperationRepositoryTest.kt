package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
import com.medcabine.app.data.local.TransferEntity
import com.medcabine.app.data.local.StockMovementEntity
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
class FinancialOperationRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MedCabineDatabase::class.java).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
    private val repository = OperationRepository(database, database.operationDao(), database.productDao()) { RECORDED_AT }
    @After fun closeDatabase() { database.close() }

    @Test fun recordsExpenseAndIncomeAsDistinctPositiveOperations() = runBlocking {
        seedWorkspace(SOURCE)
        val expense = repository.recordExpense(SOURCE, 2_500L, OCCURRED_AT, "Transport")
        val income = repository.recordIncome(SOURCE, 8_000L, OCCURRED_AT + 1, "Service")
        assertEquals(OperationType.EXPENSE.name, expense.operationType)
        assertEquals(OperationType.INCOME.name, income.operationType)
        assertEquals(2_500L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertEquals(8_000L, repository.observeTotal(SOURCE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test fun transferCreatesPairedEntriesAndIsNotExpenseOrIncome() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val transfer = repository.recordTransfer(SOURCE, DESTINATION, 4_250L, OCCURRED_AT, "Caisse")
        val source = database.operationDao().getById(SOURCE, transfer.sourceOperationId)
        val destination = database.operationDao().getById(DESTINATION, transfer.destinationOperationId)
        assertNotNull(source); assertNotNull(destination)
        assertEquals(OperationType.TRANSFER.name, source?.operationType)
        assertEquals(OperationType.TRANSFER.name, destination?.operationType)
        assertEquals(4_250L, source?.amountMinor); assertEquals(4_250L, destination?.amountMinor)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id = ?", bind = { it.bindText(1, transfer.id) }))
        assertEquals(4_250L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(4_250L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertEquals(0L, repository.observeTotal(DESTINATION, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test fun rejectsSameWorkspaceDifferentCurrencyAndInvalidAmountsWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(OTHER, "EUR")
        assertNotNull(runCatching { repository.recordTransfer(SOURCE, SOURCE, 100L, OCCURRED_AT) }.exceptionOrNull())
        assertNotNull(runCatching { repository.recordTransfer(SOURCE, OTHER, 100L, OCCURRED_AT) }.exceptionOrNull())
        assertNotNull(runCatching { repository.recordExpense(SOURCE, 0L, OCCURRED_AT) }.exceptionOrNull())
        assertNotNull(runCatching { repository.recordIncome(SOURCE, -1L, OCCURRED_AT) }.exceptionOrNull())
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))
    }

    @Test fun voidingTransferFromEitherSideVoidsBothWorkspacesAtomically() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val transfer = repository.recordTransfer(SOURCE, DESTINATION, 4_250L, OCCURRED_AT, "Caisse")

        val result = repository.voidLinkedOperation(DESTINATION, transfer.destinationOperationId)
        val source = database.operationDao().getById(SOURCE, transfer.sourceOperationId)
        val destination = database.operationDao().getById(DESTINATION, transfer.destinationOperationId)

        assertEquals(true, result.isVoided)
        assertEquals(true, source?.isVoided)
        assertEquals(true, destination?.isVoided)
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(0L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id = ?", bind = { it.bindText(1, transfer.id) }))
    }

    @Test fun voidingPaymentPreservesAllocationAndRestoresPurchaseBalance() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "payment-product", workspaceId = SOURCE, name = "Product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        val payment = repository.recordPayment(SOURCE, purchase.id, 700L, OCCURRED_AT + 1, "Partial")

        repository.voidLinkedOperation(SOURCE, payment.id)

        val storedPayment = database.operationDao().getById(SOURCE, payment.id)
        val balance = repository.observePurchaseBalances(SOURCE).first().single()
        assertEquals(true, storedPayment?.isVoided)
        assertEquals(0L, balance.paidAmountMinor)
        assertEquals(2_000L, balance.purchaseAmountMinor)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, payment.id) }
        ))
    }

    @Test fun voidingPaymentRejectsAllocationToAnExpenseAndPreservesBothRows() = runBlocking {
        seedWorkspace(SOURCE)
        val expense = repository.recordExpense(SOURCE, 500L, OCCURRED_AT, "Not a purchase")
        val payment = OperationEntity(
            id = "invalid-payment-link", workspaceId = SOURCE,
            operationType = OperationType.PAYMENT.name, amountMinor = 500L,
            occurredAt = OCCURRED_AT + 1, createdAt = RECORDED_AT, note = null
        )
        database.operationDao().insert(payment)
        database.operationDao().insertAllocation(
            PaymentAllocationEntity("invalid-payment-allocation", SOURCE, payment.id, expense.id, 500L)
        )

        val failure = runCatching {
            repository.voidLinkedOperation(SOURCE, payment.id)
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, payment.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(SOURCE, expense.id)?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, payment.id) }
        ))
    }

    @Test fun voidingPaymentRejectsCorruptedAllocationTotalWithoutMutatingPayment() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "void-corrupt-payment-product", workspaceId = SOURCE, name = "Product",
            internalCode = null, unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        val payment = repository.recordPayment(SOURCE, purchase.id, 700L, OCCURRED_AT + 1L, "Original")
        val allocation = database.operationDao().getPaymentAllocationsForOperation(SOURCE, payment.id).single()
        assertEquals(1, database.operationDao().updateAllocationAmount(
            SOURCE, payment.id, allocation.id, 699L
        ))

        val failure = runCatching {
            repository.voidLinkedOperation(SOURCE, payment.id)
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, payment.id)?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE id = ? AND isVoided = 0",
            bind = { it.bindText(1, payment.id) }
        ))
        assertEquals(699L, database.operationDao()
            .getPaymentAllocationsForOperation(SOURCE, payment.id).single().amountMinor)
        assertEquals(699L, repository.observePurchaseBalances(SOURCE).first().single().paidAmountMinor)
    }

    @Test fun voidingTransferRejectsAlreadyVoidedCounterpartWithoutChangingEitherSide() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(DESTINATION)
        val transfer = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT)
        database.operationDao().setVoided(DESTINATION, transfer.destinationOperationId, true)

        val failure = runCatching {
            repository.voidLinkedOperation(SOURCE, transfer.sourceOperationId)
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, transfer.sourceOperationId)?.isVoided)
        assertEquals(true, database.operationDao().getById(DESTINATION, transfer.destinationOperationId)?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE workspaceId = ? AND id = ? AND isVoided = 0",
            bind = { it.bindText(1, SOURCE); it.bindText(2, transfer.sourceOperationId) }
        ))
    }

    @Test fun voidingTransferRejectsMismatchedRelationAmountWithoutVoidingEitherSide() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val outgoing = OperationEntity(
            id = "mismatched-transfer-out", workspaceId = SOURCE,
            operationType = OperationType.TRANSFER.name, amountMinor = 900L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        val incoming = OperationEntity(
            id = "mismatched-transfer-in", workspaceId = DESTINATION,
            operationType = OperationType.TRANSFER.name, amountMinor = 900L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        database.operationDao().insert(outgoing)
        database.operationDao().insert(incoming)
        database.operationDao().insertTransfer(
            TransferEntity(
                id = "mismatched-transfer-relation",
                sourceWorkspaceId = SOURCE, destinationWorkspaceId = DESTINATION,
                sourceOperationId = outgoing.id, destinationOperationId = incoming.id,
                amountMinor = 901L, occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
            )
        )

        val failure = runCatching {
            repository.voidLinkedOperation(SOURCE, outgoing.id)
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, outgoing.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(DESTINATION, incoming.id)?.isVoided)
    }

    @Test fun linkedTransferCannotBeVoidedThroughTheWrongWorkspace() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val transfer = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT)
        val failure = runCatching {
            repository.voidLinkedOperation(OTHER, transfer.sourceOperationId)
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, transfer.sourceOperationId)?.isVoided)
        assertEquals(false, database.operationDao().getById(DESTINATION, transfer.destinationOperationId)?.isVoided)
    }

    @Test fun correctingPaymentKeepsOriginalAllocationAndPostsReplacementAtomically() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "correct-payment-product", workspaceId = SOURCE, name = "Product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        val original = repository.recordPayment(SOURCE, purchase.id, 700L, OCCURRED_AT + 1, "Initial")
        val corrected = repository.updatePayment(SOURCE, original.id, 1_200L, OCCURRED_AT + 2, "Corrected")

        assertEquals(true, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(false, corrected.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ? AND amountMinor = 1200",
            bind = { it.bindText(1, corrected.id) }
        ))
        val balance = repository.observePurchaseBalances(SOURCE).first().single()
        assertEquals(1_200L, balance.paidAmountMinor)
        assertEquals(800L, balance.outstandingAmountMinor)
        assertEquals(1_200L, repository.observeTotal(SOURCE, OperationType.PAYMENT, 0L, Long.MAX_VALUE).first())
    }

    @Test fun correctingMultiPurchasePaymentReallocatesFifoAndPreservesOriginalAllocations() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "correct-multi-payment-product", workspaceId = SOURCE, name = "Product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val oldest = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT
        )
        val newest = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT + 1L
        )
        val original = repository.recordPaymentAcrossPurchases(
            SOURCE, listOf(newest.id, oldest.id), 1_500L, OCCURRED_AT + 2L, "Initial multi-payment"
        )
        val originalAllocations = database.operationDao().getPaymentAllocationsForOperation(SOURCE, original.id)
        assertEquals(2, originalAllocations.size)
        assertEquals(1_000L, originalAllocations.single { it.purchaseOperationId == oldest.id }.amountMinor)
        assertEquals(500L, originalAllocations.single { it.purchaseOperationId == newest.id }.amountMinor)

        val corrected = repository.updatePayment(
            SOURCE, original.id, 1_200L, OCCURRED_AT + 3L, "Corrected multi-payment"
        )

        assertEquals(true, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(2, database.operationDao().getPaymentAllocationsForOperation(SOURCE, original.id).size)
        val correctedAllocations = database.operationDao().getPaymentAllocationsForOperation(SOURCE, corrected.id)
        assertEquals(2, correctedAllocations.size)
        assertEquals(1_000L, correctedAllocations.single { it.purchaseOperationId == oldest.id }.amountMinor)
        assertEquals(200L, correctedAllocations.single { it.purchaseOperationId == newest.id }.amountMinor)
        val balances = repository.observePurchaseBalances(SOURCE).first().associateBy { it.purchaseOperationId }
        assertEquals(1_000L, balances.getValue(oldest.id).paidAmountMinor)
        assertEquals(200L, balances.getValue(newest.id).paidAmountMinor)
        assertEquals(1_200L, repository.observeTotal(SOURCE, OperationType.PAYMENT, 0L, Long.MAX_VALUE).first())
    }

    @Test fun correctingPaymentKeepsReallocationInsideOriginallyLinkedPurchases() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "scoped-correction-product", workspaceId = SOURCE, name = "Product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val unrelatedOlderPurchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT
        )
        val originallyLinkedPurchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT + 1L
        )
        val original = repository.recordPayment(
            SOURCE, originallyLinkedPurchase.id, 700L, OCCURRED_AT + 2L, "Original linked payment"
        )

        val corrected = repository.updatePayment(
            SOURCE, original.id, 1_200L, OCCURRED_AT + 3L, "Corrected linked payment"
        )

        val balances = repository.observePurchaseBalances(SOURCE).first().associateBy { it.purchaseOperationId }
        assertEquals(0L, balances.getValue(unrelatedOlderPurchase.id).paidAmountMinor)
        assertEquals(1_200L, balances.getValue(originallyLinkedPurchase.id).paidAmountMinor)
        val allocations = database.operationDao().getPaymentAllocationsForOperation(SOURCE, corrected.id)
        assertEquals(1, allocations.size)
        assertEquals(originallyLinkedPurchase.id, allocations.single().purchaseOperationId)
        assertEquals(1_200L, allocations.single().amountMinor)
        assertEquals(true, database.operationDao().getById(SOURCE, original.id)?.isVoided)
    }

    @Test fun correctingPaymentRejectsStoredAllocationTotalMismatchWithoutMutatingOriginal() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "corrupt-correction-payment-product", workspaceId = SOURCE, name = "Product",
            internalCode = null, unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        val original = repository.recordPayment(SOURCE, purchase.id, 700L, OCCURRED_AT + 1L, "Original")
        val allocation = database.operationDao().getPaymentAllocationsForOperation(SOURCE, original.id).single()
        assertEquals(1, database.operationDao().updateAllocationAmount(
            SOURCE, original.id, allocation.id, 699L
        ))

        val failure = runCatching {
            repository.updatePayment(SOURCE, original.id, 600L, OCCURRED_AT + 2L, "Must reject corruption")
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PAYMENT'"))
        assertEquals(699L, database.operationDao().getPaymentAllocationsForOperation(SOURCE, original.id).single().amountMinor)
        assertEquals(699L, repository.observePurchaseBalances(SOURCE).first().single().paidAmountMinor)
    }

    @Test fun failedPaymentCorrectionRollsBackAndKeepsOriginalPaymentActive() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "failed-correct-payment-product", workspaceId = SOURCE, name = "Product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT
        )
        val original = repository.recordPayment(SOURCE, purchase.id, 600L, OCCURRED_AT + 1)
        val failure = runCatching {
            repository.updatePayment(SOURCE, original.id, 1_001L, OCCURRED_AT + 2, "Too much")
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PAYMENT'"))
        assertEquals(600L, repository.observePurchaseBalances(SOURCE).first().single().paidAmountMinor)
    }

    @Test fun correctingTransferRejectsNonPositiveStoredRelationAmountWithoutVoidingOriginals() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val outgoing = OperationEntity(
            id = "zero-transfer-out", workspaceId = SOURCE,
            operationType = OperationType.TRANSFER.name, amountMinor = 0L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        val incoming = OperationEntity(
            id = "zero-transfer-in", workspaceId = DESTINATION,
            operationType = OperationType.TRANSFER.name, amountMinor = 0L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        database.operationDao().insert(outgoing)
        database.operationDao().insert(incoming)
        database.operationDao().insertTransfer(
            TransferEntity(
                id = "zero-transfer-relation",
                sourceWorkspaceId = SOURCE, destinationWorkspaceId = DESTINATION,
                sourceOperationId = outgoing.id, destinationOperationId = incoming.id,
                amountMinor = 0L, occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
            )
        )

        val failure = runCatching {
            repository.updateTransfer(SOURCE, outgoing.id, 1_200L, OCCURRED_AT + 1, "Corrected")
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, outgoing.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(DESTINATION, incoming.id)?.isVoided)
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER'"))
    }

    @Test fun correctingTransferRejectsMismatchedPairedOperationAmountsWithoutVoidingOriginals() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val outgoing = OperationEntity(
            id = "mismatched-transfer-out", workspaceId = SOURCE,
            operationType = OperationType.TRANSFER.name, amountMinor = 900L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        val incoming = OperationEntity(
            id = "mismatched-transfer-in", workspaceId = DESTINATION,
            operationType = OperationType.TRANSFER.name, amountMinor = 800L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        database.operationDao().insert(outgoing)
        database.operationDao().insert(incoming)
        val relation = TransferEntity(
            id = "mismatched-transfer-relation",
            sourceWorkspaceId = SOURCE, destinationWorkspaceId = DESTINATION,
            sourceOperationId = outgoing.id, destinationOperationId = incoming.id,
            amountMinor = 900L, occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        database.operationDao().insertTransfer(relation)

        val failure = runCatching {
            repository.updateTransfer(SOURCE, outgoing.id, 1_200L, OCCURRED_AT + 1, "Must be rejected")
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, outgoing.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(DESTINATION, incoming.id)?.isVoided)
        assertEquals(900L, database.operationDao().getById(SOURCE, outgoing.id)?.amountMinor)
        assertEquals(800L, database.operationDao().getById(DESTINATION, incoming.id)?.amountMinor)
        assertEquals(relation, database.operationDao().getTransferForOperation(SOURCE, outgoing.id))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))
    }

    @Test fun correctingTransferRejectsSameWorkspaceRelationWithoutVoidingOriginals() = runBlocking {
        seedWorkspace(SOURCE)
        val outgoing = OperationEntity(
            id = "same-workspace-transfer-out", workspaceId = SOURCE,
            operationType = OperationType.TRANSFER.name, amountMinor = 900L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        val incoming = OperationEntity(
            id = "same-workspace-transfer-in", workspaceId = SOURCE,
            operationType = OperationType.TRANSFER.name, amountMinor = 900L,
            occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
        )
        database.operationDao().insert(outgoing)
        database.operationDao().insert(incoming)
        database.operationDao().insertTransfer(
            TransferEntity(
                id = "same-workspace-transfer-relation",
                sourceWorkspaceId = SOURCE, destinationWorkspaceId = SOURCE,
                sourceOperationId = outgoing.id, destinationOperationId = incoming.id,
                amountMinor = 900L, occurredAt = OCCURRED_AT, createdAt = RECORDED_AT, note = null
            )
        )

        val failure = runCatching {
            repository.updateTransfer(SOURCE, outgoing.id, 1_200L, OCCURRED_AT + 1, "Corrected")
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, outgoing.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(SOURCE, incoming.id)?.isVoided)
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER'"))
    }

    @Test fun correctingTransferReplacesBothSidesAndPreservesOriginalPairForAudit() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val original = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT, "Original")
        val corrected = repository.updateTransfer(
            DESTINATION, original.destinationOperationId, 1_450L, OCCURRED_AT + 10, "Correction"
        )

        assertEquals(original.id != corrected.id, true)
        assertEquals(true, database.operationDao().getById(SOURCE, original.sourceOperationId)?.isVoided)
        assertEquals(true, database.operationDao().getById(DESTINATION, original.destinationOperationId)?.isVoided)
        val outgoing = database.operationDao().getById(SOURCE, corrected.sourceOperationId)
        val incoming = database.operationDao().getById(DESTINATION, corrected.destinationOperationId)
        assertEquals(1_450L, outgoing?.amountMinor)
        assertEquals(1_450L, incoming?.amountMinor)
        assertEquals(false, outgoing?.isVoided)
        assertEquals(false, incoming?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM workspace_transfers WHERE id = ?",
            bind = { it.bindText(1, original.id) }
        ))
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM workspace_transfers WHERE id = ?",
            bind = { it.bindText(1, corrected.id) }
        ))
        assertEquals(1_450L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(1_450L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
    }


    @Test fun concurrentTransferCorrectionAndVoidCannotLeaveAnUnpairedActiveEntry() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val original = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT, "Original")

        val correctionRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(21L),
            now = { RECORDED_AT + 1L }
        )
        val voidRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(22L),
            now = { RECORDED_AT + 2L }
        )
        val start = CompletableDeferred<Unit>()

        val correctionAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                correctionRepository.updateTransfer(
                    SOURCE, original.sourceOperationId, 1_450L, OCCURRED_AT + 10L, "Concurrent correction"
                )
            }
        }
        val voidAttempt = async(Dispatchers.Default) {
            start.await()
            runCatching {
                voidRepository.voidLinkedOperation(DESTINATION, original.destinationOperationId)
            }
        }
        start.complete(Unit)

        val correction = correctionAttempt.await()
        val voiding = voidAttempt.await()
        assertTrue(
            "Exactly one competing correction or void transition must commit.",
            correction.isSuccess.xor(voiding.isSuccess)
        )

        val originalSource = database.operationDao().getById(SOURCE, original.sourceOperationId)
        val originalDestination = database.operationDao().getById(DESTINATION, original.destinationOperationId)
        assertEquals(true, originalSource?.isVoided)
        assertEquals(true, originalDestination?.isVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM workspace_transfers WHERE id = ?",
            bind = { it.bindText(1, original.id) }
        ))

        val activeTransferCount = database.readInt(
            "SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER' AND isVoided = 0"
        )
        val relationCount = database.readInt("SELECT COUNT(*) FROM workspace_transfers")
        if (correction.isSuccess) {
            val replacement = correction.getOrThrow()
            assertEquals(2, activeTransferCount)
            assertEquals(2, relationCount)
            val outgoing = database.operationDao().getById(SOURCE, replacement.sourceOperationId)
            val incoming = database.operationDao().getById(DESTINATION, replacement.destinationOperationId)
            assertNotNull(outgoing)
            assertNotNull(incoming)
            assertEquals(false, outgoing?.isVoided)
            assertEquals(false, incoming?.isVoided)
            assertEquals(1_450L, outgoing?.amountMinor)
            assertEquals(1_450L, incoming?.amountMinor)
            assertEquals(1_450L, replacement.amountMinor)
            assertEquals(1_450L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
            assertEquals(1_450L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
            assertTrue(
                "The competing void must observe the old pair as already voided.",
                voiding.exceptionOrNull()?.message.orEmpty().contains("already voided")
            )
        } else {
            assertEquals(true, voiding.isSuccess)
            assertEquals(0, activeTransferCount)
            assertEquals(1, relationCount)
            assertEquals(0L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
            assertEquals(0L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
            assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER'"))
            assertTrue(
                "The competing correction must observe the original pair as already voided.",
                correction.exceptionOrNull()?.message.orEmpty().contains("active transfer")
            )
        }
    }


    @Test fun concurrentCorrectionsFromOppositeTransferSidesCreateOnlyOneReplacementPair() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val original = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT, "Original")
        val sourceEditor = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(31L),
            now = { RECORDED_AT + 3L }
        )
        val destinationEditor = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = DatabaseOperationGate(32L),
            now = { RECORDED_AT + 4L }
        )
        val start = CompletableDeferred<Unit>()
        val sourceCorrection = async(Dispatchers.Default) {
            start.await()
            runCatching {
                sourceEditor.updateTransfer(SOURCE, original.sourceOperationId, 1_250L, OCCURRED_AT + 5L, "Source edit")
            }
        }
        val destinationCorrection = async(Dispatchers.Default) {
            start.await()
            runCatching {
                destinationEditor.updateTransfer(DESTINATION, original.destinationOperationId, 1_600L, OCCURRED_AT + 6L, "Destination edit")
            }
        }
        start.complete(Unit)

        val sourceResult = sourceCorrection.await()
        val destinationResult = destinationCorrection.await()
        assertTrue(
            "Exactly one correction of the same transfer pair may commit.",
            sourceResult.isSuccess.xor(destinationResult.isSuccess)
        )

        val replacement = if (sourceResult.isSuccess) sourceResult.getOrThrow() else destinationResult.getOrThrow()
        val expectedAmount = if (sourceResult.isSuccess) 1_250L else 1_600L
        assertEquals(expectedAmount, replacement.amountMinor)
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER' AND isVoided = 0"
        ))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))
        assertEquals(2, database.readInt(
            "SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER' AND isVoided = 1"
        ))
        val activeOutgoing = database.operationDao().getById(SOURCE, replacement.sourceOperationId)
        val activeIncoming = database.operationDao().getById(DESTINATION, replacement.destinationOperationId)
        assertNotNull(activeOutgoing)
        assertNotNull(activeIncoming)
        assertEquals(false, activeOutgoing?.isVoided)
        assertEquals(false, activeIncoming?.isVoided)
        assertEquals(expectedAmount, activeOutgoing?.amountMinor)
        assertEquals(expectedAmount, activeIncoming?.amountMinor)
        assertEquals(expectedAmount, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(expectedAmount, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())

        val losingFailure = if (sourceResult.isFailure) sourceResult.exceptionOrNull() else destinationResult.exceptionOrNull()
        assertTrue(
            "The losing correction must be rejected because the original pair is no longer active.",
            losingFailure?.message.orEmpty().contains("active transfer")
        )
    }

    @Test fun correctingTransferRejectsArchivedWorkspaceWithoutVoidingOriginalPair() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION)
        val original = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT, "Original")
        database.workspaceDao().archive(DESTINATION, RECORDED_AT + 1L)

        val failure = runCatching {
            repository.updateTransfer(SOURCE, original.sourceOperationId, 1_250L, OCCURRED_AT + 5L, "Must be rejected")
        }.exceptionOrNull()

        assertNotNull(failure)
        val source = database.operationDao().getById(SOURCE, original.sourceOperationId)
        val destination = database.operationDao().getById(DESTINATION, original.destinationOperationId)
        assertEquals(false, source?.isVoided)
        assertEquals(false, destination?.isVoided)
        assertEquals(original, database.operationDao().getTransferForOperation(SOURCE, original.sourceOperationId))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER' AND isVoided = 0"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))
        assertEquals(900L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        assertEquals(900L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
    }

    @Test fun recordingTransferRejectsArchivedSourceOrDestinationWithoutPartialWrites() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(DESTINATION); seedWorkspace(OTHER)
        database.workspaceDao().archive(SOURCE, RECORDED_AT + 1L)
        val archivedSourceFailure = runCatching {
            repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT, "Archived source")
        }.exceptionOrNull()
        assertNotNull(archivedSourceFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))

        database.workspaceDao().archive(OTHER, RECORDED_AT + 2L)
        val archivedDestinationFailure = runCatching {
            repository.recordTransfer(DESTINATION, OTHER, 1_200L, OCCURRED_AT + 1L, "Archived destination")
        }.exceptionOrNull()
        assertNotNull(archivedDestinationFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))
    }

    @Test fun recordingExpenseOrIncomeRejectsArchivedWorkspaceWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE)
        database.workspaceDao().archive(SOURCE, RECORDED_AT + 1L)

        val expenseFailure = runCatching {
            repository.recordExpense(SOURCE, 2_500L, OCCURRED_AT, "Archived expense")
        }.exceptionOrNull()
        val incomeFailure = runCatching {
            repository.recordIncome(SOURCE, 8_000L, OCCURRED_AT + 1L, "Archived income")
        }.exceptionOrNull()

        assertNotNull(expenseFailure)
        assertNotNull(incomeFailure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
    }

    @Test fun multiplePaymentAllocatesOldestSelectedPurchaseFirstRegardlessOfSelectionOrder() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "fifo-payment-product", workspaceId = SOURCE, name = "FIFO product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val oldest = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT, "Oldest"
        )
        val middle = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT + 1L, "Middle"
        )
        val newest = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)), OCCURRED_AT + 2L, "Newest"
        )
        repository.recordPayment(SOURCE, oldest.id, 400L, OCCURRED_AT + 3L, "Earlier partial payment")

        val payment = repository.recordPaymentAcrossPurchases(
            SOURCE,
            listOf(newest.id, middle.id, oldest.id),
            1_500L,
            OCCURRED_AT + 4L,
            "FIFO settlement"
        )

        val allocations = database.operationDao()
            .getPaymentAllocationsForOperation(SOURCE, payment.id)
            .associate { it.purchaseOperationId to it.amountMinor }
        assertEquals(mapOf(oldest.id to 600L, middle.id to 900L), allocations)
        val balances = repository.observePurchaseBalances(SOURCE).first().associateBy { it.purchaseOperationId }
        assertEquals(1_000L, balances[oldest.id]?.paidAmountMinor)
        assertEquals(900L, balances[middle.id]?.paidAmountMinor)
        assertEquals(0L, balances[newest.id]?.paidAmountMinor)
        assertEquals(1_500L, payment.amountMinor)
    }

    @Test fun multiplePaymentRejectsFullyPaidPurchaseWithoutMutatingOpenPurchases() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "fifo-closed-product", workspaceId = SOURCE, name = "FIFO closed product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val fullyPaid = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 500L)), OCCURRED_AT, "Already paid"
        )
        val open = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT + 1L, "Still open"
        )
        repository.recordPayment(SOURCE, fullyPaid.id, 500L, OCCURRED_AT + 2L, "Settle first purchase")

        val failure = runCatching {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(fullyPaid.id, open.id), 100L, OCCURRED_AT + 3L, "Invalid selection"
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PAYMENT'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
        val balances = repository.observePurchaseBalances(SOURCE).first().associateBy { it.purchaseOperationId }
        assertEquals(500L, balances[fullyPaid.id]?.paidAmountMinor)
        assertEquals(0L, balances[open.id]?.paidAmountMinor)
        assertEquals(1_000L, balances[open.id]?.outstandingAmountMinor)
    }

    @Test fun multiplePaymentExceedingCombinedOutstandingBalanceWritesNothing() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "fifo-overpay-product", workspaceId = SOURCE, name = "FIFO overpay product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val first = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT, "First balance"
        )
        val second = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_500L)), OCCURRED_AT + 1L, "Second balance"
        )

        val failure = runCatching {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(first.id, second.id), 2_501L, OCCURRED_AT + 2L, "Over combined balance"
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PAYMENT'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
        val balances = repository.observePurchaseBalances(SOURCE).first().associateBy { it.purchaseOperationId }
        assertEquals(0L, balances[first.id]?.paidAmountMinor)
        assertEquals(0L, balances[second.id]?.paidAmountMinor)
        assertEquals(2_500L, repository.observePurchaseBalances(SOURCE).first().sumOf { it.outstandingAmountMinor })
    }

    @Test fun recordingSingleAndMultiplePaymentsRejectArchivedWorkspaceWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "archived-payment-product", workspaceId = SOURCE, name = "Product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        database.workspaceDao().archive(SOURCE, RECORDED_AT + 1L)

        val singlePaymentFailure = runCatching {
            repository.recordPayment(SOURCE, purchase.id, 500L, OCCURRED_AT + 1L, "Archived single payment")
        }.exceptionOrNull()
        val multiplePaymentFailure = runCatching {
            repository.recordPaymentAcrossPurchases(
                SOURCE, listOf(purchase.id), 500L, OCCURRED_AT + 2L, "Archived multiple payment"
            )
        }.exceptionOrNull()

        assertNotNull(singlePaymentFailure)
        assertNotNull(multiplePaymentFailure)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PURCHASE'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PAYMENT'"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
        val balance = repository.observePurchaseBalances(SOURCE).first().single()
        assertEquals(0L, balance.paidAmountMinor)
        assertEquals(2_000L, balance.outstandingAmountMinor)
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.PAYMENT, 0L, Long.MAX_VALUE).first())
    }

    @Test fun recordingPurchaseRejectsArchivedWorkspaceWithoutPartialStockOrAuditWrites() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "archived-purchase-product", workspaceId = SOURCE, name = "Product", internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        database.workspaceDao().archive(SOURCE, RECORDED_AT + 1L)

        val failure = runCatching {
            repository.recordPurchase(
                SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)),
                OCCURRED_AT, requestId = "archived-purchase-request"
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_requests"))
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
    }


    @Test fun expenseRejectsBlankWorkspaceWithoutWrites() = runBlocking {
        val failure = runCatching { repository.recordExpense("   ", 500L, OCCURRED_AT) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun incomeRejectsUnknownWorkspaceWithoutWrites() = runBlocking {
        val failure = runCatching { repository.recordIncome("missing-workspace", 500L, OCCURRED_AT) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun expenseRejectsNegativeAmountWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE)
        val failure = runCatching { repository.recordExpense(SOURCE, -1L, OCCURRED_AT) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun incomeRejectsZeroAmountWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE)
        val failure = runCatching { repository.recordIncome(SOURCE, 0L, OCCURRED_AT) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun expenseRejectsOversizedNoteWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE)
        val failure = runCatching {
            repository.recordExpense(SOURCE, 500L, OCCURRED_AT, "x".repeat(2_001))
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun incomeTrimsNoteBeforePersisting() = runBlocking {
        seedWorkspace(SOURCE)
        val income = repository.recordIncome(SOURCE, 1_250L, OCCURRED_AT, "  Service payment  ")
        assertEquals("Service payment", income.note)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE note = 'Service payment'"))
    }

    @Test fun expensePersistsExactAmountAndOccurrenceTimestamp() = runBlocking {
        seedWorkspace(SOURCE)
        val expense = repository.recordExpense(SOURCE, 7_325L, OCCURRED_AT + 321L, "Supplies")
        assertEquals(OperationType.EXPENSE.name, expense.operationType)
        assertEquals(7_325L, expense.amountMinor)
        assertEquals(OCCURRED_AT + 321L, expense.occurredAt)
        assertEquals(SOURCE, expense.workspaceId)
    }

    @Test fun incomePersistsExactAmountAndOccurrenceTimestamp() = runBlocking {
        seedWorkspace(SOURCE)
        val income = repository.recordIncome(SOURCE, 9_875L, OCCURRED_AT + 654L, "Service")
        assertEquals(OperationType.INCOME.name, income.operationType)
        assertEquals(9_875L, income.amountMinor)
        assertEquals(OCCURRED_AT + 654L, income.occurredAt)
        assertEquals(SOURCE, income.workspaceId)
    }

    @Test fun simpleCorrectionRejectsZeroAmountWithoutVoidingOriginal() = runBlocking {
        seedWorkspace(SOURCE)
        val original = repository.recordExpense(SOURCE, 800L, OCCURRED_AT, "Original")
        val failure = runCatching {
            repository.updateSimpleOperation(SOURCE, original.id, 0L, OCCURRED_AT + 1L, "Invalid")
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(800L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
    }

    @Test fun simpleCorrectionRejectsNonPositiveDateWithoutVoidingOriginal() = runBlocking {
        seedWorkspace(SOURCE)
        val original = repository.recordIncome(SOURCE, 1_000L, OCCURRED_AT, "Original")
        val failure = runCatching {
            repository.updateSimpleOperation(SOURCE, original.id, 1_200L, 0L, "Invalid date")
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun simpleCorrectionRejectsOversizedNoteWithoutVoidingOriginal() = runBlocking {
        seedWorkspace(SOURCE)
        val original = repository.recordExpense(SOURCE, 800L, OCCURRED_AT, "Original")
        val failure = runCatching {
            repository.updateSimpleOperation(SOURCE, original.id, 900L, OCCURRED_AT + 1L, "x".repeat(2_001))
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun simpleCorrectionRejectsPurchaseOperationWithoutMutation() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "simple-correction-purchase-product", workspaceId = SOURCE, name = "Product",
            internalCode = null, unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        val failure = runCatching {
            repository.updateSimpleOperation(SOURCE, purchase.id, 2_500L, OCCURRED_AT + 1L, "Not a simple operation")
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(1_000L, database.stockMovementDao().getBalance(SOURCE, product.id))
    }

    @Test fun simpleCorrectionPreservesOperationTypeAndVoidsOriginal() = runBlocking {
        seedWorkspace(SOURCE)
        val original = repository.recordIncome(SOURCE, 1_000L, OCCURRED_AT, "Original income")
        val replacement = repository.updateSimpleOperation(
            SOURCE, original.id, 1_450L, OCCURRED_AT + 10L, "Corrected income"
        )
        assertEquals(true, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(OperationType.INCOME.name, replacement.operationType)
        assertEquals(1_450L, replacement.amountMinor)
        assertEquals(OCCURRED_AT + 10L, replacement.occurredAt)
        assertEquals(false, replacement.isVoided)
        assertEquals(1_450L, repository.observeTotal(SOURCE, OperationType.INCOME, 0L, Long.MAX_VALUE).first())
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations"))
    }

    @Test fun voidSimpleOperationKeepsAuditRowAndExcludesItFromTotals() = runBlocking {
        seedWorkspace(SOURCE)
        val expense = repository.recordExpense(SOURCE, 1_250L, OCCURRED_AT, "Auditable expense")
        val voided = repository.voidSimpleOperation(SOURCE, expense.id)
        assertEquals(true, voided.isVoided)
        assertEquals(true, database.operationDao().getById(SOURCE, expense.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE id = ?", bind = { it.bindText(1, expense.id) }))
        assertEquals(0L, repository.observeTotal(SOURCE, OperationType.EXPENSE, 0L, Long.MAX_VALUE).first())
    }

    @Test fun voidSimpleOperationRejectsAlreadyVoidedAndPurchaseOperations() = runBlocking {
        seedWorkspace(SOURCE)
        val income = repository.recordIncome(SOURCE, 1_000L, OCCURRED_AT, "Income")
        repository.voidSimpleOperation(SOURCE, income.id)
        val repeatedVoid = runCatching {
            repository.voidSimpleOperation(SOURCE, income.id)
        }.exceptionOrNull()

        val product = ProductEntity(
            id = "void-simple-purchase-product", workspaceId = SOURCE, name = "Product",
            internalCode = null, unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT + 1L
        )
        val purchaseVoid = runCatching {
            repository.voidSimpleOperation(SOURCE, purchase.id)
        }.exceptionOrNull()

        assertNotNull(repeatedVoid)
        assertNotNull(purchaseVoid)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(1_000L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE isVoided = 1"))
    }

    @Test fun correctingPaymentRejectsZeroAndNegativeAmountsWithoutMutatingOriginalAllocation() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "invalid-correction-payment-product", workspaceId = SOURCE, name = "Product",
            internalCode = null, unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        val original = repository.recordPayment(SOURCE, purchase.id, 700L, OCCURRED_AT + 1L, "Original")

        listOf(0L, -1L).forEachIndexed { index, invalidAmount ->
            val failure = runCatching {
                repository.updatePayment(SOURCE, original.id, invalidAmount, OCCURRED_AT + 2L + index, "Invalid")
            }.exceptionOrNull()
            assertNotNull("Invalid payment amount $invalidAmount must be rejected.", failure)
            assertEquals(false, database.operationDao().getById(SOURCE, original.id)?.isVoided)
            assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PAYMENT'"))
            assertEquals(1, database.readInt(
                "SELECT COUNT(*) FROM payment_allocations WHERE paymentOperationId = ?",
                bind = { it.bindText(1, original.id) }
            ))
            assertEquals(700L, repository.observePurchaseBalances(SOURCE).first().single().paidAmountMinor)
        }
    }

    @Test fun correctingTransferRejectsZeroAndNegativeAmountsWithoutMutatingEitherSide() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(DESTINATION)
        val original = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT, "Original")

        listOf(0L, -1L).forEachIndexed { index, invalidAmount ->
            val failure = runCatching {
                repository.updateTransfer(
                    SOURCE, original.sourceOperationId, invalidAmount, OCCURRED_AT + 2L + index, "Invalid"
                )
            }.exceptionOrNull()
            assertNotNull("Invalid transfer amount $invalidAmount must be rejected.", failure)
            assertEquals(false, database.operationDao().getById(SOURCE, original.sourceOperationId)?.isVoided)
            assertEquals(false, database.operationDao().getById(DESTINATION, original.destinationOperationId)?.isVoided)
            assertEquals(original, database.operationDao().getTransferForOperation(SOURCE, original.sourceOperationId))
            assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER'"))
            assertEquals(900L, repository.observeTotal(SOURCE, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
            assertEquals(900L, repository.observeTotal(DESTINATION, OperationType.TRANSFER, 0L, Long.MAX_VALUE).first())
        }
    }

    @Test fun correctingPaymentRejectsInvalidDateAndOversizedNoteWithoutMutation() = runBlocking {
        seedWorkspace(SOURCE)
        val product = ProductEntity(
            id = "invalid-metadata-payment-product", workspaceId = SOURCE, name = "Product",
            internalCode = null, unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT
        )
        database.productDao().insertProduct(product)
        val purchase = repository.recordPurchase(
            SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT
        )
        val original = repository.recordPayment(SOURCE, purchase.id, 700L, OCCURRED_AT + 1L, "Original")

        val invalidDate = runCatching {
            repository.updatePayment(SOURCE, original.id, 600L, 0L, "Invalid date")
        }.exceptionOrNull()
        val oversizedNote = runCatching {
            repository.updatePayment(SOURCE, original.id, 600L, OCCURRED_AT + 2L, "x".repeat(2_001))
        }.exceptionOrNull()

        assertNotNull(invalidDate)
        assertNotNull(oversizedNote)
        assertEquals(false, database.operationDao().getById(SOURCE, original.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PAYMENT'"))
        assertEquals(700L, repository.observePurchaseBalances(SOURCE).first().single().paidAmountMinor)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
    }

    @Test fun correctingTransferRejectsInvalidDateAndOversizedNoteWithoutMutation() = runBlocking {
        seedWorkspace(SOURCE)
        seedWorkspace(DESTINATION)
        val original = repository.recordTransfer(SOURCE, DESTINATION, 900L, OCCURRED_AT, "Original")

        val invalidDate = runCatching {
            repository.updateTransfer(SOURCE, original.sourceOperationId, 1_000L, 0L, "Invalid date")
        }.exceptionOrNull()
        val oversizedNote = runCatching {
            repository.updateTransfer(
                SOURCE, original.sourceOperationId, 1_000L, OCCURRED_AT + 2L, "x".repeat(2_001)
            )
        }.exceptionOrNull()

        assertNotNull(invalidDate)
        assertNotNull(oversizedNote)
        assertEquals(false, database.operationDao().getById(SOURCE, original.sourceOperationId)?.isVoided)
        assertEquals(false, database.operationDao().getById(DESTINATION, original.destinationOperationId)?.isVoided)
        assertEquals(original, database.operationDao().getTransferForOperation(SOURCE, original.sourceOperationId))
        assertEquals(2, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'TRANSFER'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))
    }


    @Test fun recordPurchaseReplaysSameRequestWithoutDuplicatingStockOrLines() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("purchase-replay-product")
        val draft = PurchaseLineDraft(product.id, 2_000L, 1_500L)
        val first = repository.recordPurchase(SOURCE, listOf(draft), OCCURRED_AT, "same request", "Supplier", "purchase-replay-1")
        val replay = repository.recordPurchase(SOURCE, listOf(draft), OCCURRED_AT, "same request", "Supplier", "purchase-replay-1")
        assertEquals(first.id, replay.id)
        assertEquals(3_000L, first.amountMinor)
        assertEquals(2_000L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE id = ?", bind = { it.bindText(1, first.id) }))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM purchase_lines WHERE operationId = ?", bind = { it.bindText(1, first.id) }))
        assertEquals(1, database.stockMovementDao().getBySourceOperation(SOURCE, first.id).size)
    }

    @Test fun recordPurchaseRejectsReusedRequestIdWithDifferentPayloadWithoutWrites() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("purchase-request-conflict-product")
        val first = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT, requestId = "purchase-request-conflict")
        val failure = runCatching {
            repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 2_000L, 1_000L)), OCCURRED_AT, requestId = "purchase-request-conflict")
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE operationType = 'PURCHASE'"))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM purchase_requests"))
        assertEquals(1_000L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(false, database.operationDao().getById(SOURCE, first.id)?.isVoided)
    }

    @Test fun recordPurchaseRejectsArchivedProductWithoutPartialWrites() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("archived-purchase-product", isArchived = true)
        val failure = runCatching {
            repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT)
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_requests"))
    }

    @Test fun recordPurchaseRejectsDuplicateProductLinesBeforeWritingAnything() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("duplicate-purchase-product")
        val failure = runCatching {
            repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L), PurchaseLineDraft(product.id, 2_000L, 1_000L)), OCCURRED_AT)
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_lines"))
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
    }

    @Test fun voidPurchaseReversesStockAndPreservesOriginalReceiptForAudit() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("void-purchase-stock-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 2_500L, 800L)), OCCURRED_AT)
        val receipt = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).single()
        val cancelled = repository.voidPurchase(SOURCE, purchase.id)
        assertEquals(true, cancelled.isVoided)
        assertEquals(true, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
        val movements = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id)
        assertEquals(2, movements.size)
        assertTrue(movements.any { it.id == receipt.id && it.movementType == "PURCHASE" })
        val reversal = movements.single { it.movementType == "PURCHASE_REVERSAL" }
        assertEquals(-2_500L, reversal.quantityDeltaMilli)
        assertEquals(receipt.id, reversal.reversalOfMovementId)
    }

    @Test fun voidPurchaseRejectsActivePaymentWithoutChangingPurchaseOrStock() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("paid-purchase-cancel-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 2_000L, 1_000L)), OCCURRED_AT)
        val payment = repository.recordPayment(SOURCE, purchase.id, 500L, OCCURRED_AT + 1L)
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(false, database.operationDao().getById(SOURCE, payment.id)?.isVoided)
        assertEquals(2_000L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1, database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).size)
        assertEquals(500L, repository.observePurchaseBalances(SOURCE).first().single().paidAmountMinor)
    }

    @Test fun voidPurchaseRejectsWhenCurrentStockCannotCoverFullReversal() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("insufficient-reversal-stock-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 2_000L, 1_000L)), OCCURRED_AT)
        database.stockMovementDao().insertAll(listOf(StockMovementEntity(
            id = "consumed-after-purchase", workspaceId = SOURCE, productId = product.id,
            quantityDeltaMilli = -500L, quantityBeforeMilli = 2_000L, quantityAfterMilli = 1_500L,
            movementType = "SALE", sourceOperationId = purchase.id, sourceLineId = null,
            reversalOfMovementId = null, idempotencyKey = "test-consumption",
            occurredAt = OCCURRED_AT + 1L, createdAt = RECORDED_AT + 1L, note = null
        )))
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(1_500L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(2, database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).size)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'PURCHASE_REVERSAL'"))
    }

    @Test fun voidPurchaseRejectsMissingStockReceiptWithoutVoidingPurchase() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("missing-receipt-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT)
        database.stockMovementDao().deleteBySourceOperation(SOURCE, purchase.id)
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'PURCHASE_REVERSAL'"))
    }

    @Test fun voidPurchaseRefreshesLatestPriceFromPreviousActivePurchase() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("latest-price-reversal-product")
        val earlier = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 1_000L)), OCCURRED_AT, requestId = "earlier-price-purchase")
        val latest = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 2_000L)), OCCURRED_AT + 1L, requestId = "latest-price-purchase")
        assertEquals(2_000L, database.productDao().getProduct(SOURCE, product.id)?.latestPurchasePriceMinor)
        repository.voidPurchase(SOURCE, latest.id)
        assertEquals(1_000L, database.productDao().getProduct(SOURCE, product.id)?.latestPurchasePriceMinor)
        assertEquals(false, database.operationDao().getById(SOURCE, earlier.id)?.isVoided)
        assertEquals(true, database.operationDao().getById(SOURCE, latest.id)?.isVoided)
    }

    @Test fun purchaseLineDetailsReconcilePersistedLineTotals() = runBlocking {
        seedWorkspace(SOURCE)
        val productA = seedProduct("purchase-detail-product-a", name = "Product A")
        val productB = seedProduct("purchase-detail-product-b", name = "Product B")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(productA.id, 2_000L, 1_500L), PurchaseLineDraft(productB.id, 1_000L, 2_000L)), OCCURRED_AT)
        val details = repository.getPurchaseLineDetails(SOURCE, purchase.id)
        assertEquals(2, details.size)
        assertEquals(setOf(productA.id, productB.id), details.map { it.productId }.toSet())
        assertEquals(5_000L, details.sumOf { it.lineTotalMinor })
        assertEquals(purchase.amountMinor, details.sumOf { it.lineTotalMinor })
    }


    @Test fun voidPurchaseRejectsPurchaseFromAnotherWorkspaceWithoutMutation() = runBlocking {
        seedWorkspace(SOURCE); seedWorkspace(OTHER)
        val product = seedProduct("wrong-workspace-void-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 500L)), OCCURRED_AT)
        val failure = runCatching { repository.voidPurchase(OTHER, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(1_000L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'PURCHASE_REVERSAL'"))
    }

    @Test fun voidPurchaseRejectsNonPurchaseOperationWithoutMutation() = runBlocking {
        seedWorkspace(SOURCE)
        val expense = repository.recordExpense(SOURCE, 700L, OCCURRED_AT, "Expense")
        val failure = runCatching { repository.voidPurchase(SOURCE, expense.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, expense.id)?.isVoided)
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM operations WHERE id = ?", bind = { it.bindText(1, expense.id) }))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements"))
    }

    @Test fun voidPurchaseRejectsArchivedWorkspaceWithoutChangingPurchaseOrStock() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("archived-workspace-void-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_500L, 600L)), OCCURRED_AT)
        database.workspaceDao().archive(SOURCE, RECORDED_AT + 5L)
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(1_500L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1, database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).size)
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'PURCHASE_REVERSAL'"))
    }

    @Test fun voidPurchaseRejectsAlreadyVoidedPurchaseWithoutAddingAnotherReversal() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("repeat-void-purchase-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 2_000L, 400L)), OCCURRED_AT)
        repository.voidPurchase(SOURCE, purchase.id)
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(true, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'", bind = { it.bindText(1, purchase.id) }))
    }

    @Test fun voidPurchaseRejectsReceiptForWrongProductWithoutPartialReversal() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("receipt-product-original")
        val otherProduct = seedProduct("receipt-product-substituted")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_200L, 500L)), OCCURRED_AT)
        val receipt = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).single()
        database.stockMovementDao().deleteBySourceOperation(SOURCE, purchase.id)
        database.stockMovementDao().insertAll(listOf(receipt.copy(productId = otherProduct.id)))
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1_200L, database.stockMovementDao().getBalance(SOURCE, otherProduct.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'PURCHASE_REVERSAL'"))
    }

    @Test fun voidPurchaseRejectsReceiptQuantityMismatchWithoutPartialReversal() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("receipt-quantity-mismatch-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_200L, 500L)), OCCURRED_AT)
        val receipt = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).single()
        database.stockMovementDao().deleteBySourceOperation(SOURCE, purchase.id)
        database.stockMovementDao().insertAll(listOf(receipt.copy(quantityDeltaMilli = 1_201L)))
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(1_201L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'PURCHASE_REVERSAL'"))
    }

    @Test fun voidPurchaseRejectsReceiptWithWrongMovementTypeWithoutMutation() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("receipt-wrong-type-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 900L, 700L)), OCCURRED_AT)
        val receipt = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).single()
        database.stockMovementDao().deleteBySourceOperation(SOURCE, purchase.id)
        database.stockMovementDao().insertAll(listOf(receipt.copy(movementType = "ADJUSTMENT_IN")))
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(900L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType = 'PURCHASE_REVERSAL'"))
    }

    @Test fun voidPurchaseRejectsReceiptThatAlreadyHasAReversalWithoutAddingAnother() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("preexisting-reversal-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 1_000L, 800L)), OCCURRED_AT)
        val receipt = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id).single()
        database.stockMovementDao().insertAll(listOf(receipt.copy(
            id = "preexisting-purchase-reversal",
            quantityDeltaMilli = -1_000L,
            quantityBeforeMilli = 1_000L,
            quantityAfterMilli = 0L,
            movementType = "PURCHASE_REVERSAL",
            reversalOfMovementId = receipt.id,
            idempotencyKey = "preexisting-reversal-key"
        )))
        val failure = runCatching { repository.voidPurchase(SOURCE, purchase.id) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(false, database.operationDao().getById(SOURCE, purchase.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE reversalOfMovementId = ?", bind = { it.bindText(1, receipt.id) }))
    }

    @Test fun voidPurchaseCanProceedAfterItsLinkedPaymentIsVoided() = runBlocking {
        seedWorkspace(SOURCE)
        val product = seedProduct("voided-payment-purchase-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(PurchaseLineDraft(product.id, 2_000L, 900L)), OCCURRED_AT)
        val payment = repository.recordPayment(SOURCE, purchase.id, 500L, OCCURRED_AT + 1L, "Partial payment")
        repository.voidLinkedOperation(SOURCE, payment.id)
        val cancelled = repository.voidPurchase(SOURCE, purchase.id)
        assertEquals(true, cancelled.isVoided)
        assertEquals(true, database.operationDao().getById(SOURCE, payment.id)?.isVoided)
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, product.id))
        assertEquals(1, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceOperationId = ? AND movementType = 'PURCHASE_REVERSAL'", bind = { it.bindText(1, purchase.id) }))
        assertTrue(repository.observePurchaseBalances(SOURCE).first().none { it.purchaseOperationId == purchase.id })
    }

    @Test fun voidMultiLinePurchaseCreatesOneAuditedReversalPerReceipt() = runBlocking {
        seedWorkspace(SOURCE)
        val first = seedProduct("multi-void-first-product")
        val second = seedProduct("multi-void-second-product")
        val purchase = repository.recordPurchase(SOURCE, listOf(
            PurchaseLineDraft(first.id, 1_250L, 800L),
            PurchaseLineDraft(second.id, 2_500L, 300L)
        ), OCCURRED_AT)
        val receipts = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id)
        assertEquals(2, receipts.size)
        repository.voidPurchase(SOURCE, purchase.id)
        val movements = database.stockMovementDao().getBySourceOperation(SOURCE, purchase.id)
        val reversals = movements.filter { it.movementType == "PURCHASE_REVERSAL" }
        assertEquals(2, reversals.size)
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, first.id))
        assertEquals(0L, database.stockMovementDao().getBalance(SOURCE, second.id))
        receipts.forEach { receipt ->
            val reversal = reversals.single { it.reversalOfMovementId == receipt.id }
            assertEquals(-receipt.quantityDeltaMilli, reversal.quantityDeltaMilli)
            assertEquals(receipt.sourceLineId, reversal.sourceLineId)
        }
    }

    private suspend fun seedProduct(id: String, name: String = "Product", isArchived: Boolean = false): ProductEntity {
        val product = ProductEntity(
            id = id, workspaceId = SOURCE, name = name, internalCode = null,
            unit = "piece", latestPurchasePriceMinor = null, latestPurchaseAt = null,
            createdAt = RECORDED_AT, updatedAt = RECORDED_AT, isArchived = isArchived
        )
        database.productDao().insertProduct(product)
        return product
    }

    private suspend fun seedWorkspace(id: String, currency: String = "DZD") {
        database.workspaceDao().insert(WorkspaceEntity(id, id, "wallet", "green", currency, RECORDED_AT, RECORDED_AT))
    }
    private companion object {
        const val SOURCE = "financial-source"
        const val DESTINATION = "financial-destination"
        const val OTHER = "financial-other"
        const val OCCURRED_AT = 1_800_000_000_000L
        const val RECORDED_AT = 1_800_000_100_000L
    }
}
