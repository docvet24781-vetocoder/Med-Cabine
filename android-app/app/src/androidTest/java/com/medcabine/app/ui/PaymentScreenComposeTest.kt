package com.medcabine.app.ui

import android.content.Context
import android.widget.FrameLayout
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.activity.ComponentActivity
import com.medcabine.app.R
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.PurchaseLineDraft
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaymentScreenComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MedCabineDatabase
    private lateinit var workspace: WorkspaceEntity
    private lateinit var repository: OperationRepository
    private lateinit var purchaseId: String

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        workspace = WorkspaceEntity(
            id = "payment-ui-workspace",
            name = "Payment UI workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        )
        database.workspaceDao().insert(workspace)
        database.productDao().insertProduct(
            ProductEntity(
                id = "payment-ui-product",
                workspaceId = workspace.id,
                name = "Payment UI product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
        )
        repository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            now = { FIXED_TIME }
        )
        purchaseId = repository.recordPurchase(
            workspaceId = workspace.id,
            lines = listOf(PurchaseLineDraft("payment-ui-product", 1_000L, 10_000L)),
            occurredAt = FIXED_TIME,
            supplierName = "UI paid supplier",
            note = "Fully paid UI verification",
            requestId = "payment-ui-full-payment"
        ).id
    }

    @After
    fun tearDown() {
        composeRule.activity.runOnUiThread {
            composeRule.activity.setContentView(FrameLayout(composeRule.activity))
        }
        composeRule.waitForIdle()
        if (::database.isInitialized) database.close()
    }

    @Test
    fun fullyPaidPurchaseRemainsVisibleInPaidFilterAndCannotReceiveAnotherPayment() {
        val viewModel = PaymentViewModel(repository)
        composeRule.setContent {
            PaymentScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithText("UI paid supplier").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.add_payment))
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.record_payment)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.confirm)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                viewModel.observePurchases(workspace.id).first().singleOrNull()
                    ?.let { it.purchaseAmountMinor - it.paidAmountMinor == 0L } == true
            }
        }
        assertEquals(10_000L, runBlocking {
            database.operationDao().allocatedAmount(purchaseId)
        })

        composeRule.onNodeWithText(context.getString(R.string.payment_filter_paid))
            .performClick()
        composeRule.onNodeWithText("UI paid supplier").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.purchase_paid_status))
            .performScrollTo().assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText(context.getString(R.string.add_payment))
                .fetchSemanticsNodes().isEmpty()
        )
    }


    @Test
    fun partialPaymentUpdatesPaidAndOutstandingBalancesInTheScreen() {
        launchPaymentScreen()
        composeRule.onNodeWithText(context.getString(R.string.add_payment))
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("payment-single-amount")
            .performTextClearance()
        composeRule.onNodeWithTag("payment-single-amount").performTextInput("25.00")
        composeRule.onNodeWithTag("payment-single-confirm").performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                repository.observePurchaseBalances(workspace.id).first().singleOrNull()
                    ?.let { it.paidAmountMinor == 2_500L && it.outstandingAmountMinor == 7_500L } == true
            }
        }
        val balance = runBlocking { repository.observePurchaseBalances(workspace.id).first().single() }
        assertEquals(2_500L, balance.paidAmountMinor)
        assertEquals(7_500L, balance.outstandingAmountMinor)
    }

    @Test
    fun overpaymentIsRejectedBeforeAnyPaymentIsRecorded() {
        launchPaymentScreen()
        composeRule.onNodeWithText(context.getString(R.string.add_payment))
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("payment-single-amount")
            .performTextClearance()
        composeRule.onNodeWithTag("payment-single-amount").performTextInput("100.01")

        composeRule.onNodeWithText(context.getString(R.string.payment_exceeds_balance)).assertIsDisplayed()
        composeRule.onNodeWithTag("payment-single-confirm").assertIsNotEnabled()
        assertEquals(0L, runBlocking { database.operationDao().allocatedAmount(purchaseId) })
        assertEquals(10_000L, runBlocking {
            repository.observePurchaseBalances(workspace.id).first().single().outstandingAmountMinor
        })
    }

    @Test
    fun cancellingPaymentDialogLeavesPurchaseBalanceAndAllocationUntouched() {
        launchPaymentScreen()
        composeRule.onNodeWithText(context.getString(R.string.add_payment))
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("payment-single-cancel").performClick()

        composeRule.waitForIdle()
        assertEquals(0L, runBlocking { database.operationDao().allocatedAmount(purchaseId) })
        assertEquals(10_000L, runBlocking {
            repository.observePurchaseBalances(workspace.id).first().single().outstandingAmountMinor
        })
    }

    @Test
    fun multiplePaymentAllocatesOldestSelectedPurchaseFirstAcrossTwoSuppliers() = runBlocking {
        val olderPurchaseId = repository.recordPurchase(
            workspaceId = workspace.id,
            lines = listOf(PurchaseLineDraft("payment-ui-product", 1_000L, 5_000L)),
            occurredAt = FIXED_TIME - 1_000L,
            supplierName = "Older UI supplier",
            note = "Oldest first",
            requestId = "payment-ui-older-purchase"
        ).id
        launchPaymentScreen()

        composeRule.onNodeWithText(context.getString(R.string.payment_select_multiple))
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("payment-select-$olderPurchaseId").performClick()
        composeRule.onNodeWithTag("payment-select-$purchaseId").performClick()
        composeRule.onNodeWithTag("payment-multiple-open").performClick()
        composeRule.onNodeWithTag("payment-multiple-amount")
            .performTextClearance()
        composeRule.onNodeWithTag("payment-multiple-amount").performTextInput("75.00")
        composeRule.onNodeWithTag("payment-multiple-confirm").performClick()

        composeRule.waitUntil(5_000) {
            val balances = runBlocking { repository.observePurchaseBalances(workspace.id).first() }
            balances.size == 2 && balances.firstOrNull { it.purchaseOperationId == olderPurchaseId }
                ?.outstandingAmountMinor == 0L &&
                balances.firstOrNull { it.purchaseOperationId == purchaseId }
                    ?.paidAmountMinor == 2_500L
        }
        val balances = repository.observePurchaseBalances(workspace.id).first()
        assertEquals(0L, balances.single { it.purchaseOperationId == olderPurchaseId }.outstandingAmountMinor)
        assertEquals(5_000L, balances.single { it.purchaseOperationId == purchaseId }.outstandingAmountMinor)
        assertEquals(5_000L, database.operationDao().allocatedAmount(olderPurchaseId))
        assertEquals(2_500L, database.operationDao().allocatedAmount(purchaseId))
    }

    @Test
    fun paidAndUnpaidFiltersShowOnlyPurchasesMatchingTheirBalanceState() {
        val paidPurchaseId = runBlocking {
            val purchase = repository.recordPurchase(
                workspaceId = workspace.id,
                lines = listOf(PurchaseLineDraft("payment-ui-product", 1_000L, 3_000L)),
                occurredAt = FIXED_TIME + 1_000L,
                supplierName = "Already paid supplier",
                note = null,
                requestId = "payment-ui-paid-purchase"
            )
            repository.recordPayment(workspace.id, purchase.id, 3_000L, FIXED_TIME + 2_000L, "Paid in full")
            purchase.id
        }
        launchPaymentScreen()

        composeRule.onNodeWithText(context.getString(R.string.payment_filter_paid)).performClick()
        composeRule.onNodeWithText("Already paid supplier").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("UI paid supplier").fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithText(context.getString(R.string.payment_filter_unpaid)).performClick()
        composeRule.onNodeWithText("UI paid supplier").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Already paid supplier").fetchSemanticsNodes().isEmpty())
        assertTrue(runBlocking { repository.observePurchaseBalances(workspace.id).first() }
            .single { it.purchaseOperationId == paidPurchaseId }.outstandingAmountMinor == 0L)
    }

    private fun launchPaymentScreen() {
        composeRule.setContent {
            PaymentScreen(
                workspace = workspace,
                viewModel = PaymentViewModel(repository),
                onBack = {}
            )
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("UI paid supplier").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
