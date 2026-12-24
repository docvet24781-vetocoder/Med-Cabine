package com.medcabine.app.ui

import android.content.Context
import android.widget.FrameLayout
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
