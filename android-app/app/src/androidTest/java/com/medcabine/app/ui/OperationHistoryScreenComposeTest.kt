package com.medcabine.app.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import android.widget.FrameLayout
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.R
import com.medcabine.app.data.OperationHistoryFilter
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.PurchaseLineDraft
import com.medcabine.app.data.SaleRepository
import com.medcabine.app.data.SaleLineDraft
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationHistoryScreenComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MedCabineDatabase
    private lateinit var workspace: WorkspaceEntity
    private lateinit var operationRepository: OperationRepository
    private lateinit var saleRepository: SaleRepository
    private lateinit var originalOperationId: String

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MedCabineDatabase::class.java
        ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

        workspace = WorkspaceEntity(
            id = "history-ui-workspace",
            name = "History UI workspace",
            iconKey = "wallet",
            colorKey = "green",
            currencyCode = "DZD",
            createdAt = FIXED_TIME,
            updatedAt = FIXED_TIME
        )
        database.workspaceDao().insert(workspace)

        operationRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao()
        ) { FIXED_TIME }
        saleRepository = SaleRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            stockMovementDao = database.stockMovementDao()
        ) { FIXED_TIME }

        originalOperationId = operationRepository.recordExpense(
            workspace.id,
            1_250L,
            FIXED_TIME,
            "UI audit expense"
        ).id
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
    fun userMustConfirmVoidingAndVoidedOperationRemainsInHistory() {
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        val historyRowTag = "operation-history-$originalOperationId"
        val detailsTag = "operation-details-$originalOperationId"
        // Wait for the repository-backed history flow to expose the seeded row
        // before asking LazyColumn to scroll to its stable key. On slower API 26
        // emulators the initial empty flow value can otherwise be observed first.
        composeRule.waitUntil(5_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter())
                    .first().any { it.id == originalOperationId }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag(historyRowTag))
        composeRule.onNodeWithTag(historyRowTag).assertIsDisplayed()
        composeRule.onNodeWithTag("operation-note-$originalOperationId").assertIsDisplayed()
        composeRule.onNodeWithTag(detailsTag).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.operation_active_status))
            .assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.operation_void))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_void_confirm_title))
            .assertIsDisplayed()

        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, originalOperationId)?.isVoided ?: true
        })

        composeRule.onNodeWithText(context.getString(R.string.operation_void))
            .performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first()
                    .any { it.id == originalOperationId && it.isVoided }
            }
        }

        assertTrue(runBlocking {
            database.operationDao().getById(workspace.id, originalOperationId)?.isVoided == true
        })
        composeRule.onNodeWithText(context.getString(R.string.operation_voided_status))
            .assertIsDisplayed()
    }

    @Test
    fun editingExpenseKeepsOriginalAuditAndUpdatesAmountAndNote() {
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        val historyRowTag = "operation-history-$originalOperationId"
        val detailsTag = "operation-details-$originalOperationId"
        // Explicitly select the expense filter to trigger a fresh lifecycle-collected
        // query before asserting that the LazyColumn has published its row. This
        // avoids relying on the initial all-types Flow emission racing API 26 startup.
        composeRule.onNodeWithTag("history-filter-expenses").performClick()
        // The history row may be below the fold because the filter controls
        // occupy the first part of the LazyColumn. Searching the semantics tree
        // before scrolling is unsafe: an off-screen lazy item is not composed.
        // Scroll the list to the row so LazyColumn materializes it on API 26/35.
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag(historyRowTag))
        composeRule.onNodeWithTag(historyRowTag).assertIsDisplayed()
        composeRule.onNodeWithTag(detailsTag).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title))
            .assertIsDisplayed()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("18.75")
        val noteLabel = context.getString(R.string.note_optional)
        composeRule.onNodeWithText(noteLabel).performTextClearance()
        composeRule.onNodeWithText(noteLabel).performTextInput("Corrected expense")

        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm))
            .performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                val original = database.operationDao().getById(workspace.id, originalOperationId)
                val expenseRows = operationRepository.observeHistory(
                    workspace.id,
                    OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.EXPENSE)
                ).first()
                original?.isVoided == true && expenseRows.size == 2 &&
                    expenseRows.any { it.id != originalOperationId && it.amountMinor == 1_875L && !it.isVoided }
            }
        }

        val originalAfterEdit = runBlocking {
            database.operationDao().getById(workspace.id, originalOperationId)
        }
        assertTrue(originalAfterEdit?.isVoided == true)
        val expenseRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.EXPENSE)
            ).first()
        }
        val replacement = expenseRows.single { it.id != originalOperationId }
        assertEquals(1_875L, replacement.amountMinor)
        assertTrue(replacement.note.orEmpty().contains("Corrected expense"))
        assertFalse(replacement.isVoided)
    }

    @Test
    fun editingIncomeKeepsOriginalAuditAndUpdatesAmountAndNote() {
        val originalIncomeId = runBlocking {
            operationRepository.recordIncome(
                workspace.id,
                1_250L,
                FIXED_TIME,
                "UI audit income"
            ).id
        }
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onAllNodesWithText(context.getString(R.string.income)).get(0).performClick()
        val detailsLabel = context.getString(R.string.details)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(detailsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(detailsLabel).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title))
            .assertIsDisplayed()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("18.75")
        val noteLabel = context.getString(R.string.note_optional)
        composeRule.onNodeWithText(noteLabel).performTextClearance()
        composeRule.onNodeWithText(noteLabel).performTextInput("Corrected income")

        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm))
            .performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                val original = database.operationDao().getById(workspace.id, originalIncomeId)
                val incomeRows = operationRepository.observeHistory(
                    workspace.id,
                    OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.INCOME)
                ).first()
                original?.isVoided == true && incomeRows.size == 2 &&
                    incomeRows.any { it.id != originalIncomeId && it.amountMinor == 1_875L && !it.isVoided }
            }
        }

        val originalAfterEdit = runBlocking {
            database.operationDao().getById(workspace.id, originalIncomeId)
        }
        assertTrue(originalAfterEdit?.isVoided == true)
        val incomeRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.INCOME)
            ).first()
        }
        val replacement = incomeRows.single { it.id != originalIncomeId }
        assertEquals(1_875L, replacement.amountMinor)
        assertTrue(replacement.note.orEmpty().contains("Corrected income"))
        assertFalse(replacement.isVoided)
    }

    @Test
    fun voidingTransferFromEitherWorkspaceHistoryVoidsBothSidesAndKeepsRelation() {
        val destinationWorkspace = workspace.copy(
            id = "history-ui-destination",
            name = "History UI destination"
        )
        val transfer = runBlocking {
            database.workspaceDao().insert(destinationWorkspace)
            operationRepository.recordTransfer(
                sourceWorkspaceId = workspace.id,
                destinationWorkspaceId = destinationWorkspace.id,
                amountMinor = 2_500L,
                occurredAt = FIXED_TIME,
                note = "UI transfer audit"
            )
        }

        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithTag("history-filter-transfers").performScrollTo().performClick()
        // Materialize the LazyColumn row before looking up its Details action.
        // Waiting for a child inside an off-screen lazy item can never succeed.
        composeRule.onNodeWithTag("operation-history-${transfer.sourceOperationId}")
            .performScrollTo()
        composeRule.onNodeWithTag("operation-details-${transfer.sourceOperationId}")
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.operation_active_status))
            .assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.operation_void)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_void_confirm_title))
            .assertIsDisplayed()

        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, transfer.sourceOperationId)?.isVoided ?: true
        })
        assertFalse(runBlocking {
            database.operationDao().getById(destinationWorkspace.id, transfer.destinationOperationId)?.isVoided ?: true
        })

        composeRule.onNodeWithText(context.getString(R.string.operation_void)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                val source = database.operationDao().getById(workspace.id, transfer.sourceOperationId)
                val destination = database.operationDao().getById(
                    destinationWorkspace.id,
                    transfer.destinationOperationId
                )
                source?.isVoided == true && destination?.isVoided == true
            }
        }

        assertTrue(runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                transfer.sourceOperationId
            )?.id == transfer.id
        })
        composeRule.onNodeWithText(context.getString(R.string.operation_voided_status))
            .assertIsDisplayed()
    }

    @Test
    fun correctingTransferFromDestinationHistoryReplacesBothSidesAndPreservesAudit() {
        val destinationWorkspace = workspace.copy(
            id = "history-transfer-correction-destination",
            name = "History transfer correction destination"
        )
        val (original, replacement) = runBlocking {
            database.workspaceDao().insert(destinationWorkspace)
            val originalTransfer = operationRepository.recordTransfer(
                sourceWorkspaceId = workspace.id,
                destinationWorkspaceId = destinationWorkspace.id,
                amountMinor = 2_500L,
                occurredAt = FIXED_TIME,
                note = "Original transfer"
            )
            val correctedTransfer = operationRepository.updateTransfer(
                workspaceId = destinationWorkspace.id,
                operationId = originalTransfer.destinationOperationId,
                amountMinor = 4_200L,
                occurredAt = FIXED_TIME + 60_000L,
                note = "Corrected transfer"
            )
            originalTransfer to correctedTransfer
        }

        val sourceOld = runBlocking {
            database.operationDao().getById(workspace.id, original.sourceOperationId)
        }
        val destinationOld = runBlocking {
            database.operationDao().getById(destinationWorkspace.id, original.destinationOperationId)
        }
        assertTrue(sourceOld?.isVoided == true)
        assertTrue(destinationOld?.isVoided == true)
        assertEquals(original.id, runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                original.sourceOperationId
            )?.id
        })
        assertEquals(original.id, runBlocking {
            database.operationDao().getTransferForOperation(
                destinationWorkspace.id,
                original.destinationOperationId
            )?.id
        })

        val sourceNew = runBlocking {
            database.operationDao().getById(workspace.id, replacement.sourceOperationId)
        }
        val destinationNew = runBlocking {
            database.operationDao().getById(
                destinationWorkspace.id,
                replacement.destinationOperationId
            )
        }
        assertTrue(sourceNew != null && !sourceNew.isVoided)
        assertTrue(destinationNew != null && !destinationNew.isVoided)
        assertEquals(4_200L, sourceNew?.amountMinor)
        assertEquals(4_200L, destinationNew?.amountMinor)
        assertEquals(FIXED_TIME + 60_000L, sourceNew?.occurredAt)
        assertEquals(FIXED_TIME + 60_000L, destinationNew?.occurredAt)
        assertEquals(4_200L, replacement.amountMinor)
        assertEquals("Corrected transfer", replacement.note)
        assertEquals(replacement.id, runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                replacement.sourceOperationId
            )?.id
        })
        assertEquals(replacement.id, runBlocking {
            database.operationDao().getTransferForOperation(
                destinationWorkspace.id,
                replacement.destinationOperationId
            )?.id
        })

        val sourceHistory = runBlocking {
            operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first()
        }
        val destinationHistory = runBlocking {
            operationRepository.observeHistory(
                destinationWorkspace.id,
                OperationHistoryFilter()
            ).first()
        }
        assertTrue(sourceHistory.any { it.id == original.sourceOperationId && it.isVoided })
        assertTrue(destinationHistory.any { it.id == original.destinationOperationId && it.isVoided })
        assertTrue(sourceHistory.any { it.id == replacement.sourceOperationId && !it.isVoided })
        assertTrue(destinationHistory.any { it.id == replacement.destinationOperationId && !it.isVoided })
    }

    @Test
    fun editingTransferFromDestinationHistoryUpdatesBothSidesAndKeepsOriginalAudit() {
        val destinationWorkspace = workspace.copy(
            id = "history-transfer-ui-edit-destination",
            name = "History transfer UI edit destination"
        )
        val originalTransfer = runBlocking {
            database.workspaceDao().insert(destinationWorkspace)
            operationRepository.recordTransfer(
                sourceWorkspaceId = workspace.id,
                destinationWorkspaceId = destinationWorkspace.id,
                amountMinor = 2_500L,
                occurredAt = FIXED_TIME,
                note = "Original UI transfer"
            )
        }

        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = destinationWorkspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithTag("history-filter-transfers").performScrollTo().performClick()
        // The type-filter update and Room Flow emission are asynchronous.
        // First prove the destination-side transfer is queryable from Room;
        // then wait for lifecycle collection to publish its row to Compose.
        // Checking only the semantics tree can time out on slower API 26
        // emulators while the database query is still delivering its update.
        val destinationRowTag = "operation-history-${originalTransfer.destinationOperationId}"
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(
                    destinationWorkspace.id,
                    OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
                ).first().any {
                    it.id == originalTransfer.destinationOperationId && !it.isVoided
                }
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag(destinationRowTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(destinationRowTag).performScrollTo()
        composeRule.onNodeWithTag("operation-details-${originalTransfer.destinationOperationId}")
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title))
            .assertIsDisplayed()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + destinationWorkspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("42.00")
        val noteLabel = context.getString(R.string.note_optional)
        composeRule.onNodeWithText(noteLabel).performTextClearance()
        composeRule.onNodeWithText(noteLabel).performTextInput("UI corrected transfer")
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm))
            .performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                val oldSource = database.operationDao().getById(
                    workspace.id,
                    originalTransfer.sourceOperationId
                )
                val oldDestination = database.operationDao().getById(
                    destinationWorkspace.id,
                    originalTransfer.destinationOperationId
                )
                val destinationRows = operationRepository.observeHistory(
                    destinationWorkspace.id,
                    OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
                ).first()
                oldSource?.isVoided == true && oldDestination?.isVoided == true &&
                    destinationRows.any { it.id != originalTransfer.destinationOperationId &&
                        it.amountMinor == 4_200L && !it.isVoided }
            }
        }

        val oldSource = runBlocking {
            database.operationDao().getById(workspace.id, originalTransfer.sourceOperationId)
        }
        val oldDestination = runBlocking {
            database.operationDao().getById(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )
        }
        assertTrue(oldSource?.isVoided == true)
        assertTrue(oldDestination?.isVoided == true)
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                originalTransfer.sourceOperationId
            )?.id
        })
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )?.id
        })

        val sourceRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        val destinationRows = runBlocking {
            operationRepository.observeHistory(
                destinationWorkspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        val replacementSource = sourceRows.single {
            it.id != originalTransfer.sourceOperationId && !it.isVoided
        }
        val replacementDestination = destinationRows.single {
            it.id != originalTransfer.destinationOperationId && !it.isVoided
        }
        assertEquals(4_200L, replacementSource.amountMinor)
        assertEquals(4_200L, replacementDestination.amountMinor)
        assertTrue(replacementSource.note.orEmpty().contains("UI corrected transfer"))
        assertTrue(replacementDestination.note.orEmpty().contains("UI corrected transfer"))
        assertEquals(replacementSource.transferId, replacementDestination.transferId)
        assertTrue(sourceRows.any { it.id == originalTransfer.sourceOperationId && it.isVoided })
        assertTrue(destinationRows.any { it.id == originalTransfer.destinationOperationId && it.isVoided })
    }

    @Test
    fun voidingPaymentKeepsAllocationAuditAndRestoresPurchaseOutstandingBalance() {
        val (purchase, payment) = runBlocking {
            val product = ProductEntity(
                id = "history-payment-product",
                workspaceId = workspace.id,
                name = "History payment product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
            database.productDao().insertProduct(product)
            val purchaseOperation = operationRepository.recordPurchase(
                workspaceId = workspace.id,
                lines = listOf(PurchaseLineDraft(product.id, quantityMilli = 1_000L, unitPriceMinor = 5_000L)),
                occurredAt = FIXED_TIME,
                note = "Payment void purchase",
                supplierName = "Payment supplier"
            )
            val paymentOperation = operationRepository.recordPayment(
                workspaceId = workspace.id,
                purchaseOperationId = purchaseOperation.id,
                amountMinor = 2_000L,
                occurredAt = FIXED_TIME,
                note = "Payment to void"
            )
            purchaseOperation to paymentOperation
        }

        assertEquals(3_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })

        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithTag("history-filter-payments").performScrollTo().performClick()
        val detailsLabel = context.getString(R.string.details)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(detailsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(detailsLabel).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.operation_active_status))
            .assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.operation_void)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_void_confirm_title))
            .assertIsDisplayed()

        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, payment.id)?.isVoided ?: true
        })
        assertEquals(3_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })

        composeRule.onNodeWithText(context.getString(R.string.operation_void)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                database.operationDao().getById(workspace.id, payment.id)?.isVoided == true
            }
        }

        assertEquals(
            payment.amountMinor,
            runBlocking {
                database.operationDao().getPaymentAllocationForOperation(workspace.id, payment.id)?.amountMinor
                    ?: -1L
            }
        )
        assertEquals(5_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, purchase.id)?.isVoided ?: true
        })
        composeRule.onNodeWithText(context.getString(R.string.operation_voided_status))
            .assertIsDisplayed()
    }

    @Test
    fun editingPaymentKeepsOriginalAllocationAuditAndUpdatesOutstandingBalance() {
        val (purchase, originalPayment) = runBlocking {
            val product = ProductEntity(
                id = "history-payment-edit-product",
                workspaceId = workspace.id,
                name = "History payment edit product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
            database.productDao().insertProduct(product)
            val purchaseOperation = operationRepository.recordPurchase(
                workspaceId = workspace.id,
                lines = listOf(PurchaseLineDraft(product.id, quantityMilli = 1_000L, unitPriceMinor = 5_000L)),
                occurredAt = FIXED_TIME,
                note = "Payment edit purchase",
                supplierName = "Payment edit supplier"
            )
            val paymentOperation = operationRepository.recordPayment(
                workspaceId = workspace.id,
                purchaseOperationId = purchaseOperation.id,
                amountMinor = 2_000L,
                occurredAt = FIXED_TIME,
                note = "Original payment"
            )
            purchaseOperation to paymentOperation
        }

        assertEquals(3_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })

        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithTag("history-filter-payments").performScrollTo().performClick()
        val detailsLabel = context.getString(R.string.details)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(detailsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(detailsLabel).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title))
            .assertIsDisplayed()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("15.00")
        val noteLabel = context.getString(R.string.note_optional)
        composeRule.onNodeWithText(noteLabel).performTextClearance()
        composeRule.onNodeWithText(noteLabel).performTextInput("Corrected payment")

        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm))
            .performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                val original = database.operationDao().getById(workspace.id, originalPayment.id)
                val paymentRows = operationRepository.observeHistory(
                    workspace.id,
                    OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.PAYMENT)
                ).first()
                original?.isVoided == true && paymentRows.size == 2 &&
                    paymentRows.any { it.id != originalPayment.id && it.amountMinor == 1_500L && !it.isVoided }
            }
        }

        val originalAfterEdit = runBlocking {
            database.operationDao().getById(workspace.id, originalPayment.id)
        }
        assertTrue(originalAfterEdit?.isVoided == true)
        assertEquals(
            originalPayment.amountMinor,
            runBlocking {
                database.operationDao().getPaymentAllocationForOperation(workspace.id, originalPayment.id)?.amountMinor
                    ?: -1L
            }
        )

        val paymentRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.PAYMENT)
            ).first()
        }
        assertEquals(2, paymentRows.size)
        val replacement = paymentRows.single { it.id != originalPayment.id }
        assertEquals(1_500L, replacement.amountMinor)
        assertFalse(replacement.isVoided)
        assertTrue(replacement.note.orEmpty().contains("Corrected payment"))
        val replacementAllocation = runBlocking {
            database.operationDao().getPaymentAllocationForOperation(workspace.id, replacement.id)
        }
        assertEquals(purchase.id, replacementAllocation?.purchaseOperationId)
        assertEquals(1_500L, replacementAllocation?.amountMinor ?: -1L)

        assertEquals(3_500L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, purchase.id)?.isVoided ?: true
        })
    }

    @Test
    fun paymentCorrectionOverpaymentClosesEditorAndShowsFailureAlert() {
        val originalPayment = runBlocking {
            val product = ProductEntity(
                id = "history-payment-overpay-ui-product",
                workspaceId = workspace.id,
                name = "History payment overpay UI product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
            database.productDao().insertProduct(product)
            val purchase = operationRepository.recordPurchase(
                workspaceId = workspace.id,
                lines = listOf(PurchaseLineDraft(product.id, quantityMilli = 1_000L, unitPriceMinor = 5_000L)),
                occurredAt = FIXED_TIME,
                note = "Payment overpay UI purchase",
                supplierName = "Payment overpay UI supplier"
            )
            operationRepository.recordPayment(
                workspaceId = workspace.id,
                purchaseOperationId = purchase.id,
                amountMinor = 2_000L,
                occurredAt = FIXED_TIME,
                note = "Original protected UI payment"
            )
        }

        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onNodeWithText(context.getString(R.string.payments_label)).performClick()
        val detailsLabel = context.getString(R.string.details)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(detailsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(detailsLabel).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("60.00")
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm)).performClick()

        val actionErrorMessage = context.getString(R.string.operation_action_error)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(actionErrorMessage).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(actionErrorMessage).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText(context.getString(R.string.operation_edit_title)).fetchSemanticsNodes().isEmpty())

        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, originalPayment.id)?.isVoided ?: true
        })
        assertEquals(2_000L, runBlocking {
            database.operationDao().getPaymentAllocationForOperation(workspace.id, originalPayment.id)?.amountMinor
                ?: -1L
        })
        assertEquals(3_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })
    }

    @Test
    fun rejectingOverpaymentDuringPaymentCorrectionRollsBackWithoutChangingOriginalPayment() {
        val (purchase, originalPayment) = runBlocking {
            val product = ProductEntity(
                id = "history-payment-overpay-product",
                workspaceId = workspace.id,
                name = "History payment overpay product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
            database.productDao().insertProduct(product)
            val purchaseOperation = operationRepository.recordPurchase(
                workspaceId = workspace.id,
                lines = listOf(PurchaseLineDraft(product.id, quantityMilli = 1_000L, unitPriceMinor = 5_000L)),
                occurredAt = FIXED_TIME,
                note = "Payment overpay purchase",
                supplierName = "Payment overpay supplier"
            )
            val paymentOperation = operationRepository.recordPayment(
                workspaceId = workspace.id,
                purchaseOperationId = purchaseOperation.id,
                amountMinor = 2_000L,
                occurredAt = FIXED_TIME,
                note = "Original protected payment"
            )
            purchaseOperation to paymentOperation
        }

        assertEquals(3_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })

        val rejection = runCatching {
            runBlocking {
                operationRepository.updatePayment(
                    workspaceId = workspace.id,
                    operationId = originalPayment.id,
                    amountMinor = 6_000L,
                    occurredAt = FIXED_TIME,
                    note = "Rejected overpayment"
                )
            }
        }.exceptionOrNull()
        assertTrue(rejection is IllegalArgumentException)
        assertTrue(rejection?.message.orEmpty().contains("exceeds the outstanding purchase balance", ignoreCase = true))

        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, originalPayment.id)?.isVoided ?: true
        })
        assertEquals(
            originalPayment.amountMinor,
            runBlocking {
                database.operationDao().getPaymentAllocationForOperation(workspace.id, originalPayment.id)?.amountMinor
                    ?: -1L
            }
        )
        assertEquals(3_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })
        val paymentRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.PAYMENT)
            ).first()
        }
        assertEquals(1, paymentRows.size)
        assertEquals(originalPayment.id, paymentRows.single().id)
        assertFalse(paymentRows.single().isVoided)
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, purchase.id)?.isVoided ?: true
        })
    }

    @Test
    fun correctingVoidedTransferIsRejectedWithoutCreatingReplacementOrChangingAudit() {
        val destinationWorkspace = workspace.copy(
            id = "history-transfer-voided-correction-destination",
            name = "History transfer voided correction destination"
        )
        val originalTransfer = runBlocking {
            database.workspaceDao().insert(destinationWorkspace)
            operationRepository.recordTransfer(
                sourceWorkspaceId = workspace.id,
                destinationWorkspaceId = destinationWorkspace.id,
                amountMinor = 2_500L,
                occurredAt = FIXED_TIME,
                note = "Transfer that will be voided"
            )
        }

        runBlocking {
            operationRepository.voidLinkedOperation(
                workspaceId = destinationWorkspace.id,
                operationId = originalTransfer.destinationOperationId
            )
        }

        val rejection = runCatching {
            runBlocking {
                operationRepository.updateTransfer(
                    workspaceId = destinationWorkspace.id,
                    operationId = originalTransfer.destinationOperationId,
                    amountMinor = 4_200L,
                    occurredAt = FIXED_TIME + 60_000L,
                    note = "Must not replace a voided transfer"
                )
            }
        }.exceptionOrNull()

        assertTrue(rejection is IllegalArgumentException)
        assertTrue(rejection?.message.orEmpty().contains("Only an active transfer can be corrected"))

        val sourceOriginal = runBlocking {
            database.operationDao().getById(workspace.id, originalTransfer.sourceOperationId)
        }
        val destinationOriginal = runBlocking {
            database.operationDao().getById(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )
        }
        assertTrue(sourceOriginal?.isVoided == true)
        assertTrue(destinationOriginal?.isVoided == true)
        assertEquals(originalTransfer.amountMinor, sourceOriginal?.amountMinor)
        assertEquals(originalTransfer.amountMinor, destinationOriginal?.amountMinor)
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                originalTransfer.sourceOperationId
            )?.id
        })
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )?.id
        })

        val sourceHistory = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        val destinationHistory = runBlocking {
            operationRepository.observeHistory(
                destinationWorkspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        assertEquals(1, sourceHistory.size)
        assertEquals(1, destinationHistory.size)
        assertEquals(originalTransfer.sourceOperationId, sourceHistory.single().id)
        assertEquals(originalTransfer.destinationOperationId, destinationHistory.single().id)
        assertTrue(sourceHistory.single().isVoided)
        assertTrue(destinationHistory.single().isVoided)
    }

    @Test
    fun correctingTransferWithArchivedWorkspaceIsRejectedWithoutMutatingEitherSide() {
        val destinationWorkspace = workspace.copy(
            id = "history-transfer-archived-correction-destination",
            name = "History transfer archived correction destination"
        )
        val originalTransfer = runBlocking {
            database.workspaceDao().insert(destinationWorkspace)
            operationRepository.recordTransfer(
                sourceWorkspaceId = workspace.id,
                destinationWorkspaceId = destinationWorkspace.id,
                amountMinor = 3_100L,
                occurredAt = FIXED_TIME,
                note = "Transfer before destination archive"
            )
        }

        runBlocking {
            database.workspaceDao().archive(destinationWorkspace.id, FIXED_TIME + 1L)
        }

        val rejection = runCatching {
            runBlocking {
                operationRepository.updateTransfer(
                    workspaceId = workspace.id,
                    operationId = originalTransfer.sourceOperationId,
                    amountMinor = 4_600L,
                    occurredAt = FIXED_TIME + 60_000L,
                    note = "Must not update archived workspace transfer"
                )
            }
        }.exceptionOrNull()

        assertTrue(rejection is IllegalArgumentException)
        assertTrue(rejection?.message.orEmpty().contains("Transfer relation or workspaces are no longer valid"))

        val source = runBlocking {
            database.operationDao().getById(workspace.id, originalTransfer.sourceOperationId)
        }
        val destination = runBlocking {
            database.operationDao().getById(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )
        }
        assertTrue(source != null && !source.isVoided)
        assertTrue(destination != null && !destination.isVoided)
        assertEquals(originalTransfer.amountMinor, source?.amountMinor)
        assertEquals(originalTransfer.amountMinor, destination?.amountMinor)
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                originalTransfer.sourceOperationId
            )?.id
        })
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )?.id
        })

        val sourceHistory = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        val destinationHistory = runBlocking {
            operationRepository.observeHistory(
                destinationWorkspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        assertEquals(1, sourceHistory.size)
        assertEquals(1, destinationHistory.size)
        assertEquals(originalTransfer.sourceOperationId, sourceHistory.single().id)
        assertEquals(originalTransfer.destinationOperationId, destinationHistory.single().id)
        assertFalse(sourceHistory.single().isVoided)
        assertFalse(destinationHistory.single().isVoided)
    }

    @Test
    fun correctingTransferWithArchivedSourceWorkspaceIsRejectedWithoutMutatingEitherSide() {
        val destinationWorkspace = workspace.copy(
            id = "history-transfer-archived-source-correction-destination",
            name = "History transfer archived source correction destination"
        )
        val originalTransfer = runBlocking {
            database.workspaceDao().insert(destinationWorkspace)
            operationRepository.recordTransfer(
                sourceWorkspaceId = workspace.id,
                destinationWorkspaceId = destinationWorkspace.id,
                amountMinor = 3_200L,
                occurredAt = FIXED_TIME,
                note = "Transfer before source archive"
            )
        }

        runBlocking {
            database.workspaceDao().archive(workspace.id, FIXED_TIME + 1L)
        }

        val rejection = runCatching {
            runBlocking {
                operationRepository.updateTransfer(
                    workspaceId = destinationWorkspace.id,
                    operationId = originalTransfer.destinationOperationId,
                    amountMinor = 4_700L,
                    occurredAt = FIXED_TIME + 60_000L,
                    note = "Must not update archived source workspace transfer"
                )
            }
        }.exceptionOrNull()

        assertTrue(rejection is IllegalArgumentException)
        assertTrue(rejection?.message.orEmpty().contains("Transfer relation or workspaces are no longer valid"))

        val source = runBlocking {
            database.operationDao().getById(workspace.id, originalTransfer.sourceOperationId)
        }
        val destination = runBlocking {
            database.operationDao().getById(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )
        }
        assertTrue(source != null && !source.isVoided)
        assertTrue(destination != null && !destination.isVoided)
        assertEquals(originalTransfer.amountMinor, source?.amountMinor)
        assertEquals(originalTransfer.amountMinor, destination?.amountMinor)
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                originalTransfer.sourceOperationId
            )?.id
        })
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )?.id
        })

        val sourceHistory = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        val destinationHistory = runBlocking {
            operationRepository.observeHistory(
                destinationWorkspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        assertEquals(1, sourceHistory.size)
        assertEquals(1, destinationHistory.size)
        assertEquals(originalTransfer.sourceOperationId, sourceHistory.single().id)
        assertEquals(originalTransfer.destinationOperationId, destinationHistory.single().id)
        assertFalse(sourceHistory.single().isVoided)
        assertFalse(destinationHistory.single().isVoided)
    }

    @Test
    fun correctingTransferThroughUnrelatedWorkspaceIsRejectedWithoutMutatingEitherSide() {
        val destinationWorkspace = workspace.copy(
            id = "history-transfer-scope-destination",
            name = "History transfer scope destination"
        )
        val unrelatedWorkspace = workspace.copy(
            id = "history-transfer-scope-unrelated",
            name = "History transfer scope unrelated"
        )
        val originalTransfer = runBlocking {
            database.workspaceDao().insert(destinationWorkspace)
            database.workspaceDao().insert(unrelatedWorkspace)
            operationRepository.recordTransfer(
                sourceWorkspaceId = workspace.id,
                destinationWorkspaceId = destinationWorkspace.id,
                amountMinor = 3_300L,
                occurredAt = FIXED_TIME,
                note = "Transfer with strict workspace scope"
            )
        }

        val rejection = runCatching {
            runBlocking {
                operationRepository.updateTransfer(
                    workspaceId = unrelatedWorkspace.id,
                    operationId = originalTransfer.sourceOperationId,
                    amountMinor = 4_800L,
                    occurredAt = FIXED_TIME + 60_000L,
                    note = "Must not cross workspace boundary"
                )
            }
        }.exceptionOrNull()

        assertTrue(rejection is IllegalArgumentException)
        assertTrue(rejection?.message.orEmpty().contains("Transfer was not found in this workspace"))

        val source = runBlocking {
            database.operationDao().getById(workspace.id, originalTransfer.sourceOperationId)
        }
        val destination = runBlocking {
            database.operationDao().getById(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )
        }
        assertTrue(source != null && !source.isVoided)
        assertTrue(destination != null && !destination.isVoided)
        assertEquals(originalTransfer.amountMinor, source?.amountMinor)
        assertEquals(originalTransfer.amountMinor, destination?.amountMinor)
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                workspace.id,
                originalTransfer.sourceOperationId
            )?.id
        })
        assertEquals(originalTransfer.id, runBlocking {
            database.operationDao().getTransferForOperation(
                destinationWorkspace.id,
                originalTransfer.destinationOperationId
            )?.id
        })

        val sourceHistory = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        val destinationHistory = runBlocking {
            operationRepository.observeHistory(
                destinationWorkspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER)
            ).first()
        }
        assertEquals(listOf(originalTransfer.sourceOperationId), sourceHistory.map { it.id })
        assertEquals(listOf(originalTransfer.destinationOperationId), destinationHistory.map { it.id })
        assertFalse(sourceHistory.single().isVoided)
        assertFalse(destinationHistory.single().isVoided)
    }

    @Test
    fun editingIncomeWithNonPositiveAmountKeepsEditorOpenAndDoesNotMutateOriginal() {
        val originalIncomeId = runBlocking {
            operationRepository.recordIncome(
                workspace.id,
                1_250L,
                FIXED_TIME,
                "Protected income"
            ).id
        }
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onAllNodesWithText(context.getString(R.string.income)).get(0).performClick()
        val historyRowTag = "operation-history-$originalIncomeId"
        val detailsTag = "operation-details-$originalIncomeId"
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag(historyRowTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(historyRowTag).performScrollTo()
        composeRule.onNodeWithTag(detailsTag).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("0")
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm)).performClick()

        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("operation-edit-amount-error", useUnmergedTree = true)
            .assertTextContains(context.getString(R.string.operation_amount_invalid))
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, originalIncomeId)?.isVoided ?: true
        })
        val incomeRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.INCOME)
            ).first()
        }
        assertEquals(1, incomeRows.size)
        assertEquals(originalIncomeId, incomeRows.single().id)
        assertEquals(1_250L, incomeRows.single().amountMinor)
        assertFalse(incomeRows.single().isVoided)
    }

    @Test
    fun editingExpenseWithNonPositiveAmountKeepsEditorOpenAndDoesNotMutateOriginal() {
        val originalExpenseId = originalOperationId
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        val detailsLabel = context.getString(R.string.details)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(detailsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(detailsLabel).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("0")
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm)).performClick()

        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("operation-edit-amount-error", useUnmergedTree = true)
            .assertTextContains(context.getString(R.string.operation_amount_invalid))
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, originalExpenseId)?.isVoided ?: true
        })
        val expenseRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.EXPENSE)
            ).first()
        }
        assertEquals(1, expenseRows.size)
        assertEquals(originalExpenseId, expenseRows.single().id)
        assertEquals(1_250L, expenseRows.single().amountMinor)
        assertFalse(expenseRows.single().isVoided)
    }

    @Test
    fun editingIncomeWithOverlongNoteIsSafelyLimitedToMaximumAndPreservesAudit() {
        val originalIncome = runBlocking {
            operationRepository.recordIncome(workspace.id, 1_250L, FIXED_TIME, "Original income note")
        }
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        composeRule.onAllNodesWithText(context.getString(R.string.income)).get(0).performClick()
        val detailsLabel = context.getString(R.string.details)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(detailsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(detailsLabel).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()

        val noteLabel = context.getString(R.string.note_optional)
        composeRule.onNodeWithText(noteLabel).performTextClearance()
        // The production field enforces the 2,000-character limit at input time.
        composeRule.onNodeWithText(noteLabel).performTextInput("x".repeat(2_001))
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm)).performClick()

        composeRule.waitUntil(5_000) {
            runBlocking {
                val original = database.operationDao().getById(workspace.id, originalIncome.id)
                val incomeRows = operationRepository.observeHistory(
                    workspace.id,
                    OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.INCOME)
                ).first()
                original?.isVoided == true && incomeRows.size == 2 &&
                    incomeRows.any {
                it.id != originalIncome.id && !it.isVoided &&
                    it.note?.endsWith("x".repeat(2_000)) == true &&
                    it.note.startsWith("Correction of operation ")
            }
            }
        }

        val originalAfterEdit = runBlocking {
            database.operationDao().getById(workspace.id, originalIncome.id)
        } ?: throw AssertionError("Original income must remain persisted for audit")
        assertTrue(originalAfterEdit.isVoided)
        assertEquals(1_250L, originalAfterEdit.amountMinor)
        assertEquals("Original income note", originalAfterEdit.note)

        val incomeRows = runBlocking {
            operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.INCOME)
            ).first()
        }
        assertEquals(2, incomeRows.size)
        val corrected = incomeRows.single { it.id != originalIncome.id }
        assertFalse(corrected.isVoided)
        assertEquals(1_250L, corrected.amountMinor)
        val correctedNote = corrected.note ?: throw AssertionError("Corrected income must retain its audit note")
        assertTrue(correctedNote.startsWith("Correction of operation "))
        assertTrue(correctedNote.endsWith("x".repeat(2_000)))
        assertEquals(2_000, correctedNote.substringAfter(" — ").length)
    }

    @Test
    fun multiPurchasePaymentDetailsShowEveryAllocatedSupplier() {
        val payment = runBlocking {
            val product = ProductEntity(
                id = "history-multi-payment-product",
                workspaceId = workspace.id,
                name = "History multi payment product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
            database.productDao().insertProduct(product)
            val first = operationRepository.recordPurchase(
                workspace.id,
                listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
                occurredAt = FIXED_TIME,
                note = "First allocated purchase",
                supplierName = "Supplier Alpha"
            )
            val second = operationRepository.recordPurchase(
                workspace.id,
                listOf(PurchaseLineDraft(product.id, 1_000L, 3_000L)),
                occurredAt = FIXED_TIME + 1L,
                note = "Second allocated purchase",
                supplierName = "Supplier Beta"
            )
            operationRepository.recordPaymentAcrossPurchases(
                workspace.id,
                listOf(first.id, second.id),
                6_000L,
                FIXED_TIME + 2L,
                "Combined supplier settlement"
            )
        }

        val allocationDetails = runBlocking {
            operationRepository.getPaymentAllocationDetails(workspace.id, payment.id)
        }
        assertEquals(listOf("Supplier Alpha", "Supplier Beta"), allocationDetails.map { it.supplierName })

        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }
        composeRule.onNodeWithText(context.getString(R.string.payments_label)).performClick()
        val detailsLabel = context.getString(R.string.details)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(detailsLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Combined supplier settlement")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Combined supplier settlement").performScrollTo()
        composeRule.onNodeWithTag("operation-details-${payment.id}").performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithText(context.getString(R.string.supplier_value, "Supplier Alpha"))
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(context.getString(R.string.supplier_value, "Supplier Beta"))
                    .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.supplier_value, "Supplier Alpha"))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.supplier_value, "Supplier Beta"))
            .assertIsDisplayed()
        assertEquals(6_000L, payment.amountMinor)
    }

    @Test
    fun purchaseAndSaleDetailsShowEveryItemQuantityAndPrice() {
        var purchaseOperationId: String? = null
        var saleOperationId: String? = null
        var requestedSaleEditId: String? = null
        runBlocking {
            val product = ProductEntity(
                id = "history-itemized-product",
                workspaceId = workspace.id,
                name = "Itemized history product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
            database.productDao().insertProduct(product)
            val purchaseOperation = operationRepository.recordPurchase(
                workspace.id,
                listOf(PurchaseLineDraft(product.id, 2_500L, 500L)),
                occurredAt = FIXED_TIME,
                note = "Itemized purchase",
                supplierName = "Supplier Gamma"
            )
            val saleOperation = saleRepository.recordSale(
                workspace.id,
                listOf(SaleLineDraft(product.id, 1_000L, 800L)),
                occurredAt = FIXED_TIME + 1L,
                customerName = "Customer Delta",
                note = "Itemized sale"
            )

            purchaseOperationId = purchaseOperation.id
            saleOperationId = saleOperation.id
            // Verify the repository contract independently from Compose scheduling.
            val purchase = operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.PURCHASE)
            ).first().single()
            val purchaseLines = operationRepository.getPurchaseLineDetails(workspace.id, purchase.id)
            assertEquals(1, purchaseLines.size)
            assertEquals("Itemized history product", purchaseLines.single().productName)
            assertEquals(2_500L, purchaseLines.single().quantityMilli)
            assertEquals(500L, purchaseLines.single().unitPriceMinor)

            val sale = operationRepository.observeHistory(
                workspace.id,
                OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.SALE)
            ).first().single()
            val saleLines = saleRepository.getSaleLineDetails(workspace.id, sale.id)
            assertEquals(1, saleLines.size)
            assertEquals("Itemized history product", saleLines.single().productName)
            assertEquals(1_000L, saleLines.single().quantityMilli)
            assertEquals(800L, saleLines.single().unitPriceMinor)
        }

        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(
                workspace = workspace,
                viewModel = viewModel,
                onBack = {},
                onEditSale = { requestedSaleEditId = it }
            )
        }

        composeRule.onNodeWithTag("history-filter-purchases").performScrollTo().performClick()
        // Wait for the filtered Flow to replace the previous (expense) page before
        // opening a card. Otherwise the stale first Details action can open the wrong row.
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Itemized purchase")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Itemized purchase").performScrollTo()
        val detailsLabel = context.getString(R.string.details)
        composeRule.onNodeWithTag("operation-details-${purchaseOperationId}")
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        // The details dialog first renders a loading state while its line query runs.
        // Wait for the actual line content rather than assuming the dialog title means
        // the asynchronous details query has completed (API 26 is slower here).
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithText("Itemized history product", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Itemized history product", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.quantity_value, "2.5 unité")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.unit_price_value, "5.00 DZD")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.line_total_value, "12.50", "DZD")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.close)).performClick()

        composeRule.onNodeWithText(context.getString(R.string.sale_title)).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Itemized sale")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Itemized sale").performScrollTo()
        composeRule.onNodeWithTag("operation-details-${saleOperationId}")
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_details_title))
            .assertIsDisplayed()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Itemized history product", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Itemized history product", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.quantity_value, "1 unité")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.unit_price_value, "8.00 DZD"))
            .assertExists()
        composeRule.onNodeWithText(context.getString(R.string.line_total_value, "8.00", "DZD"))
            .assertExists()
        composeRule.onNodeWithTag("history-edit-sale-$saleOperationId")
            .assertIsDisplayed().performClick()
        assertEquals(saleOperationId, requestedSaleEditId)
    }

    @Test
    fun selectingExpenseFilterHidesIncomeWithoutChangingStoredHistory() {
        runBlocking {
            operationRepository.recordIncome(
                workspace.id,
                2_500L,
                FIXED_TIME + 1L,
                "UI audit income"
            )
        }
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent {
            OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {})
        }

        // Wait for the source data, not a LazyColumn semantics node: the income
        // row can be outside the composed viewport on slower API 26 emulators.
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first()
                    .any { it.note == "UI audit income" && it.id != originalOperationId }
            }
        }
        composeRule.onNodeWithTag("history-filter-expenses").performScrollTo().performClick()

        // Await the repository's filtered query rather than polling a LazyColumn child
        // that may not be composed yet on API 26. Then materialize the expected row.
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(
                    workspace.id,
                    OperationHistoryFilter(
                        operationType = com.medcabine.app.data.OperationType.EXPENSE
                    )
                ).first().let { rows ->
                    rows.any { it.id == originalOperationId } &&
                        rows.none { it.note == "UI audit income" }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-$originalOperationId"))
        composeRule.onNodeWithTag("operation-note-$originalOperationId").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("UI audit income").fetchSemanticsNodes().isEmpty()
        )

        val allOperations = runBlocking {
            operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first()
        }
        assertEquals(2, allOperations.size)
        assertEquals(
            1,
            allOperations.count { it.operationType == com.medcabine.app.data.OperationType.EXPENSE.name }
        )
        assertEquals(
            1,
            allOperations.count { it.operationType == com.medcabine.app.data.OperationType.INCOME.name }
        )
    }

    @Test
    fun historySearchFindsAnOperationByItsNote() {
        launchHistoryScreen()
        composeRule.onNodeWithTag("history-search-field").performTextInput("UI audit expense")
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter(search = "UI audit expense"))
                    .first().any { it.id == originalOperationId }
            }
        }
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-$originalOperationId"))
        composeRule.onNodeWithTag("operation-note-$originalOperationId").assertIsDisplayed()
    }

    @Test
    fun historySearchWithNoMatchShowsAnEmptyStateWithoutMutatingRecords() {
        launchHistoryScreen()
        composeRule.onNodeWithTag("history-search-field").performTextInput("no-such-operation-8472")
        composeRule.onNodeWithTag("history-empty-state").performScrollTo().assertIsDisplayed()
        assertEquals(1, runBlocking { operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first().size })
    }

    @Test
    fun clearingHistorySearchRestoresAllMatchingOperations() {
        runBlocking { operationRepository.recordIncome(workspace.id, 2_500L, FIXED_TIME + 1L, "Second visible record") }
        launchHistoryScreen()
        val search = composeRule.onNodeWithTag("history-search-field")
        search.performTextInput("UI audit expense")
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter(search = "UI audit expense"))
                    .first().none { it.note == "Second visible record" }
            }
        }
        search.performTextClearance()
        composeRule.waitUntil(15_000) {
            runBlocking { operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first().size == 2 }
        }
        // Let the independently collected UI Flow publish the restored page before
        // asking LazyColumn to measure the changed item set on older API emulators.
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-$originalOperationId"))
        composeRule.onNodeWithTag("operation-note-$originalOperationId").assertIsDisplayed()
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-" + runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first().single { it.note == "Second visible record" }.id
            }))
        composeRule.onNodeWithTag("operation-note-" + runBlocking { operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first().single { it.note == "Second visible record" }.id }).assertIsDisplayed()
        assertEquals(2, runBlocking { operationRepository.observeHistory(workspace.id, OperationHistoryFilter()).first().size })
    }

    @Test
    fun incomeFilterDisplaysIncomeAndHidesExpenseRows() {
        val incomeId = runBlocking { operationRepository.recordIncome(workspace.id, 3_000L, FIXED_TIME + 1L, "Income only row").id }
        launchHistoryScreen()
        composeRule.onNodeWithTag("history-filter-income").performScrollTo().performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.INCOME))
                    .first().any { it.id == incomeId }
            }
        }
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-$incomeId"))
        composeRule.onNodeWithTag("operation-history-$incomeId").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("operation-history-$originalOperationId").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun transferFilterShowsOnlyTheOutgoingSideInTheSourceWorkspace() {
        val destination = workspace.copy(id = "history-filter-destination", name = "History filter destination")
        val transfer = runBlocking {
            database.workspaceDao().insert(destination)
            operationRepository.recordTransfer(workspace.id, destination.id, 1_500L, FIXED_TIME + 1L, "Filter transfer")
        }
        launchHistoryScreen()
        composeRule.onNodeWithText(context.getString(R.string.transfers)).performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.TRANSFER))
                    .first().any { it.id == transfer.sourceOperationId && it.transferDirection == "OUTGOING" }
            }
        }
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-${transfer.sourceOperationId}"))
        composeRule.onNodeWithTag("operation-history-${transfer.sourceOperationId}").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("operation-history-$originalOperationId").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun purchaseFilterShowsPurchaseAndHidesExpenseRows() {
        val purchaseId = runBlocking {
            val product = ProductEntity("history-filter-purchase-product", workspace.id, "History filter product", null, "unité", null, null, FIXED_TIME, FIXED_TIME)
            database.productDao().insertProduct(product)
            operationRepository.recordPurchase(workspace.id, listOf(PurchaseLineDraft(product.id, 1_000L, 750L)), FIXED_TIME + 1L, "Filtered purchase", "Filter supplier").id
        }
        launchHistoryScreen()
        composeRule.onNodeWithTag("history-filter-purchases").performScrollTo().performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.PURCHASE))
                    .first().any { it.id == purchaseId }
            }
        }
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-$purchaseId"))
        composeRule.onNodeWithTag("operation-history-$purchaseId").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("operation-history-$originalOperationId").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun paymentFilterShowsPaymentInsteadOfItsPurchaseOrExpense() {
        val paymentId = runBlocking {
            val product = ProductEntity("history-filter-payment-product", workspace.id, "History filter payment product", null, "unité", null, null, FIXED_TIME, FIXED_TIME)
            database.productDao().insertProduct(product)
            val purchase = operationRepository.recordPurchase(workspace.id, listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)), FIXED_TIME + 1L, "Payment filter purchase")
            operationRepository.recordPayment(workspace.id, purchase.id, 1_000L, FIXED_TIME + 2L, "Payment filter record").id
        }
        launchHistoryScreen()
        composeRule.onNodeWithText(context.getString(R.string.payments_label)).performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter(operationType = com.medcabine.app.data.OperationType.PAYMENT))
                    .first().any { it.id == paymentId }
            }
        }
        composeRule.onNodeWithTag("operation-history-list")
            .performScrollToNode(hasTestTag("operation-history-$paymentId"))
        composeRule.onNodeWithTag("operation-history-$paymentId").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("operation-history-$originalOperationId").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun editingPaymentWithZeroAmountKeepsEditorOpenAndPreservesOriginalAllocation() {
        val (purchase, payment) = runBlocking {
            val product = ProductEntity(
                id = "history-payment-invalid-ui-product",
                workspaceId = workspace.id,
                name = "History payment invalid UI product",
                internalCode = null,
                unit = "unité",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
            database.productDao().insertProduct(product)
            val purchaseOperation = operationRepository.recordPurchase(
                workspaceId = workspace.id,
                lines = listOf(PurchaseLineDraft(product.id, 1_000L, 5_000L)),
                occurredAt = FIXED_TIME,
                note = "Invalid payment edit purchase"
            )
            val paymentOperation = operationRepository.recordPayment(
                workspaceId = workspace.id,
                purchaseOperationId = purchaseOperation.id,
                amountMinor = 2_000L,
                occurredAt = FIXED_TIME + 1L,
                note = "Protected payment"
            )
            purchaseOperation to paymentOperation
        }

        launchHistoryScreen()
        composeRule.onNodeWithTag("history-filter-payments").performScrollTo().performClick()
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("operation-history-${payment.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("operation-history-${payment.id}").performScrollTo()
        composeRule.onNodeWithTag("operation-details-${payment.id}").performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit)).performClick()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("0")
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm)).performClick()

        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("operation-edit-amount-error", useUnmergedTree = true)
            .assertTextContains(context.getString(R.string.operation_amount_invalid))
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, payment.id)?.isVoided ?: true
        })
        assertEquals(2_000L, runBlocking {
            database.operationDao().getPaymentAllocationForOperation(workspace.id, payment.id)?.amountMinor ?: -1L
        })
        assertEquals(3_000L, runBlocking {
            database.operationDao().observeOutstandingPurchaseBalance(workspace.id).first()
        })
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, purchase.id)?.isVoided ?: true
        })
    }

    @Test
    fun editingTransferWithNegativeAmountKeepsEditorOpenAndPreservesBothOriginalSides() {
        val destination = workspace.copy(
            id = "history-transfer-invalid-ui-destination",
            name = "History transfer invalid UI destination"
        )
        val transfer = runBlocking {
            database.workspaceDao().insert(destination)
            operationRepository.recordTransfer(
                workspace.id, destination.id, 2_500L, FIXED_TIME + 1L, "Protected transfer"
            )
        }

        launchHistoryScreen()
        composeRule.onNodeWithTag("history-filter-transfers").performScrollTo().performClick()
        val sourceRowTag = "operation-history-${transfer.sourceOperationId}"
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag(sourceRowTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(sourceRowTag).performScrollTo()
        composeRule.onNodeWithTag("operation-details-${transfer.sourceOperationId}")
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.operation_edit)).performClick()

        val amountLabel = context.getString(R.string.operation_amount) + " (" + workspace.currencyCode + ")"
        composeRule.onNodeWithText(amountLabel).performTextClearance()
        composeRule.onNodeWithText(amountLabel).performTextInput("-1")
        composeRule.onNodeWithText(context.getString(R.string.operation_edit_confirm)).performClick()

        composeRule.onNodeWithText(context.getString(R.string.operation_edit_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("operation-edit-amount-error", useUnmergedTree = true)
            .assertTextContains(context.getString(R.string.operation_amount_invalid))
        assertFalse(runBlocking {
            database.operationDao().getById(workspace.id, transfer.sourceOperationId)?.isVoided ?: true
        })
        assertFalse(runBlocking {
            database.operationDao().getById(destination.id, transfer.destinationOperationId)?.isVoided ?: true
        })
        assertEquals(transfer.id, runBlocking {
            database.operationDao().getTransferForOperation(workspace.id, transfer.sourceOperationId)?.id
        })
        assertEquals(2_500L, runBlocking {
            operationRepository.observeTotal(
                workspace.id, com.medcabine.app.data.OperationType.TRANSFER, 0L, Long.MAX_VALUE
            ).first()
        })
    }

    private fun launchHistoryScreen() {
        val viewModel = OperationHistoryViewModel(operationRepository, saleRepository)
        composeRule.setContent { OperationHistoryScreen(workspace = workspace, viewModel = viewModel, onBack = {}) }

        // Keep the viewport at the top so search and filter controls remain reachable.
        // Tests scroll to a result row only after applying a query or filter.
        composeRule.waitUntil(15_000) {
            runBlocking {
                operationRepository.observeHistory(workspace.id, OperationHistoryFilter())
                    .first().any { it.id == originalOperationId }
            }
        }
    }

    private companion object {
        const val FIXED_TIME = 1_799_000_000_000L
    }
}
