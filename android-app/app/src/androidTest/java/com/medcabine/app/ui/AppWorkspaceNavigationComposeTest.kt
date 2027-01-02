package com.medcabine.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.R
import android.content.Context
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.DashboardRepository
import com.medcabine.app.data.InventoryRepository
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.SaleRepository
import com.medcabine.app.data.WorkspaceRepository
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AppWorkspaceNavigationComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MedCabineDatabase
    private var selectedLanguage: String? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

        val gate = DatabaseOperationGate(1L)
        val workspaceRepository = WorkspaceRepository(database.workspaceDao(), gate)
        val catalogueRepository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao(),
            operationGate = gate
        )
        val operationRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = gate
        )
        val saleRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = gate
        )
        val dashboardRepository = DashboardRepository(
            operationDao = database.operationDao(),
            operationGate = gate
        )
        val inventoryRepository = InventoryRepository(
            database = database,
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao(),
            operationGate = gate
        )

        composeRule.setContent {
            MedCabineApp(
                viewModel = WorkspaceViewModel(workspaceRepository),
                catalogueViewModel = CatalogueViewModel(catalogueRepository),
                purchaseViewModel = PurchaseViewModel(catalogueRepository, operationRepository),
                paymentViewModel = PaymentViewModel(operationRepository),
                operationEntryViewModel = OperationEntryViewModel(operationRepository),
                operationHistoryViewModel = OperationHistoryViewModel(operationRepository, saleRepository),
                dashboardViewModel = DashboardViewModel(dashboardRepository),
                inventoryViewModel = InventoryViewModel(inventoryRepository),
                saleViewModel = SaleViewModel(catalogueRepository, saleRepository),
                onLanguageSelected = { selectedLanguage = it }
            )
        }
    }

    @After
    fun tearDown() {
        composeRule.activity.runOnUiThread {
            composeRule.activity.setContentView(FrameLayout(composeRule.activity))
        }
        composeRule.waitForIdle()
        if (::database.isInitialized) database.close()
    }

    private fun text(id: Int) = context.getString(id)

    private fun waitForHome() {
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithText("Med-Cabine").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun createWorkspace(name: String = "Navigation ${UUID.randomUUID()}") {
        waitForHome()
        val createFirst = text(R.string.create_first_workspace)
        val createAnother = text(R.string.new_workspace)
        val firstVisible = composeRule.onAllNodesWithText(createFirst).fetchSemanticsNodes().isNotEmpty()
        if (firstVisible) composeRule.onNodeWithText(createFirst).performClick()
        else composeRule.onNodeWithText(createAnother).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.workspace_name)).performTextInput(name)
        composeRule.onNodeWithText(text(R.string.create)).performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("workspace-home-list").performScrollToNode(hasText(name))
    }

    private fun openAndSystemBack(label: Int) {
        composeRule.onNodeWithText(text(label)).performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(text(R.string.back)).fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithText(text(R.string.back_to_workspaces)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        waitForHome()
    }

    private fun openAndReturn(label: Int) {
        val value = text(label)
        composeRule.onNodeWithText(value).performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(text(R.string.back)).fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithText(text(R.string.back_to_workspaces)).fetchSemanticsNodes().isNotEmpty()
        }
        val backLabel = if (composeRule.onAllNodesWithText(text(R.string.back_to_workspaces)).fetchSemanticsNodes().isNotEmpty()) {
            text(R.string.back_to_workspaces)
        } else {
            text(R.string.back)
        }
        composeRule.onNodeWithText(backLabel).performClick()
        waitForHome()
    }

    @Test
    fun restoreEntryPointRemainsHiddenUntilRecoveryAcceptanceIsComplete() {
        createWorkspace()
        composeRule.onNodeWithText(text(R.string.create_backup)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.restore_backup)).assertDoesNotExist()
    }

    @Test
    fun languageDialogOffersArabicFrenchEnglishAndDeviceDefault() {
        waitForHome()
        composeRule.onNodeWithText(text(R.string.language)).performClick()
        listOf("language-option-ar", "language-option-fr", "language-option-en", "language-option-system").forEach { tag ->
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }
    }

    @Test
    fun selectingFrenchLanguageNotifiesActivityHost() {
        waitForHome()
        composeRule.onNodeWithText(text(R.string.language)).performClick()
        composeRule.onNodeWithTag("language-option-fr").performClick()
        assertEquals("fr", selectedLanguage)
    }

    @Test
    fun firstWorkspaceCanBeCreatedFromEmptyState() {
        createWorkspace()
        composeRule.onNodeWithText(text(R.string.active_workspace)).assertIsDisplayed()
    }

    @Test
    fun workspaceCreationDialogCanBeCancelledWithoutCreatingAnEntry() {
        waitForHome()
        composeRule.onNodeWithText(text(R.string.create_first_workspace)).performClick()
        composeRule.onNodeWithText(text(R.string.cancel)).performClick()
        composeRule.onNodeWithText(text(R.string.first_workspace_title)).assertIsDisplayed()
    }

    @Test
    fun blankWorkspaceNameCannotBeSubmitted() {
        waitForHome()
        composeRule.onNodeWithText(text(R.string.create_first_workspace)).performClick()
        composeRule.onNodeWithText(text(R.string.create)).assertIsNotEnabled()
    }

    @Test
    fun whitespaceAroundWorkspaceNameIsNormalizedBeforeDisplay() {
        val raw = "  Clinic ${UUID.randomUUID()}  "
        val expected = raw.trim()
        waitForHome()
        composeRule.onNodeWithText(text(R.string.create_first_workspace)).performClick()
        composeRule.onNodeWithText(text(R.string.workspace_name)).performTextInput(raw)
        composeRule.onNodeWithText(text(R.string.create)).performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expected).assertIsDisplayed()
    }

    @Test
    fun creatingSecondWorkspaceMakesItTheActiveWorkspace() {
        createWorkspace("First ${UUID.randomUUID()}")
        val second = "Second ${UUID.randomUUID()}"
        createWorkspace(second)
        composeRule.onNodeWithTag("workspace-home-list")
            .performScrollToNode(hasTestTag("active-workspace-label"))
        composeRule.onNodeWithTag("active-workspace-label").assertIsDisplayed()
        composeRule.onNodeWithText(second).assertExists()
    }

    @Test
    fun existingWorkspaceCanBeSelectedAfterCreatingAnother() {
        val first = "Select A ${UUID.randomUUID()}"
        createWorkspace(first)
        createWorkspace("Select B ${UUID.randomUUID()}")
        composeRule.onNodeWithTag("workspace-home-list")
            .performScrollToNode(hasTestTag("workspace-row-${first}"))
        composeRule.onNodeWithTag("workspace-row-${first}").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("workspace-selected-row-${first}")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun newlyCreatedWorkspaceRemainsSelectedAfterHomeRecomposition() {
        val name = "Persist selected ${UUID.randomUUID()}"
        createWorkspace(name)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(name).assertIsDisplayed()
        composeRule.onNodeWithTag("workspace-home-list").performScrollToNode(hasText(text(R.string.your_workspaces)))
        composeRule.onNodeWithText(text(R.string.your_workspaces)).assertIsDisplayed()
    }

    @Test
    fun purchaseScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.record_purchase)
    }

    @Test
    fun saleScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.sale_title)
    }

    @Test
    fun operationEntryScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.expenses_income_transfers)
    }

    @Test
    fun inventoryScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.stock_and_adjustments)
    }

    @Test
    fun dashboardScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.dashboard_and_statistics)
    }

    @Test
    fun operationHistoryScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.operation_history)
    }

    @Test
    fun paymentScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.manage_payments)
    }

    @Test
    fun catalogueScreenReturnsToWorkspaceHome() {
        createWorkspace()
        openAndReturn(R.string.open_catalogue)
    }

    @Test
    fun systemBackReturnsFromPurchaseToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.record_purchase)
    }

    @Test
    fun systemBackReturnsFromSaleToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.sale_title)
    }

    @Test
    fun systemBackReturnsFromOperationEntryToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.expenses_income_transfers)
    }

    @Test
    fun systemBackReturnsFromInventoryToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.stock_and_adjustments)
    }

    @Test
    fun systemBackReturnsFromDashboardToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.dashboard_and_statistics)
    }

    @Test
    fun systemBackReturnsFromOperationHistoryToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.operation_history)
    }

    @Test
    fun systemBackReturnsFromPaymentsToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.manage_payments)
    }

    @Test
    fun systemBackReturnsFromCatalogueToWorkspaceHome() {
        createWorkspace()
        openAndSystemBack(R.string.open_catalogue)
    }
}
