package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class OperationRepositoryGateTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val gate = DatabaseOperationGate(1L)
    private val operations = OperationRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao(),
        operationGate = gate
    )
    private val dashboard = DashboardRepository(
        operationDao = database.operationDao(),
        zoneId = ZoneOffset.UTC,
        operationGate = gate
    )

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun everyOperationReadFlowHoldsLeaseUntilCollectorIsCancelled() = runBlocking {
        assertObservationLease(operations.observeOperations(WORKSPACE_ID))
        assertObservationLease(operations.observeHistory(WORKSPACE_ID, OperationHistoryFilter()))
        assertObservationLease(
            operations.observeTotal(
                WORKSPACE_ID,
                OperationType.PURCHASE,
                FROM_TIME,
                TO_TIME
            )
        )
        assertObservationLease(operations.observeOpenPurchaseBalances(WORKSPACE_ID))
    }

    @Test
    fun dashboardCombinedFlowHoldsOneSessionLeaseUntilCollectorIsCancelled() = runBlocking {
        assertObservationLease(
            dashboard.observeDashboard(
                workspaceId = WORKSPACE_ID,
                monthCount = 3,
                now = NOW
            )
        )
    }

    @Test
    fun purchasePaymentExpenseIncomeAndTransferWritesAreRejectedDuringQuiescence() = runBlocking {
        gate.awaitQuiescence()

        val attempts = listOf(
            runCatching {
                operations.recordPurchase(
                    WORKSPACE_ID,
                    listOf(PurchaseLineDraft(PRODUCT_ID, 1_000L, 100L))
                )
            },
            runCatching { operations.recordExpense(WORKSPACE_ID, 100L) },
            runCatching { operations.recordIncome(WORKSPACE_ID, 100L) },
            runCatching { operations.recordPayment(WORKSPACE_ID, PURCHASE_ID, 50L) },
            runCatching { operations.recordTransfer(WORKSPACE_ID, OTHER_WORKSPACE_ID, 100L) }
        )

        assertTrue("Every write path must be rejected after quiescence begins.", attempts.all { it.isFailure })
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM operations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_lines"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM payment_allocations"))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM workspace_transfers"))
        assertEquals(0, gate.snapshot().activeOperations)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    private suspend fun CoroutineScope.assertObservationLease(flow: Flow<*>) {
        val firstEmission = CompletableDeferred<Unit>()
        val collector = launch {
            flow.collect { firstEmission.complete(Unit) }
        }

        try {
            withTimeout(5_000L) { firstEmission.await() }
            assertEquals(1, gate.snapshot().activeObservations)
            assertEquals(1, gate.snapshot().activeLeases)
        } finally {
            collector.cancelAndJoin()
        }

        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    private companion object {
        const val WORKSPACE_ID = "operation-gate-workspace"
        const val OTHER_WORKSPACE_ID = "operation-gate-other-workspace"
        const val PRODUCT_ID = "operation-gate-product"
        const val PURCHASE_ID = "operation-gate-purchase"
        const val FROM_TIME = 1_700_000_000_000L
        const val TO_TIME = 1_900_000_000_000L
        const val NOW = 1_800_000_000_000L
    }
}
