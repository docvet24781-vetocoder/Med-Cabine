package com.medcabine.app.ui

import android.content.Context
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.R
import com.medcabine.app.data.readInt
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

/**
 * Independent end-to-end sale acceptance journeys. These exercise the Compose form,
 * repository transaction, persisted sale lines, and stock ledger together.
 */
@RunWith(AndroidJUnit4::class)
class SaleScreenAcceptanceBatchTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MedCabineDatabase
    private lateinit var workspace: WorkspaceEntity
    private lateinit var productA: ProductEntity
    private lateinit var saleRepository: SaleRepository

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MedCabineDatabase::class.java)
            .setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        workspace = WorkspaceEntity(
            id = "sale-acceptance-workspace",
            name = "Sale acceptance",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        )
        database.workspaceDao().insert(workspace)
        productA = createProduct("sale-acceptance-a", "Acceptance product A")
        addOpeningStock(productA, 5_000L)
        saleRepository = SaleRepository(
            database, database.operationDao(), database.productDao(), database.stockMovementDao()
        ) { FIXED_TIME }
    }

    @After
    fun tearDown() {
        composeRule.activity.runOnUiThread {
            composeRule.activity.setContentView(FrameLayout(composeRule.activity))
        }
        composeRule.waitForIdle()
        if (::database.isInitialized) database.close()
    }

    private suspend fun createProduct(id: String, name: String) =
        ProductEntity(id, workspace.id, name, null, "piece", null, null, FIXED_TIME, FIXED_TIME)
            .also { database.productDao().insertProduct(it) }

    private suspend fun addOpeningStock(product: ProductEntity, quantityMilli: Long) {
        database.stockMovementDao().insertAll(
            listOf(StockMovementEntity(
                id = "opening-${product.id}",
                workspaceId = workspace.id,
                productId = product.id,
                quantityDeltaMilli = quantityMilli,
                quantityBeforeMilli = 0L,
                quantityAfterMilli = quantityMilli,
                movementType = "ADJUSTMENT_IN",
                sourceOperationId = null,
                sourceLineId = null,
                reversalOfMovementId = null,
                idempotencyKey = "opening-${product.id}",
                occurredAt = FIXED_TIME,
                createdAt = FIXED_TIME,
                note = "Opening stock"
            ))
        )
    }

    private fun launchScreen() {
        val catalogue = CatalogueRepository(
            database, database.productDao(), database.productCodeDao()
        ) { FIXED_TIME }
        composeRule.setContent {
            SaleScreen(workspace, SaleViewModel(catalogue, saleRepository), onBack = {})
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("sale-confirm-button").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun addProduct(product: ProductEntity) {
        val search = context.getString(R.string.sale_product_search)
        composeRule.onNodeWithText(search).performTextClearance()
        composeRule.onNodeWithText(search).performTextInput(product.name)
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("sale-product-result-${product.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sale-product-result-${product.id}").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("sale-quantity-${product.id}").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun setLine(product: ProductEntity, quantity: String, unitPrice: String) {
        val quantityField = composeRule.onNodeWithTag("sale-quantity-${product.id}")
        quantityField.performScrollTo().performTextClearance()
        quantityField.performTextInput(quantity)
        val priceField = composeRule.onNodeWithTag("sale-unit-price-${product.id}")
        priceField.performScrollTo().performTextClearance()
        priceField.performTextInput(unitPrice)
    }

    private fun confirmSave() {
        // The confirm button is in a LazyColumn item that may not be composed yet.
        composeRule.onNodeWithTag("sale-screen-list")
            .performScrollToNode(hasTestTag("sale-confirm-button"))
        composeRule.onNodeWithTag("sale-confirm-button").performClick()
        composeRule.onNodeWithTag("sale-confirm-dialog-title", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.confirm)).performClick()
    }

    @Test
    fun exactAvailableStockCanBeSoldAndLedgerReachesZero() = runBlocking {
        launchScreen()
        addProduct(productA)
        setLine(productA, "5", "2.50")
        composeRule.onNodeWithTag("sale-confirm-button").assertIsEnabled()
        confirmSave()
        composeRule.waitUntil(10_000) { runBlocking { saleRepository.observeSales(workspace.id).first().size == 1 } }
        val sale = saleRepository.observeSales(workspace.id).first().single()
        assertEquals(1_250L, sale.amountMinor)
        assertEquals(0L, database.stockMovementDao().getBalance(workspace.id, productA.id))
        assertEquals(5_000L, database.stockMovementDao().getBySourceOperation(workspace.id, sale.id)
            .single { it.movementType == "SALE" }.quantityDeltaMilli * -1L)
    }

    @Test
    fun insufficientStockRejectsSaleWithoutPartialOperationOrMovement() = runBlocking {
        launchScreen()
        addProduct(productA)
        setLine(productA, "6", "2.50")
        confirmSave()
        // Error feedback is rendered near the top of the LazyColumn; after
        // confirming at the bottom it may be off-screen and absent from semantics.
        composeRule.onNodeWithTag("sale-screen-list")
            .performScrollToNode(hasTestTag("sale-feedback"))
        composeRule.onNodeWithTag("sale-feedback").assertIsDisplayed()
        assertTrue(saleRepository.observeSales(workspace.id).first().isEmpty())
        assertEquals(5_000L, database.stockMovementDao().getBalance(workspace.id, productA.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE workspaceId=? AND productId=? AND movementType='SALE'",
            bind = { it.bindText(1, workspace.id); it.bindText(2, productA.id) }))
    }

    @Test
    fun fractionalQuantityPersistsExactMilliUnitsAndRoundedMinorAmount() = runBlocking {
        launchScreen()
        addProduct(productA)
        setLine(productA, "0.5", "2.50")
        confirmSave()
        composeRule.waitUntil(10_000) { runBlocking { saleRepository.observeSales(workspace.id).first().size == 1 } }
        val sale = saleRepository.observeSales(workspace.id).first().single()
        val line = saleRepository.observeSaleLines(workspace.id, sale.id).first().single()
        assertEquals(500L, line.quantityMilli)
        assertEquals(125L, sale.amountMinor)
        assertEquals(4_500L, database.stockMovementDao().getBalance(workspace.id, productA.id))
    }

    @Test
    fun editingQuantityRecalculatesPersistedSaleTotal() = runBlocking {
        launchScreen()
        addProduct(productA)
        setLine(productA, "2", "2.50")
        setLine(productA, "3", "2.50")
        confirmSave()
        composeRule.waitUntil(10_000) { runBlocking { saleRepository.observeSales(workspace.id).first().size == 1 } }
        assertEquals(750L, saleRepository.observeSales(workspace.id).first().single().amountMinor)
        assertEquals(2_000L, database.stockMovementDao().getBalance(workspace.id, productA.id))
    }

    @Test
    fun twoProductSalePostsBothLinesAndKeepsBalancesIndependent() = runBlocking {
        val productB = createProduct("sale-acceptance-b", "Acceptance product B")
        addOpeningStock(productB, 3_000L)
        launchScreen()
        addProduct(productA)
        setLine(productA, "2", "2.00")
        addProduct(productB)
        setLine(productB, "1", "4.00")
        confirmSave()
        composeRule.waitUntil(10_000) { runBlocking { saleRepository.observeSales(workspace.id).first().size == 1 } }
        val sale = saleRepository.observeSales(workspace.id).first().single()
        val lines = saleRepository.observeSaleLines(workspace.id, sale.id).first()
        assertEquals(2, lines.size)
        assertEquals(800L, sale.amountMinor)
        assertEquals(3_000L, database.stockMovementDao().getBalance(workspace.id, productA.id))
        assertEquals(2_000L, database.stockMovementDao().getBalance(workspace.id, productB.id))
    }

    @Test
    fun multiProductSaleWithOneInsufficientLineRollsBackEveryProduct() = runBlocking {
        val productB = createProduct("sale-acceptance-b-low", "Acceptance product B low")
        addOpeningStock(productB, 500L)
        launchScreen()
        addProduct(productA)
        setLine(productA, "2", "2.00")
        addProduct(productB)
        setLine(productB, "1", "4.00")
        confirmSave()
        // The feedback item is inside the LazyColumn and is not part of the
        // semantics tree until it is brought into the composed viewport.
        composeRule.onNodeWithTag("sale-screen-list")
            .performScrollToNode(hasTestTag("sale-feedback"))
        composeRule.onNodeWithTag("sale-feedback").assertIsDisplayed()
        assertTrue(saleRepository.observeSales(workspace.id).first().isEmpty())
        assertEquals(5_000L, database.stockMovementDao().getBalance(workspace.id, productA.id))
        assertEquals(500L, database.stockMovementDao().getBalance(workspace.id, productB.id))
        assertEquals(0, database.readInt("SELECT COUNT(*) FROM stock_movements WHERE movementType='SALE'"))
    }

    @Test
    fun customerAndNoteArePersistedWithSale() = runBlocking {
        launchScreen()
        addProduct(productA)
        setLine(productA, "1", "2.50")
        composeRule.onNodeWithTag("sale-customer-name").performTextInput("Clinic customer")
        composeRule.onNodeWithText(context.getString(R.string.note_optional)).performTextInput("Urgent delivery")
        confirmSave()
        composeRule.waitUntil(10_000) { runBlocking { saleRepository.observeSales(workspace.id).first().size == 1 } }
        val sale = saleRepository.observeSales(workspace.id).first().single()
        assertEquals("Clinic customer", sale.customerName)
        assertEquals("Urgent delivery", sale.note)
    }

    @Test
    fun invalidPriceAfterValidQuantityPreventsAnySale() {
        launchScreen()
        addProduct(productA)
        setLine(productA, "1", "not-a-price")
        composeRule.onNodeWithTag("sale-confirm-button").assertIsNotEnabled()
        assertTrue(runBlocking { saleRepository.observeSales(workspace.id).first().isEmpty() })
        assertEquals(5_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, productA.id) })
    }

    @Test
    fun emptyProductSearchDoesNotCreateAnOperation() {
        launchScreen()
        val search = context.getString(R.string.sale_product_search)
        composeRule.onNodeWithText(search).performTextInput("no-such-product-92831")
        composeRule.onNodeWithTag("sale-confirm-button").assertIsNotEnabled()
        assertTrue(runBlocking { saleRepository.observeSales(workspace.id).first().isEmpty() })
        assertEquals(5_000L, runBlocking { database.stockMovementDao().getBalance(workspace.id, productA.id) })
    }

    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
