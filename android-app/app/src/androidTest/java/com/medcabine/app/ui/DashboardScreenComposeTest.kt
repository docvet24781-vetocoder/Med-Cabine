package com.medcabine.app.ui

import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.medcabine.app.R
import com.medcabine.app.data.DashboardRepository
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue

@RunWith(AndroidJUnit4::class)
class DashboardScreenComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: MedCabineDatabase
    private lateinit var workspace: WorkspaceEntity

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()
        workspace = WorkspaceEntity(
            id = "dashboard-chart-workspace",
            name = "Dashboard chart workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        )
        database.workspaceDao().insert(workspace)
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
    fun dashboardCanSwitchBetweenBarAndLineCharts() {
        val viewModel = DashboardViewModel(DashboardRepository(database.operationDao()))
        composeRule.setContent {
            DashboardScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_line))
            .performScrollTo().assertIsDisplayed()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("dashboard-chart-bar").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("dashboard-chart-bar").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_line))
            .performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("dashboard-chart-line").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("dashboard-chart-line").performScrollTo().assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithTag("dashboard-chart-bar").fetchSemanticsNodes().isEmpty()
        )

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_bar))
            .performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("dashboard-chart-bar").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("dashboard-chart-bar").performScrollTo().assertIsDisplayed()
    }
    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
