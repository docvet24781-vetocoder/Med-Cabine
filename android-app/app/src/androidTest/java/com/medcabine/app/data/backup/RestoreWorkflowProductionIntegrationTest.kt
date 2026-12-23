package com.medcabine.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.MainActivity
import com.medcabine.app.MedCabineApplication
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.SaleLineDraft
import com.medcabine.app.data.SaleRepository
import com.medcabine.app.data.local.DatabaseReplacementOutcome
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
import com.medcabine.app.data.local.PriceHistoryEntity
import com.medcabine.app.data.local.ProductCodeEntity
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.PurchaseLineEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreWorkflowProductionIntegrationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun productionWorkflowRestoresThroughRoomAndSupportsTwoConsecutiveRestores() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val source = Uri.parse("content://restore-integration/backup")
        val originalSession = application.databaseSessionController.currentSession()
        val originalWorkspaceCount = originalSession.database.workspaceDao().countActive()
        val importRoot = java.io.File(context.noBackupFilesDir, "backup-imports")
        val importEntriesBefore = importRoot.listFiles().orEmpty().map { it.name }.toSet()
        val archive = ByteArrayOutputStream()
        val archiveBytes: ByteArray
        val inputStore: TrackingInputDocumentStore

        try {
            val archiveService = BackupArchiveService(
                snapshotter = RoomOwnedSqliteSnapshotter(originalSession.database, context),
                operationGate = originalSession.operationGate,
                schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                appVersion = "0.1.0"
            )
            archiveService.writeArchive(archive, 1_800_000_000_000L)
            archiveBytes = archive.toByteArray()
            assertTrue("The production Room snapshot must produce a non-empty backup.", archiveBytes.isNotEmpty())
            inputStore = TrackingInputDocumentStore(source, archiveBytes)

            val workflow = RestoreWorkflow.from(context, application, inputStore)

            val firstOutcome = workflow.restore(source)
            assertEquals(DatabaseReplacementOutcome.Installed, firstOutcome)

            val firstRestoredSession = application.databaseSessionController.currentSession()
            assertEquals(originalSession.generation + 1L, firstRestoredSession.generation)
            assertEquals(originalWorkspaceCount, firstRestoredSession.database.workspaceDao().countActive())
            assertEquals("ok", firstRestoredSession.database.readString("PRAGMA integrity_check"))

            val secondOutcome = workflow.restore(source)
            assertEquals(DatabaseReplacementOutcome.Installed, secondOutcome)

            val secondRestoredSession = application.databaseSessionController.currentSession()
            assertEquals(firstRestoredSession.generation + 1L, secondRestoredSession.generation)
            assertEquals(originalWorkspaceCount, secondRestoredSession.database.workspaceDao().countActive())
            assertEquals("ok", secondRestoredSession.database.readString("PRAGMA integrity_check"))
            assertEquals(2, inputStore.openCount.get())
            assertEquals("Every SAF input stream must be closed by the importer.", 2, inputStore.closedCount.get())
            assertTrue("The archive bytes supplied by the read-only document boundary must remain unchanged.",
                archiveBytes.contentEquals(inputStore.originalBytes))
            assertEquals(
                "Imported archive staging directories must be retired after both successful restores.",
                importEntriesBefore,
                importRoot.listFiles().orEmpty().map { it.name }.toSet()
            )

            val databaseDirectory = context.getDatabasePath("med-cabine.db").parentFile!!
            val terminalJournal = RestoreJournalStore(databaseDirectory).read()
            assertNotNull("The successful second restore must retain its durable terminal journal.", terminalJournal)
            assertEquals(RestoreJournalPhase.COMMITTED, terminalJournal?.phase)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun productionRestorePreservesWorkspaceCataloguePurchasePaymentAndStockLedger() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val source = Uri.parse("content://restore-integration/operational-data-backup")
        val session = application.databaseSessionController.currentSession()
        val database = session.database
        val workspaceId = "restore-data-${UUID.randomUUID()}"
        val productId = "restore-product-${UUID.randomUUID()}"
        val purchaseId = "restore-purchase-${UUID.randomUUID()}"
        val paymentId = "restore-payment-${UUID.randomUUID()}"
        val purchaseLineId = "restore-line-${UUID.randomUUID()}"
        val movementId = "restore-movement-${UUID.randomUUID()}"
        val codeId = "restore-code-${UUID.randomUUID()}"
        val allocationId = "restore-allocation-${UUID.randomUUID()}"
        val timestamp = 1_800_000_000_000L
        val archive = ByteArrayOutputStream()
        val inputStore: TrackingInputDocumentStore

        try {
            database.workspaceDao().insert(
                WorkspaceEntity(
                    id = workspaceId,
                    name = "Restore verification workspace",
                    iconKey = "wallet",
                    colorKey = "green",
                    currencyCode = "DZD",
                    createdAt = timestamp,
                    updatedAt = timestamp
                )
            )
            database.productDao().insertProduct(
                ProductEntity(
                    id = productId,
                    workspaceId = workspaceId,
                    name = "Restore verification product",
                    internalCode = "RESTORE-VERIFY",
                    unit = "unité",
                    latestPurchasePriceMinor = null,
                    latestPurchaseAt = null,
                    createdAt = timestamp,
                    updatedAt = timestamp
                )
            )
            database.productCodeDao().insert(
                ProductCodeEntity(
                    id = codeId,
                    workspaceId = workspaceId,
                    productId = productId,
                    value = "9900000000012",
                    format = "EAN_13",
                    createdAt = timestamp
                )
            )
            database.operationDao().insert(
                OperationEntity(
                    id = purchaseId,
                    workspaceId = workspaceId,
                    operationType = "PURCHASE",
                    amountMinor = 12_500L,
                    occurredAt = timestamp,
                    createdAt = timestamp,
                    note = "Restore test purchase",
                    supplierName = "Restore test supplier"
                )
            )
            database.operationDao().insertPurchaseLines(
                listOf(
                    PurchaseLineEntity(
                        id = purchaseLineId,
                        workspaceId = workspaceId,
                        operationId = purchaseId,
                        productId = productId,
                        quantityMilli = 2_500L,
                        unitPriceMinor = 5_000L,
                        lineTotalMinor = 12_500L
                    )
                )
            )
            database.productDao().recordPurchasePrice(
                PriceHistoryEntity(
                    id = "restore-price-${UUID.randomUUID()}",
                    workspaceId = workspaceId,
                    productId = productId,
                    purchaseOperationId = purchaseId,
                    priceMinor = 5_000L,
                    purchaseAt = timestamp,
                    recordedAt = timestamp
                )
            )
            database.operationDao().insert(
                OperationEntity(
                    id = paymentId,
                    workspaceId = workspaceId,
                    operationType = "PAYMENT",
                    amountMinor = 5_000L,
                    occurredAt = timestamp + 1_000L,
                    createdAt = timestamp + 1_000L,
                    note = "Restore test partial payment",
                    supplierName = "Restore test supplier"
                )
            )
            database.operationDao().insertAllocation(
                PaymentAllocationEntity(
                    id = allocationId,
                    workspaceId = workspaceId,
                    paymentOperationId = paymentId,
                    purchaseOperationId = purchaseId,
                    amountMinor = 5_000L
                )
            )
            database.stockMovementDao().insertAll(
                listOf(
                    StockMovementEntity(
                        id = movementId,
                        workspaceId = workspaceId,
                        productId = productId,
                        quantityDeltaMilli = 2_500L,
                        quantityBeforeMilli = 0L,
                        quantityAfterMilli = 2_500L,
                        movementType = "PURCHASE",
                        sourceOperationId = purchaseId,
                        sourceLineId = purchaseLineId,
                        reversalOfMovementId = null,
                        idempotencyKey = "restore-stock-${UUID.randomUUID()}",
                        occurredAt = timestamp,
                        createdAt = timestamp,
                        note = "Restore test purchase receipt"
                    )
                )
            )

            val expectedProduct = database.productDao().getProduct(workspaceId, productId)
            val expectedPurchase = database.operationDao().getById(workspaceId, purchaseId)
            val expectedPayment = database.operationDao().getById(workspaceId, paymentId)
            val expectedLines = database.operationDao().getPurchaseLines(workspaceId, purchaseId)
            val expectedPriceHistory = database.productDao().priceHistory(workspaceId, productId)
            val expectedAllocation = database.operationDao().getPaymentAllocationForOperation(workspaceId, paymentId)
            val expectedMovements = database.stockMovementDao().getBySourceOperation(workspaceId, purchaseId)
            assertNotNull(expectedProduct)
            assertNotNull(expectedPurchase)
            assertNotNull(expectedPayment)
            assertEquals(1, expectedLines.size)
            assertEquals(1, expectedPriceHistory.size)
            assertNotNull(expectedAllocation)
            assertEquals(1, expectedMovements.size)
            assertEquals(2_500L, database.stockMovementDao().getBalance(workspaceId, productId))
            assertEquals(5_000L, database.operationDao().allocatedAmount(purchaseId))

            val archiveService = BackupArchiveService(
                snapshotter = RoomOwnedSqliteSnapshotter(database, context),
                operationGate = session.operationGate,
                schemaVersion = BackupRestoreValidator.CURRENT_SCHEMA_VERSION,
                appVersion = "0.1.0"
            )
            archiveService.writeArchive(archive, timestamp + 2_000L)
            val archiveBytes = archive.toByteArray()
            assertTrue("The operational-data backup must not be empty.", archiveBytes.isNotEmpty())
            inputStore = TrackingInputDocumentStore(source, archiveBytes)
            val workflow = RestoreWorkflow.from(context, application, inputStore)

            repeat(2) { restoreIndex ->
                assertEquals(DatabaseReplacementOutcome.Installed, workflow.restore(source))
                val restored = application.databaseSessionController.currentSession()
                assertEquals("ok", restored.database.readString("PRAGMA integrity_check"))
                assertEquals(expectedProduct, restored.database.productDao().getProduct(workspaceId, productId))
                assertEquals(expectedPurchase, restored.database.operationDao().getById(workspaceId, purchaseId))
                assertEquals(expectedPayment, restored.database.operationDao().getById(workspaceId, paymentId))
                assertEquals(expectedLines, restored.database.operationDao().getPurchaseLines(workspaceId, purchaseId))
                assertEquals(expectedPriceHistory, restored.database.productDao().priceHistory(workspaceId, productId))
                assertEquals(expectedAllocation, restored.database.operationDao().getPaymentAllocationForOperation(workspaceId, paymentId))
                assertEquals(expectedMovements, restored.database.stockMovementDao().getBySourceOperation(workspaceId, purchaseId))
                assertEquals(2_500L, restored.database.stockMovementDao().getBalance(workspaceId, productId))
                assertEquals(5_000L, restored.database.operationDao().allocatedAmount(purchaseId))
                assertEquals(7_500L, restored.database.operationDao().getById(workspaceId, purchaseId)!!.amountMinor -
                    restored.database.operationDao().allocatedAmount(purchaseId))
                assertEquals(restoreIndex + 1, inputStore.openCount.get())
                assertEquals(restoreIndex + 1, inputStore.closedCount.get())
            }
            assertTrue("The importer must not mutate the caller-owned backup bytes.",
                archiveBytes.contentEquals(inputStore.originalBytes))

            // Exercise real application repositories against the restored Room session,
            // not only DAO reads: restored relations must remain usable for new operations.
            val restoredSession = application.databaseSessionController.currentSession()
            assertEquals("Two successful restores must publish two new session generations.",
                session.generation + 2L, restoredSession.generation)
            val restoredDatabase = restoredSession.database
            // Repositories must share the active production session gate. A fresh default
            // gate would bypass restore quiescence and would not prove production continuity.
            val restoredOperations = OperationRepository(
                database = restoredDatabase,
                operationDao = restoredDatabase.operationDao(),
                productDao = restoredDatabase.productDao(),
                operationGate = restoredSession.operationGate,
                now = { timestamp + 10_000L }
            )
            val followUpPayment = restoredOperations.recordPayment(
                workspaceId = workspaceId,
                purchaseOperationId = purchaseId,
                amountMinor = 1_000L,
                occurredAt = timestamp + 10_000L,
                note = "Post-restore payment verification"
            )
            assertEquals("PAYMENT", followUpPayment.operationType)
            assertEquals(6_000L, restoredDatabase.operationDao().allocatedAmount(purchaseId))
            assertEquals(6_500L, restoredDatabase.operationDao().getById(workspaceId, purchaseId)!!.amountMinor -
                restoredDatabase.operationDao().allocatedAmount(purchaseId))

            val restoredSales = SaleRepository(
                database = restoredDatabase,
                operationDao = restoredDatabase.operationDao(),
                productDao = restoredDatabase.productDao(),
                stockMovementDao = restoredDatabase.stockMovementDao(),
                operationGate = restoredSession.operationGate,
                now = { timestamp + 20_000L }
            )
            val followUpSale = restoredSales.recordSale(
                workspaceId = workspaceId,
                lines = listOf(SaleLineDraft(productId, 1_000L, 1_500L)),
                occurredAt = timestamp + 20_000L,
                customerName = "Post-restore customer",
                note = "Post-restore sale verification",
                requestId = "restore-follow-up-sale-$workspaceId"
            )
            assertEquals("SALE", followUpSale.operationType)
            assertEquals(1, restoredDatabase.operationDao().getSaleLines(workspaceId, followUpSale.id).size)
            assertEquals(1_500L, restoredDatabase.stockMovementDao().getBalance(workspaceId, productId))
            val followUpSaleMovement = restoredDatabase.stockMovementDao()
                .getBySourceOperation(workspaceId, followUpSale.id).single()
            assertEquals(-1_000L, followUpSaleMovement.quantityDeltaMilli)
            assertEquals(2_500L, followUpSaleMovement.quantityBeforeMilli)
            assertEquals(1_500L, followUpSaleMovement.quantityAfterMilli)
            assertEquals("ok", restoredDatabase.readString("PRAGMA integrity_check"))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun malformedArchiveFailsBeforeQuiescenceAndLeavesLiveRoomSessionUntouched() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val source = Uri.parse("content://restore-integration/malformed-backup")
        val originalSession = application.databaseSessionController.currentSession()
        val originalWorkspaceCount = originalSession.database.workspaceDao().countActive()
        val malformedBytes = ByteArray(128) { (it * 31).toByte() }
        val inputStore = TrackingInputDocumentStore(source, malformedBytes)

        try {
            val workflow = RestoreWorkflow.from(context, application, inputStore)
            var rejected = false
            try {
                workflow.restore(source)
            } catch (_: Exception) {
                rejected = true
            }

            assertTrue("A malformed backup must be rejected during import/preflight.", rejected)
            val currentSession = application.databaseSessionController.currentSession()
            assertEquals("A rejected backup must not publish a new Room session.",
                originalSession.generation, currentSession.generation)
            assertTrue("The original Room session must remain the active instance.",
                originalSession === currentSession)
            assertEquals(originalWorkspaceCount, currentSession.database.workspaceDao().countActive())
            assertEquals("ok", currentSession.database.readString("PRAGMA integrity_check"))
            assertEquals("The importer must open the selected SAF stream once.", 1, inputStore.openCount.get())
            assertEquals("The importer must close its stream after malformed input.", 1, inputStore.closedCount.get())
            assertTrue("The caller-owned malformed document bytes must remain unchanged.",
                malformedBytes.contentEquals(inputStore.originalBytes))
        } finally {
            scenario.close()
        }
    }

    private class TrackingInputDocumentStore(
        private val expectedUri: Uri,
        bytes: ByteArray
    ) : BackupInputDocumentStore {
        val originalBytes = bytes.copyOf()
        val openCount = AtomicInteger()
        val closedCount = AtomicInteger()

        override fun openInputStream(uri: Uri): InputStream {
            assertEquals(expectedUri, uri)
            openCount.incrementAndGet()
            return object : ByteArrayInputStream(originalBytes) {
                override fun close() {
                    closedCount.incrementAndGet()
                    super.close()
                }
            }
        }
    }
}
