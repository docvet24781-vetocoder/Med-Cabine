package com.medcabine.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.onNode
import androidx.compose.ui.test.waitUntil
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.MainActivity
import com.medcabine.app.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AppWorkspaceNavigationComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = composeRule.activity

    private fun text(id: Int) = context.getString(id)

    private fun waitForHome() {
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodes(hasText(text(R.string.greeting))).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun createWorkspace(name: String = "Navigation ${UUID.randomUUID()}") {
        waitForHome()
        val createFirst = text(R.string.create_first_workspace)
        val createAnother = text(R.string.create_another_workspace)
        val firstVisible = composeRule.onAllNodesWithText(createFirst).fetchSemanticsNodes().isNotEmpty()
        if (firstVisible) composeRule.onNodeWithText(createFirst).performClick()
        else composeRule.onNodeWithText(createAnother).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.workspace_name)).performTextInput(name)
        composeRule.onNodeWithText(text(R.string.create)).performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openAndReturn(label: Int) {
        val value = text(label)
        composeRule.onNodeWithText(value).performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(text(R.string.back)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(text(R.string.back)).performClick()
        waitForHome()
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
        composeRule.onNodeWithText(second).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.active_workspace)).assertIsDisplayed()
    }

    @Test
    fun existingWorkspaceCanBeSelectedAfterCreatingAnother() {
        val first = "Select A ${UUID.randomUUID()}"
        createWorkspace(first)
        createWorkspace("Select B ${UUID.randomUUID()}")
        composeRule.onNodeWithText(first).performScrollTo().performClick()
        composeRule.onNodeWithText(first).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.workspace_selected)).assertIsDisplayed()
    }

    @Test
    fun newlyCreatedWorkspaceRemainsSelectedAfterHomeRecomposition() {
        val name = "Persist selected ${UUID.randomUUID()}"
        createWorkspace(name)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(name).assertIsDisplayed()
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
}
