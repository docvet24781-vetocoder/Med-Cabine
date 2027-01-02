package com.medcabine.app.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import android.widget.FrameLayout
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.R
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.SaleRepository
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.StockMovementEntity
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
class SaleScreenComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: MedCabineDatabase
    private lateinit var workspace: WorkspaceEntity
    private lateinit var product: ProductEntity
    private lateinit var saleRepository: SaleRepository
    private lateinit var context: Context

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

        workspace = WorkspaceEntity(
            id = "sale-ui-workspace",
            name = "Sale UI workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        )
        database.workspaceDao().insert(workspace)

        product = ProductEntity(
            id = "sale-ui-product",
            workspaceId = workspace.id,
            name = "Sale UI product",
            internalCode = null,
            unit = "piece",
            latestPurchasePriceMinor = null,
            latestPurchaseAt = null,
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        )
        database.productDao().insertProduct(product)
        database.stockMovementDao().insertAll(
            listOf(
                StockMovementEntity(
                    id = "sale-ui-opening-stock",
                    workspaceId = workspace.id,
                    productId = product.id,
                    quantityDeltaMilli = 5_000L,
                    quantityBeforeMilli = 0L,
                    quantityAfterMilli = 5_000L,
                    movementType = "ADJUSTMENT_IN",
                    sourceOperationId = null,
                    sourceLineId = null,
                    reversalOfMovementId = null,
                    idempotencyKey = "sale-ui-opening-stock",
                    occurredAt = FIXED_TIME,
                    createdAt = FIXED_TIME,
                    note = "Opening stock"
                )
            )
        )
        saleRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao()
        ) { FIXED_TIME }
    }

    @After
    fun tearDown() {
        // Replacing the host view detaches the Compose composition and its Flow collectors.
        composeRule.activity.runOnUiThread {
            composeRule.activity.setContentView(FrameLayout(composeRule.activity))
        }
        composeRule.waitForIdle()
        if (::database.isInitialized) database.close()
    }

    @Test
    fun userCanCreateInspectAndCancelSaleWithoutLosingStockAudit() {
        val catalogueRepository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        ) { FIXED_TIME }
        val viewModel = SaleViewModel(catalogueRepository, saleRepository)

        composeRule.setContent {
            SaleScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithText(context.getString(R.string.sale_product_search))
            .performTextInput("Sale UI product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Sale UI product").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-product-result-${product.id}").performClick()

        composeRule.onNodeWithTag("sale-unit-price-${product.id}")
            .performTextInput("2.50")
        // The enabled state is the locale-independent proof that quantity and price parsed
        // and the sale total passed the same validation used by the production button.
        composeRule.onNodeWithTag("sale-confirm-button").assertIsEnabled()
        composeRule.onNodeWithTag("sale-customer-name")
            .performTextInput("UI Customer")

        composeRule.onNodeWithTag("sale-customer-name").performImeAction()
        composeRule.onNodeWithTag("sale-confirm-button").performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-confirm-dialog-title", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-confirm-dialog-title", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.confirm)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking { saleRepository.observeSales(workspace.id).first().isNotEmpty() }
        }
        val recorded = runBlocking { saleRepository.observeSales(workspace.id).first().single() }
        assertEquals("UI Customer", recorded.customerName)
        assertEquals(250L, recorded.amountMinor)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sale-screen-list").performScrollToNode(hasText("UI Customer"))
        assertEquals(4_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, product.id) })

        composeRule.onNodeWithText("UI Customer").performClick()
        composeRule.onNodeWithText(context.getString(R.string.sale_details_title)).assertIsDisplayed()
        // The detail dialog subscribes to sale lines through a lifecycle-aware Flow.
        // Wait for the database emission instead of asserting during the initial empty state.
        val recordedLines = runBlocking {
            saleRepository.observeSaleLines(workspace.id, recorded.id).first()
        }
        assertEquals(1, recordedLines.size)
        assertEquals("Sale UI product", recordedLines.single().productName)
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("sale-detail-line-${recordedLines.single().id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-detail-line-${recordedLines.single().id}").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.sale_cancel_action)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.sale_cancel_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.confirm)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                saleRepository.observeSales(workspace.id).first().singleOrNull()?.isVoided == true
            }
        }
        assertTrue(runBlocking { database.operationDao().getById(workspace.id, recorded.id)?.isVoided == true })
        assertEquals(5_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, product.id) })
        assertEquals(
            1,
            runBlocking { database.stockMovementDao().getBySourceOperation(workspace.id, recorded.id) }
                .count { it.movementType == "SALE_REVERSAL" }
        )
    }


    @Test
    fun userCanEditSaleAndKeepOriginalAuditAndCorrectStock() {
        val catalogueRepository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        ) { FIXED_TIME }
        val viewModel = SaleViewModel(catalogueRepository, saleRepository)

        composeRule.setContent {
            SaleScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithText(context.getString(R.string.sale_product_search))
            .performTextInput("Sale UI product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Sale UI product").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-product-result-${product.id}").performClick()
        composeRule.onNodeWithTag("sale-unit-price-${product.id}").performTextInput("2.50")
        composeRule.onNodeWithTag("sale-customer-name").performTextInput("Edit UI Customer")
        composeRule.onNodeWithTag("sale-customer-name").performImeAction()
        composeRule.onNodeWithTag("sale-confirm-button").performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-confirm-dialog-title", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.confirm)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking { saleRepository.observeSales(workspace.id).first().size == 1 }
        }
        val original = runBlocking { saleRepository.observeSales(workspace.id).first().single() }
        assertEquals(4_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, product.id) })

        // Repository persistence can complete before the screen's sales Flow has recomposed.
        // Wait for the actual history row, scroll it into the LazyColumn viewport, then open it.
        composeRule.waitForIdle()
        // LazyColumn does not compose off-screen history rows. Waiting for a row
        // node before scrolling can therefore never succeed; scroll the lazy list
        // directly and let its semantics action materialize the keyed item.
        composeRule.onNodeWithTag("sale-screen-list")
            .performScrollToNode(hasTestTag("sale-history-${original.id}"))
        composeRule.onNodeWithTag("sale-history-${original.id}").performClick()
        composeRule.onNodeWithText(context.getString(R.string.sale_details_title)).assertIsDisplayed()
        // The edit action stays disabled until the detail Flow has delivered its sale lines.
        // Wait for the actual line in the dialog, then target the stable action tag.
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(
                "Sale UI product",
                substring = true,
                useUnmergedTree = true
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-edit-action").assertIsEnabled().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-quantity-${product.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-quantity-${product.id}").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("sale-quantity-${product.id}").performTextInput("2")
        composeRule.onNodeWithTag("sale-unit-price-${product.id}").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("sale-unit-price-${product.id}").performTextInput("3.00")
        composeRule.onNodeWithTag("sale-confirm-button").performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-confirm-dialog-title", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.confirm)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                saleRepository.observeSales(workspace.id).first().size == 2 &&
                    saleRepository.observeSales(workspace.id).first().any { it.id != original.id && !it.isVoided }
            }
        }
        val history = runBlocking { saleRepository.observeSales(workspace.id).first() }
        val replacement = history.single { it.id != original.id }
        assertTrue(history.single { it.id == original.id }.isVoided)
        assertTrue(!replacement.isVoided)
        assertEquals(600L, replacement.amountMinor)
        assertEquals(3_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, product.id) })
        val originalMovements = runBlocking {
            database.stockMovementDao().getBySourceOperation(workspace.id, original.id)
        }
        val editReversals = originalMovements.filter { it.movementType == "SALE_EDIT_REVERSAL" }
        assertEquals(1, editReversals.size)
        assertEquals(originalMovements.single { it.movementType == "SALE" }.id, editReversals.single().reversalOfMovementId)
        assertEquals(1, runBlocking {
            database.stockMovementDao().getBySourceOperation(workspace.id, replacement.id)
                .count { it.movementType == "SALE" }
        })
    }


    @Test
    fun requestedHistorySaleOpensDetailsAndEntersExistingCorrectionFlow() {
        val sale = runBlocking {
            saleRepository.recordSale(
                workspace.id,
                listOf(com.medcabine.app.data.SaleLineDraft(product.id, 1_000L, 800L)),
                occurredAt = FIXED_TIME + 10L,
                customerName = "History customer",
                note = "Opened from operation history"
            )
        }
        val catalogueRepository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        ) { FIXED_TIME }
        val viewModel = SaleViewModel(catalogueRepository, saleRepository)

        composeRule.setContent {
            SaleScreen(
                workspace = workspace,
                viewModel = viewModel,
                onBack = {},
                initialEditSaleId = sale.id
            )
        }

        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(context.getString(R.string.sale_details_title))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-edit-action").assertIsEnabled().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(context.getString(R.string.sale_edit_loaded))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(runBlocking {
            database.operationDao().getById(workspace.id, sale.id)?.isVoided == false
        })
        assertEquals(4_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, product.id) })
    }

    @Test
    fun emptySaleCannotBeSubmitted() {
        launchSaleScreen()

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-confirm-button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-confirm-button").assertIsNotEnabled()
        assertTrue(runBlocking { saleRepository.observeSales(workspace.id).first().isEmpty() })
    }

    @Test
    fun zeroQuantityAndInvalidPriceKeepSaleSubmissionDisabled() {
        launchSaleScreen()
        addProductToSale()

        composeRule.onNodeWithTag("sale-quantity-${product.id}")
            .performScrollTo()
            .performTextClearance()
        composeRule.onNodeWithTag("sale-quantity-${product.id}").performTextInput("0")
        composeRule.onNodeWithTag("sale-unit-price-${product.id}")
            .performScrollTo()
            .performTextInput("2.50")
        composeRule.onNodeWithTag("sale-confirm-button").assertIsNotEnabled()

        composeRule.onNodeWithTag("sale-quantity-${product.id}")
            .performScrollTo()
            .performTextClearance()
        composeRule.onNodeWithTag("sale-quantity-${product.id}").performTextInput("1")
        composeRule.onNodeWithTag("sale-unit-price-${product.id}")
            .performScrollTo()
            .performTextClearance()
        composeRule.onNodeWithTag("sale-unit-price-${product.id}").performTextInput("not-a-price")
        composeRule.onNodeWithTag("sale-confirm-button").assertIsNotEnabled()
        assertTrue(runBlocking { saleRepository.observeSales(workspace.id).first().isEmpty() })
    }

    @Test
    fun addingSameProductTwiceShowsDuplicateFeedbackWithoutDuplicatingSaleLine() {
        launchSaleScreen()
        addProductToSale()

        composeRule.onNodeWithText(context.getString(R.string.sale_product_search))
            .performTextInput("Sale UI product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-product-result-${product.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-product-result-${product.id}").performClick()

        composeRule.onNodeWithTag("sale-feedback").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.sale_duplicate_product)).assertIsDisplayed()
        assertEquals(
            1,
            composeRule.onAllNodesWithTag("sale-quantity-${product.id}").fetchSemanticsNodes().size
        )
        composeRule.onNodeWithTag("sale-screen-list")
            .performScrollToNode(hasTestTag("sale-confirm-button"))
        composeRule.onNodeWithTag("sale-confirm-button").assertIsNotEnabled()
    }

    @Test
    fun deletingSaleLineRequiresConfirmationAndCancelKeepsTheLine() {
        launchSaleScreen()
        addProductToSale()

        composeRule.onNodeWithTag("sale-remove-line-${product.id}").performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.sale_remove_line_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        composeRule.onNodeWithTag("sale-quantity-${product.id}").assertIsDisplayed()

        composeRule.onNodeWithTag("sale-remove-line-${product.id}").performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.sale_remove_line_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("sale-remove-line-confirm").performClick()
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithTag("sale-quantity-${product.id}").fetchSemanticsNodes().isEmpty()
        )
        composeRule.onNodeWithTag("sale-confirm-button").assertIsNotEnabled()
    }

    @Test
    fun dismissingSaleConfirmationDoesNotCreateOperationOrConsumeStock() {
        launchSaleScreen()
        addProductToSale()
        composeRule.onNodeWithTag("sale-unit-price-${product.id}")
            .performScrollTo()
            .performTextInput("2.50")
        composeRule.onNodeWithTag("sale-confirm-button").performScrollTo().performClick()

        composeRule.onNodeWithTag("sale-confirm-dialog-title", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        composeRule.waitForIdle()

        assertTrue(runBlocking { saleRepository.observeSales(workspace.id).first().isEmpty() })
        assertEquals(5_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, product.id) })
        composeRule.onNodeWithTag("sale-confirm-button").assertIsEnabled()
    }

    private fun launchSaleScreen() {
        val catalogueRepository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        ) { FIXED_TIME }
        composeRule.setContent {
            SaleScreen(
                workspace = workspace,
                viewModel = SaleViewModel(catalogueRepository, saleRepository),
                onBack = {}
            )
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-confirm-button").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun addProductToSale() {
        composeRule.onNodeWithText(context.getString(R.string.sale_product_search))
            .performTextInput("Sale UI product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-product-result-${product.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-product-result-${product.id}").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("sale-quantity-${product.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
