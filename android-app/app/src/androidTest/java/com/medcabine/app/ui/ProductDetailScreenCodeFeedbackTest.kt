package com.medcabine.app.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.R
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.ProductCodeInput
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProductDetailScreenCodeFeedbackTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: MedCabineDatabase
    private lateinit var workspace: WorkspaceEntity

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

        workspace = WorkspaceEntity(
            id = "code-feedback-workspace",
            name = "Code feedback workspace",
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
        if (::database.isInitialized) database.close()
    }

    @Test
    fun duplicateManualCodeShowsVisibleErrorInsideEntryDialog() = runBlocking {
        val repository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        ) { FIXED_TIME }
        repository.createProduct(
            workspaceId = workspace.id,
            rawName = "Existing product",
            rawUnit = "unit",
            scannedCode = ProductCodeInput("DUPLICATE-CODE-001", "CODE_128")
        )
        val target = repository.createProduct(
            workspaceId = workspace.id,
            rawName = "Target product",
            rawUnit = "unit"
        )
        val viewModel = CatalogueViewModel(repository)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val addLabel = context.getString(R.string.add)
        val codeLabel = context.getString(R.string.barcode_or_qr)
        val duplicateMessage = context.getString(R.string.code_already_assigned_to_product, "Existing product")

        composeRule.setContent {
            ProductDetailScreen(
                workspace = workspace,
                product = target,
                viewModel = viewModel,
                onBack = {}
            )
        }

        composeRule.onNodeWithText(addLabel).performClick()
        composeRule.onNodeWithText(codeLabel).performTextInput("DUPLICATE-CODE-001")
        composeRule.onAllNodesWithText(addLabel)[1].performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(duplicateMessage).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(duplicateMessage).assertIsDisplayed()
        assertTrue(repository.observeProductCodes(workspace.id, target.id).first().isEmpty())
    }


    @Test
    fun manualQrIdentifierIsSavedAndShownInProductDetails() = runBlocking {
        val repository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        ) { FIXED_TIME }
        val target = repository.createProduct(
            workspaceId = workspace.id,
            rawName = "QR target product",
            rawUnit = "unit"
        )
        val viewModel = CatalogueViewModel(repository)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val addLabel = context.getString(R.string.add)
        val codeLabel = context.getString(R.string.barcode_or_qr)
        val qrValue = "https://example.invalid/item/qr-001"
        val formatLabel = context.getString(R.string.format_value, "UNKNOWN")

        composeRule.setContent {
            ProductDetailScreen(
                workspace = workspace,
                product = target,
                viewModel = viewModel,
                onBack = {}
            )
        }

        composeRule.onNodeWithText(addLabel).performClick()
        composeRule.onNodeWithText(codeLabel).performTextInput(qrValue)
        composeRule.onNodeWithText(formatLabel).performClick()
        composeRule.onNodeWithText("QR_CODE").performClick()
        composeRule.onAllNodesWithText(addLabel).fetchSemanticsNodes()
        composeRule.onAllNodesWithText(addLabel).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performClick()
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking {
                repository.observeProductCodes(workspace.id, target.id).first()
                    .any { it.value == qrValue && it.format == "QR_CODE" }
            }
        }
        // Room can publish before collectAsStateWithLifecycle has recomposed the
        // details list. Wait for the rendered semantics node on slower API 26.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(qrValue).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(qrValue).assertIsDisplayed()
        assertTrue(
            repository.observeProductCodes(workspace.id, target.id).first()
                .any { it.value == qrValue && it.format == "QR_CODE" }
        )
    }

    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
