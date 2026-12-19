package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.local.ProductEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
