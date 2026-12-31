package com.medcabine.app.ui

import android.content.Context
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.medcabine.app.data.OperationHistoryFilter
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.OperationType
import com.medcabine.app.data.readInt
import com.medcabine.app.data.local.MedCabineDatabase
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
class PurchaseAndFinancialEntryComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MedCabineDatabase
    private lateinit var workspace: WorkspaceEntity
    private lateinit var catalogueRepository: CatalogueRepository
    private lateinit var operationRepository: OperationRepository
    private lateinit var product: com.medcabine.app.data.local.ProductEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

        workspace = workspace("ui-main", "UI Main", "DZD")
        database.workspaceDao().insert(workspace)
        catalogueRepository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        ) { FIXED_TIME }
        operationRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao()
        ) { FIXED_TIME }
        product = catalogueRepository.createProduct(workspace.id, "Test Product", "piece")
        Unit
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
    fun purchaseCannotBeSavedWithoutAtLeastOneLine() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.save_purchase)))
        composeRule.onNodeWithText(context.getString(R.string.save_purchase)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun productCanBeCreatedFromPurchaseAndIsSavedToCatalogue() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.search_product_or_code))
            .performTextInput("New purchase product")
        composeRule.onNodeWithTag("purchase_create_product").performClick()
        composeRule.onNodeWithTag("purchase_new_product_name").assertIsDisplayed()
        composeRule.onNodeWithTag("purchase_create_product_confirm").performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                catalogueRepository.observeCatalogue(workspace.id, "New purchase product").first()
                    .any { it.name == "New purchase product" }
            }
        }
        composeRule.onNodeWithText("New purchase product").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.line_count, 1)).assertIsDisplayed()
        val savedProduct = runBlocking {
            catalogueRepository.observeCatalogue(workspace.id, "New purchase product").first()
                .single { it.name == "New purchase product" }
        }
        assertEquals(context.getString(R.string.default_unit), savedProduct.unit)
    }

    @Test
    fun createProductActionIsDisabledUntilANameIsEntered() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithTag("purchase_create_product").assertIsNotEnabled()
        assertTrue(runBlocking { catalogueRepository.observeCatalogue(workspace.id, "Should not exist").first().isEmpty() })
    }

    @Test
    fun cancellingInlineProductCreationDoesNotChangeCatalogueOrPurchaseLines() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.search_product_or_code))
            .performTextInput("Cancelled product")
        composeRule.onNodeWithTag("purchase_create_product").performClick()
        composeRule.onNodeWithTag("purchase_new_product_name").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()

        assertTrue(runBlocking {
            catalogueRepository.observeCatalogue(workspace.id, "Cancelled product").first().isEmpty()
        })
        composeRule.onNodeWithText(context.getString(R.string.line_count, 0)).assertIsDisplayed()
    }

    @Test
    fun purchaseSearchFindsProductAndAddsItAsALine() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.search_product_or_code))
            .performTextInput("Test Product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Test Product").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.add)).performClick()

        composeRule.onNodeWithText("Test Product").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.line_count, 1)).assertIsDisplayed()
    }

    @Test
    fun removingPurchaseLineRequiresExplicitConfirmation() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        addProductToPurchase()
        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.line_count, 1)))
        composeRule.onNodeWithTag("purchase_line_delete_${product.id}").performClick()

        composeRule.onNodeWithText(context.getString(R.string.purchase_line_delete_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.line_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.line_count, 1)).assertIsDisplayed()

        composeRule.onNodeWithTag("purchase_line_delete_${product.id}").performClick()
        composeRule.onNodeWithTag("purchase_line_delete_confirm").performClick()
        composeRule.onNodeWithText(context.getString(R.string.line_count, 0)).assertIsDisplayed()
    }

    @Test
    fun purchaseRejectsAddingTheSameProductTwice() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.search_product_or_code))
            .performTextInput("Test Product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Test Product").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.add)).performClick()

        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.search_product_or_code))
            .performTextInput("Test Product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Test Product").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.add)).performClick()

        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.duplicate_purchase_product)))
        composeRule.onNodeWithText(context.getString(R.string.duplicate_purchase_product)).assertIsDisplayed()
        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.line_count, 1)))
        composeRule.onNodeWithText(context.getString(R.string.line_count, 1)).assertIsDisplayed()
    }

    @Test
    fun purchaseLineQuantityAndPriceDriveTheCalculatedTotalAndSaveValidation() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        addProductToPurchase()
        composeRule.onNodeWithText(context.getString(R.string.quantity)).performTextClearance()
        composeRule.onNodeWithText(context.getString(R.string.quantity)).performTextInput("2")
        composeRule.onNodeWithText(context.getString(R.string.unit_price)).performTextInput("5.00")

        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText("10.00 DZD"))
        composeRule.onNodeWithText("10.00 DZD").assertIsDisplayed()
        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.save_purchase)))
        composeRule.onNodeWithText(context.getString(R.string.save_purchase)).assertIsEnabled()
    }

    @Test
    fun invalidZeroPurchaseQuantityDisablesSaving() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        addProductToPurchase()
        composeRule.onNodeWithText(context.getString(R.string.quantity)).performTextClearance()
        composeRule.onNodeWithText(context.getString(R.string.quantity)).performTextInput("0")
        composeRule.onNodeWithText(context.getString(R.string.unit_price)).performTextInput("5.00")

        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.save_purchase)))
        composeRule.onNodeWithText(context.getString(R.string.save_purchase)).assertIsNotEnabled()
    }

    @Test
    fun successfulPurchasePersistsSupplierNotePriceHistoryAndStockReceipt() {
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        addProductToPurchase()
        composeRule.onNodeWithText(context.getString(R.string.quantity)).performTextClearance()
        composeRule.onNodeWithText(context.getString(R.string.quantity)).performTextInput("2")
        composeRule.onNodeWithText(context.getString(R.string.unit_price)).performTextInput("5.00")
        composeRule.onNodeWithText(context.getString(R.string.supplier_optional)).performTextInput("UI Supplier")
        composeRule.onNodeWithText(context.getString(R.string.note_optional)).performTextInput("Invoice UI-01")
        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText("10.00 DZD"))
        composeRule.onNodeWithText("10.00 DZD").assertIsDisplayed()
        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.save_purchase)))
        composeRule.onNodeWithText(context.getString(R.string.save_purchase)).assertIsEnabled()
        composeRule.onNodeWithText(context.getString(R.string.save_purchase)).performClick()

        composeRule.waitUntil(10_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().isNotEmpty() }
        }
        val purchase = runBlocking {
            operationRepository.observeOperations(workspace.id).first().single()
        }
        assertEquals(OperationType.PURCHASE.name, purchase.operationType)
        assertEquals(1_000L, purchase.amountMinor)
        assertEquals("UI Supplier", purchase.supplierName)
        assertEquals("Invoice UI-01", purchase.note)
        assertEquals(2_000L, runBlocking {
            database.stockMovementDao().getBalance(workspace.id, product.id)
        })
        assertEquals(1, runBlocking {
            database.readInt(
                "SELECT COUNT(*) FROM price_history WHERE purchaseOperationId = ?",
                bind = { it.bindText(1, purchase.id) }
            )
        })
    }

    @Test
    fun archivedProductsAreNotOfferedForNewPurchaseLines() {
        runBlocking {
            catalogueRepository.setProductArchived(workspace.id, product.id, true)
        }
        composeRule.setContent {
            PurchaseScreen(workspace, PurchaseViewModel(catalogueRepository, operationRepository)) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.search_product_or_code))
            .performTextInput("Test Product")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.no_matching_products)).assertIsDisplayed()
        composeRule.onNodeWithTag("purchase_list")
            .performScrollToNode(hasText(context.getString(R.string.save_purchase)))
        composeRule.onNodeWithText(context.getString(R.string.save_purchase)).assertIsNotEnabled()
    }

    @Test
    fun expenseEntryPersistsAnExpenseWithTheEnteredAmountAndNote() {
        val viewModel = OperationEntryViewModel(operationRepository)
        composeRule.setContent {
            OperationEntryScreen(workspace, listOf(workspace), viewModel) {}
        }

        composeRule.onNodeWithText(amountLabel()).performTextInput("12.50")
        composeRule.onNodeWithText(context.getString(R.string.note_optional)).performTextInput("Fuel UI")
        composeRule.onNodeWithText(context.getString(R.string.save)).performScrollTo().performClick()

        composeRule.waitUntil(5_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().isNotEmpty() }
        }
        val operation = runBlocking {
            operationRepository.observeOperations(workspace.id).first().single()
        }
        assertEquals(OperationType.EXPENSE.name, operation.operationType)
        assertEquals(1_250L, operation.amountMinor)
        assertEquals("Fuel UI", operation.note)
    }

    @Test
    fun incomeEntryPersistsIncomeWithoutCreatingAnExpense() {
        val viewModel = OperationEntryViewModel(operationRepository)
        composeRule.setContent {
            OperationEntryScreen(workspace, listOf(workspace), viewModel) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.income_singular)).performClick()
        composeRule.onNodeWithText(amountLabel()).performTextInput("30.00")
        composeRule.onNodeWithText(context.getString(R.string.save)).performScrollTo().performClick()

        composeRule.waitUntil(5_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().isNotEmpty() }
        }
        val operation = runBlocking {
            operationRepository.observeOperations(workspace.id).first().single()
        }
        assertEquals(OperationType.INCOME.name, operation.operationType)
        assertEquals(3_000L, operation.amountMinor)
    }

    @Test
    fun transferEntryOffersOnlyActiveSameCurrencyWorkspacesAndPersistsBothSides() = runBlocking {
        val destination = workspace("ui-destination", "UI Destination", "DZD")
        val foreignCurrency = workspace("ui-eur", "UI EUR", "EUR")
        val archived = workspace("ui-archived", "UI Archived", "DZD").copy(isArchived = true)
        database.workspaceDao().insert(destination)
        database.workspaceDao().insert(foreignCurrency)
        database.workspaceDao().insert(archived)

        composeRule.setContent {
            OperationEntryScreen(
                workspace,
                listOf(workspace, destination, foreignCurrency, archived),
                OperationEntryViewModel(operationRepository)
            ) {}
        }

        composeRule.onNodeWithText(context.getString(R.string.transfer)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.amount_currency, workspace.currencyCode))
            .performTextInput("7.50")
        composeRule.onNodeWithText(context.getString(R.string.choose_destination)).performClick()
        composeRule.onNodeWithText(destination.name).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText(foreignCurrency.name).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText(archived.name).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText(destination.name).performClick()
        composeRule.onNodeWithText(context.getString(R.string.save)).performScrollTo().performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first()
                    .any { it.transferDirection == "OUTGOING" }
            }
        }
        val sourceHistory = operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first()
        val destinationHistory = operationRepository.observeHistory(destination.id, OperationHistoryFilter()).first()
        assertEquals(1, sourceHistory.size)
        assertEquals(1, destinationHistory.size)
        assertEquals("OUTGOING", sourceHistory.single().transferDirection)
        assertEquals("INCOMING", destinationHistory.single().transferDirection)
        assertEquals(destination.name, sourceHistory.single().counterpartyWorkspaceName)
        assertEquals(workspace.name, destinationHistory.single().counterpartyWorkspaceName)
    }


    @Test
    fun expenseSaveIsDisabledWhenAmountIsEmpty() {
        launchOperationEntry()
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().size == 0 })
    }

    @Test
    fun expenseSaveIsDisabledForZeroAmount() {
        launchOperationEntry(amount = "0")
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun expenseSaveIsDisabledForNegativeAmount() {
        launchOperationEntry(amount = "-1.00")
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun expenseSaveIsDisabledForMalformedAmount() {
        launchOperationEntry(amount = "not-a-number")
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun incomeSaveIsDisabledWhenAmountIsEmpty() {
        launchOperationEntry(kind = context.getString(R.string.income_singular))
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun incomeSaveIsDisabledForZeroAmount() {
        launchOperationEntry(kind = context.getString(R.string.income_singular), amount = "0")
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun incomeSaveIsDisabledForMalformedAmount() {
        launchOperationEntry(kind = context.getString(R.string.income_singular), amount = "abc")
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun transferSaveIsDisabledUntilAnEligibleDestinationIsSelected() {
        val destination = workspace("entry-destination", "Entry destination", "DZD")
        runBlocking { database.workspaceDao().insert(destination) }
        launchOperationEntry(
            kind = context.getString(R.string.transfer),
            amount = "5.00",
            workspaces = listOf(workspace, destination)
        )
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun transferSaveIsDisabledForZeroAmountEvenWithDestinationSelected() {
        val destination = workspace("entry-zero-destination", "Entry zero destination", "DZD")
        runBlocking { database.workspaceDao().insert(destination) }
        launchOperationEntry(
            kind = context.getString(R.string.transfer),
            amount = "0",
            workspaces = listOf(workspace, destination)
        )
        composeRule.onNodeWithText(context.getString(R.string.choose_destination)).performClick()
        composeRule.onNodeWithText(destination.name).performClick()
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun validExpenseWithoutOptionalNotePersistsExactlyOnce() {
        launchOperationEntry(amount = "4.25")
        composeRule.onNodeWithText(context.getString(R.string.save)).performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().size == 1 }
        }
        val expenses = runBlocking {
            operationRepository.observeOperations(workspace.id).first()
                .filter { it.operationType == OperationType.EXPENSE.name }
        }
        assertEquals(1, expenses.size)
        assertEquals(425L, expenses.single().amountMinor)
        assertTrue(expenses.single().note.isNullOrBlank())
    }

    @Test
    fun smallestPositiveExpensePersistsOneMinorUnit() {
        launchOperationEntry(amount = "0.01")
        composeRule.onNodeWithText(context.getString(R.string.save)).performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().size == 1 }
        }
        val saved = runBlocking { operationRepository.observeOperations(workspace.id).first().single() }
        assertEquals(OperationType.EXPENSE.name, saved.operationType)
        assertEquals(1L, saved.amountMinor)
    }

    @Test
    fun incomeWithTwoDecimalPlacesPersistsExactMinorUnits() {
        launchOperationEntry(kind = context.getString(R.string.income_singular), amount = "123.45")
        composeRule.onNodeWithText(context.getString(R.string.save)).performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().size == 1 }
        }
        val saved = runBlocking { operationRepository.observeOperations(workspace.id).first().single() }
        assertEquals(OperationType.INCOME.name, saved.operationType)
        assertEquals(12_345L, saved.amountMinor)
    }

    @Test
    fun expenseWithLargeValidAmountPersistsWithoutDecimalRounding() {
        launchOperationEntry(amount = "999999.99")
        composeRule.onNodeWithText(context.getString(R.string.save)).performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().size == 1 }
        }
        val saved = runBlocking { operationRepository.observeOperations(workspace.id).first().single() }
        assertEquals(99_999_999L, saved.amountMinor)
    }

    @Test
    fun smallestPositiveTransferCreatesMatchingEntriesInBothWorkspaces() = runBlocking {
        val destination = workspace("transfer-cent", "Transfer Cent", "DZD")
        database.workspaceDao().insert(destination)
        composeRule.setContent {
            OperationEntryScreen(workspace, listOf(workspace, destination), OperationEntryViewModel(operationRepository)) {}
        }
        composeRule.onNodeWithText(context.getString(R.string.transfer)).performClick()
        composeRule.onNodeWithText(amountLabel()).performTextInput("0.01")
        composeRule.onNodeWithText(context.getString(R.string.choose_destination)).performClick()
        composeRule.onNodeWithText(destination.name).performClick()
        saveTransferAndAwaitSuccess()

        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeOperations(workspace.id).first().size == 1 &&
                    operationRepository.observeOperations(destination.id).first().size == 1
            }
        }
        val outgoing = operationRepository.observeOperations(workspace.id).first().single()
        val incoming = operationRepository.observeOperations(destination.id).first().single()
        assertEquals(OperationType.TRANSFER.name, outgoing.operationType)
        assertEquals(OperationType.TRANSFER.name, incoming.operationType)
        assertEquals(1L, outgoing.amountMinor)
        assertEquals(1L, incoming.amountMinor)
    }

    @Test
    fun transferNoteIsStoredOnBothCounterpartyEntries() = runBlocking {
        val destination = workspace("transfer-note", "Transfer Note", "DZD")
        database.workspaceDao().insert(destination)
        composeRule.setContent {
            OperationEntryScreen(workspace, listOf(workspace, destination), OperationEntryViewModel(operationRepository)) {}
        }
        composeRule.onNodeWithText(context.getString(R.string.transfer)).performClick()
        composeRule.onNodeWithText(amountLabel()).performTextInput("18.75")
        composeRule.onNodeWithText(context.getString(R.string.choose_destination)).performClick()
        composeRule.onNodeWithText(destination.name).performClick()
        composeRule.onNodeWithText(context.getString(R.string.note_optional)).performTextInput("Cash movement reference")
        saveTransferAndAwaitSuccess()

        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeOperations(workspace.id).first().isNotEmpty() &&
                    operationRepository.observeOperations(destination.id).first().isNotEmpty()
            }
        }
        val outgoingNote = operationRepository.observeOperations(workspace.id).first().single().note.orEmpty()
        val incomingNote = operationRepository.observeOperations(destination.id).first().single().note.orEmpty()
        assertTrue(outgoingNote.contains("Cash movement reference"))
        assertTrue(incomingNote.contains("Cash movement reference"))
    }

    @Test
    fun transferCannotBeSavedWhenOnlyTheSourceWorkspaceIsAvailable() {
        launchOperationEntry(
            kind = context.getString(R.string.transfer),
            amount = "5.00",
            workspaces = listOf(workspace)
        )
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
    }

    @Test
    fun transferCannotBeSavedToAnArchivedDestination() {
        val archived = workspace("transfer-archived", "Transfer Archived", "DZD").copy(isArchived = true)
        runBlocking { database.workspaceDao().insert(archived) }
        launchOperationEntry(
            kind = context.getString(R.string.transfer),
            amount = "5.00",
            workspaces = listOf(workspace, archived)
        )
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
        assertTrue(runBlocking { operationRepository.observeOperations(archived.id).first().isEmpty() })
    }

    @Test
    fun transferCannotBeSavedToADestinationWithDifferentCurrency() {
        val euro = workspace("transfer-euro", "Transfer Euro", "EUR")
        runBlocking { database.workspaceDao().insert(euro) }
        launchOperationEntry(
            kind = context.getString(R.string.transfer),
            amount = "5.00",
            workspaces = listOf(workspace, euro)
        )
        composeRule.onNodeWithText(context.getString(R.string.save)).assertIsNotEnabled()
        assertTrue(runBlocking { operationRepository.observeOperations(workspace.id).first().isEmpty() })
        assertTrue(runBlocking { operationRepository.observeOperations(euro.id).first().isEmpty() })
    }

    @Test
    fun switchingFromTransferToExpenseDoesNotCreateCounterpartyTransfer() = runBlocking {
        val destination = workspace("transfer-switch", "Transfer Switch", "DZD")
        database.workspaceDao().insert(destination)
        composeRule.setContent {
            OperationEntryScreen(workspace, listOf(workspace, destination), OperationEntryViewModel(operationRepository)) {}
        }
        composeRule.onNodeWithText(context.getString(R.string.transfer)).performClick()
        composeRule.onNodeWithText(amountLabel()).performTextInput("6.25")
        composeRule.onNodeWithText(context.getString(R.string.choose_destination)).performClick()
        composeRule.onNodeWithText(destination.name).performClick()
        composeRule.onNodeWithText(context.getString(R.string.expense)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.save)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking { operationRepository.observeOperations(workspace.id).first().isNotEmpty() }
        }
        val sourceOperations = operationRepository.observeOperations(workspace.id).first()
        assertEquals(1, sourceOperations.size)
        assertEquals(OperationType.EXPENSE.name, sourceOperations.single().operationType)
        assertTrue(operationRepository.observeOperations(destination.id).first().isEmpty())
    }

    @Test
    fun changingTransferDestinationBeforeSaveUsesOnlyTheFinalSelection() = runBlocking {
        val first = workspace("transfer-first", "Transfer First", "DZD")
        val second = workspace("transfer-second", "Transfer Second", "DZD")
        database.workspaceDao().insert(first)
        database.workspaceDao().insert(second)
        composeRule.setContent {
            OperationEntryScreen(workspace, listOf(workspace, first, second), OperationEntryViewModel(operationRepository)) {}
        }
        composeRule.onNodeWithText(context.getString(R.string.transfer)).performClick()
        composeRule.onNodeWithText(amountLabel()).performTextInput("9.00")
        composeRule.onNodeWithText(context.getString(R.string.choose_destination)).performClick()
        composeRule.onNodeWithText(first.name).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(first.name).fetchSemanticsNodes().size == 1
        }
        composeRule.onNodeWithText(first.name).performClick()
        composeRule.onNodeWithText(second.name).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(second.name).fetchSemanticsNodes().size == 1
        }
        saveTransferAndAwaitSuccess()

        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeOperations(workspace.id).first().isNotEmpty() &&
                    operationRepository.observeOperations(second.id).first().isNotEmpty()
            }
        }
        assertTrue(operationRepository.observeOperations(first.id).first().isEmpty())
        assertEquals(1, operationRepository.observeOperations(workspace.id).first().size)
        assertEquals(1, operationRepository.observeOperations(second.id).first().size)
    }

    private fun saveTransferAndAwaitSuccess() {
        val saveLabel = context.getString(R.string.save)
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithText(saveLabel).assertIsEnabled() }.isSuccess
        }
        composeRule.onNodeWithText(saveLabel).performScrollTo().performClick()
        val savedLabel = context.getString(R.string.transfer_saved)
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(savedLabel).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun launchOperationEntry(
        kind: String = context.getString(R.string.expense),
        amount: String? = null,
        workspaces: List<WorkspaceEntity> = listOf(workspace)
    ) {
        composeRule.setContent {
            OperationEntryScreen(workspace, workspaces, OperationEntryViewModel(operationRepository)) {}
        }
        if (kind != context.getString(R.string.expense)) {
            composeRule.onNodeWithText(kind).performClick()
        }
        if (amount != null) {
            composeRule.onNodeWithText(amountLabel()).performTextInput(amount)
        }
        composeRule.onNodeWithText(context.getString(R.string.save)).performScrollTo()
    }

    private fun addProductToPurchase() {
        composeRule.onNodeWithText(context.getString(R.string.add_purchase_line)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.search_product_or_code))
            .performTextInput("Test Product")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Test Product").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.add)).performClick()
    }

    private fun amountLabel(): String =
        context.getString(R.string.amount_currency, workspace.currencyCode)

    private fun workspace(id: String, name: String, currency: String) = WorkspaceEntity(
        id = id,
        name = name,
        iconKey = "wallet",
        colorKey = "green",
        currencyCode = currency,
        createdAt = FIXED_TIME,
        updatedAt = FIXED_TIME
    )

    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
