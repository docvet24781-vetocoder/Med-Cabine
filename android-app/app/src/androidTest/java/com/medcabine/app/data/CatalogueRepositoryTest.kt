package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PriceHistoryEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogueRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = CatalogueRepository(
        database = database,
        productDao = database.productDao(),
        productCodeDao = database.productCodeDao()
    ) { FIXED_TIME }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun createsProductAndScannedCodeInOneTransaction() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(
            workspaceId = WORKSPACE_ID,
            rawName = "  Produit   test ",
            rawUnit = " boîte ",
            scannedCode = ProductCodeInput("0001234567890", "EAN_13")
        )

        assertEquals("Produit test", product.name)
        assertEquals("boîte", product.unit)
        assertEquals(FIXED_TIME, product.createdAt)
        val lookup = repository.findByCode(WORKSPACE_ID, " 0001234567890 ")
        assertNotNull(lookup)
        assertEquals(product.id, lookup?.product?.id)
        assertEquals("0001234567890", lookup?.code?.value)
        assertEquals("EAN_13", lookup?.code?.format)
        assertEquals(1, repository.observeProducts(WORKSPACE_ID).first().size)
    }

    @Test
    fun duplicateScannedCodeRollsBackNewProduct() = runBlocking {
        seedWorkspace()
        val original = repository.createProduct(
            WORKSPACE_ID, "Produit original", "unité",
            ProductCodeInput("shared-code", "QR_CODE")
        )

        val error = runCatching {
            repository.createProduct(
                WORKSPACE_ID, "Produit qui ne doit pas rester", "unité",
                ProductCodeInput("shared-code", "QR_CODE")
            )
        }.exceptionOrNull()

        assertNotNull(error)
        val products = repository.observeProducts(WORKSPACE_ID).first()
        assertEquals(1, products.size)
        assertEquals(original.id, products.single().id)
        assertNull(repository.findByCode(WORKSPACE_ID, "another-code"))
        assertEquals(original.id, repository.findByCode(WORKSPACE_ID, "shared-code")?.product?.id)
    }

    @Test
    fun createsProductWithoutCodeAndKeepsCatalogueWorkspaceScoped() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")

        val product = repository.createProduct(WORKSPACE_ID, "Produit manuel", "kg")
        assertEquals(1, repository.observeProducts(WORKSPACE_ID).first().size)
        assertTrue(repository.observeProducts("other-workspace").first().isEmpty())
        assertNull(repository.findByCode(WORKSPACE_ID, "not-assigned"))
        assertEquals("Produit manuel", product.name)
    }

    @Test
    fun invalidProductNameDoesNotWriteAnything() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.createProduct(WORKSPACE_ID, "   ", "unité")
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(repository.observeProducts(WORKSPACE_ID).first().isEmpty())
    }

    @Test
    fun catalogueSearchMatchesNamesAndAssignedCodesWithinWorkspace() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        repository.createProduct(
            WORKSPACE_ID,
            "Vaccin respiratoire",
            "flacon",
            ProductCodeInput("0000456789012", "EAN_13")
        )
        repository.createProduct(
            "other-workspace",
            "Vaccin respiratoire autre espace",
            "flacon",
            ProductCodeInput("9999999999999", "EAN_13")
        )

        val byName = repository.observeCatalogue(WORKSPACE_ID, "RESPIRATOIRE").first()
        val byCode = repository.observeCatalogue(WORKSPACE_ID, "000045678").first()

        assertEquals(1, byName.size)
        assertEquals("Vaccin respiratoire", byName.single().name)
        assertEquals(1, byCode.size)
        assertEquals("Vaccin respiratoire", byCode.single().name)
        assertTrue(repository.observeCatalogue(WORKSPACE_ID, "999999").first().isEmpty())
    }

    @Test
    fun editingProductPreservesPurchasePriceFields() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(WORKSPACE_ID, "Ancien nom", "boîte")
        database.productDao().updateLatestPrice(
            workspaceId = WORKSPACE_ID,
            productId = product.id,
            priceMinor = 12_500L,
            purchaseAt = FIXED_TIME - 10_000L,
            recordedAt = FIXED_TIME - 9_000L
        )

        val updated = repository.updateProduct(WORKSPACE_ID, product.id, "  Nouveau   nom ", " paquet ")

        assertEquals("Nouveau nom", updated.name)
        assertEquals("paquet", updated.unit)
        assertEquals(12_500L, updated.latestPurchasePriceMinor)
        assertEquals(FIXED_TIME - 10_000L, updated.latestPurchaseAt)
        assertEquals(FIXED_TIME, updated.updatedAt)

        val error = runCatching {
            repository.updateProduct(WORKSPACE_ID, product.id, "   ", "unité")
        }.exceptionOrNull()
        assertNotNull(error)
        assertEquals("Nouveau nom", database.productDao().getProduct(WORKSPACE_ID, product.id)?.name)
    }

    @Test
    fun archiveAndRestorePreserveProductAndBarcode() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(
            WORKSPACE_ID,
            "Produit archivable",
            "unité",
            ProductCodeInput("archive-code-01", "QR_CODE")
        )

        repository.setProductArchived(WORKSPACE_ID, product.id, true)

        assertTrue(repository.observeCatalogue(WORKSPACE_ID).first().isEmpty())
        val archived = repository.observeCatalogue(WORKSPACE_ID, includeArchived = true).first()
        assertEquals(1, archived.size)
        assertTrue(archived.single().isArchived)
        assertEquals(product.id, repository.findByCode(WORKSPACE_ID, "archive-code-01")?.product?.id)

        repository.setProductArchived(WORKSPACE_ID, product.id, false)

        val restored = repository.observeCatalogue(WORKSPACE_ID).first()
        assertEquals(1, restored.size)
        assertEquals(product.id, restored.single().id)
        assertTrue(!restored.single().isArchived)
        assertEquals(product.id, repository.findByCode(WORKSPACE_ID, "archive-code-01")?.product?.id)
    }

    @Test
    fun productCanHaveMultipleCodesAndRemoveOnlySelectedIdentifier() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(WORKSPACE_ID, "Produit multi-code", "boîte")

        val ean = repository.addProductCode(WORKSPACE_ID, product.id, "0001234567890", "EAN_13")
        val qr = repository.addProductCode(WORKSPACE_ID, product.id, "QR:PRODUCT:001", "QR_CODE")

        val assigned = repository.observeProductCodes(WORKSPACE_ID, product.id).first()
        assertEquals(2, assigned.size)
        assertEquals(setOf(ean.value, qr.value), assigned.map { it.value }.toSet())
        assertEquals(product.id, repository.findByCode(WORKSPACE_ID, "0001234567890")?.product?.id)

        val duplicateError = runCatching {
            repository.addProductCode(WORKSPACE_ID, product.id, "0001234567890", "EAN_13")
        }.exceptionOrNull()
        assertNotNull(duplicateError)
        assertEquals(2, repository.observeProductCodes(WORKSPACE_ID, product.id).first().size)

        assertTrue(repository.removeProductCode(WORKSPACE_ID, product.id, ean.id))
        val remaining = repository.observeProductCodes(WORKSPACE_ID, product.id).first()
        assertEquals(1, remaining.size)
        assertEquals(qr.id, remaining.single().id)
        assertNull(repository.findByCode(WORKSPACE_ID, "0001234567890"))
        assertEquals(product.id, repository.findByCode(WORKSPACE_ID, "QR:PRODUCT:001")?.product?.id)
    }

    @Test
    fun productCodeManagementRejectsOtherWorkspaceAndArchivedProduct() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val product = repository.createProduct(WORKSPACE_ID, "Produit protégé", "unité")

        val crossWorkspaceError = runCatching {
            repository.addProductCode("other-workspace", product.id, "CROSS-SPACE", "CODE_128")
        }.exceptionOrNull()
        assertNotNull(crossWorkspaceError)
        assertTrue(repository.observeProductCodes(WORKSPACE_ID, product.id).first().isEmpty())

        repository.setProductArchived(WORKSPACE_ID, product.id, true)
        val archivedError = runCatching {
            repository.addProductCode(WORKSPACE_ID, product.id, "ARCHIVED-CODE", "CODE_128")
        }.exceptionOrNull()
        assertNotNull(archivedError)
        assertTrue(repository.observeProductCodes(WORKSPACE_ID, product.id).first().isEmpty())
    }

    @Test
    fun priceHistoryIsBoundedOrderedAndWorkspaceScoped() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val product = repository.createProduct(WORKSPACE_ID, "Produit historique", "flacon")
        val olderPurchase = "purchase-older"
        val newerPurchase = "purchase-newer"
        database.operationDao().insert(
            OperationEntity(
                id = olderPurchase,
                workspaceId = WORKSPACE_ID,
                operationType = "PURCHASE",
                amountMinor = 1_000L,
                occurredAt = FIXED_TIME - 20_000L,
                createdAt = FIXED_TIME - 19_000L,
                note = null
            )
        )
        database.operationDao().insert(
            OperationEntity(
                id = newerPurchase,
                workspaceId = WORKSPACE_ID,
                operationType = "PURCHASE",
                amountMinor = 1_500L,
                occurredAt = FIXED_TIME - 5_000L,
                createdAt = FIXED_TIME - 4_000L,
                note = null
            )
        )
        database.productDao().recordPurchasePrice(
            PriceHistoryEntity(
                id = "history-older",
                workspaceId = WORKSPACE_ID,
                productId = product.id,
                purchaseOperationId = olderPurchase,
                priceMinor = 1_000L,
                purchaseAt = FIXED_TIME - 20_000L,
                recordedAt = FIXED_TIME - 19_000L
            )
        )
        database.productDao().recordPurchasePrice(
            PriceHistoryEntity(
                id = "history-newer",
                workspaceId = WORKSPACE_ID,
                productId = product.id,
                purchaseOperationId = newerPurchase,
                priceMinor = 1_500L,
                purchaseAt = FIXED_TIME - 5_000L,
                recordedAt = FIXED_TIME - 4_000L
            )
        )

        val history = repository.getPriceHistory(WORKSPACE_ID, product.id, limit = 1)
        assertEquals(1, history.size)
        assertEquals("history-newer", history.single().id)
        assertEquals(1_500L, history.single().priceMinor)
        assertEquals(1_500L, database.productDao().getProduct(WORKSPACE_ID, product.id)?.latestPurchasePriceMinor)

        val crossWorkspaceError = runCatching {
            repository.getPriceHistory("other-workspace", product.id)
        }.exceptionOrNull()
        assertNotNull(crossWorkspaceError)
    }

    @Test
    fun priceHistoryClearlyMarksCancelledPurchasesWithoutDeletingAuditRows() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(WORKSPACE_ID, "Produit annulable", "boîte")
        val purchaseId = "purchase-cancelled-history"
        database.operationDao().insert(
            OperationEntity(
                id = purchaseId,
                workspaceId = WORKSPACE_ID,
                operationType = "PURCHASE",
                amountMinor = 2_500L,
                occurredAt = FIXED_TIME - 2_000L,
                createdAt = FIXED_TIME - 1_000L,
                note = "Purchase to cancel"
            )
        )
        database.productDao().recordPurchasePrice(
            PriceHistoryEntity(
                id = "history-cancelled",
                workspaceId = WORKSPACE_ID,
                productId = product.id,
                purchaseOperationId = purchaseId,
                priceMinor = 2_500L,
                purchaseAt = FIXED_TIME - 2_000L,
                recordedAt = FIXED_TIME - 1_000L
            )
        )

        database.operationDao().setVoided(WORKSPACE_ID, purchaseId, true)

        val history = repository.getPriceHistory(WORKSPACE_ID, product.id)
        assertEquals(1, history.size)
        assertEquals("history-cancelled", history.single().id)
        assertTrue(history.single().purchaseVoided)
        assertEquals(1, database.readInt(
            "SELECT COUNT(*) FROM price_history WHERE workspaceId = ? AND productId = ?",
            bind = { it.bindText(1, WORKSPACE_ID); it.bindText(2, product.id) }
        ))
    }

    @Test
    fun purchasePriceCacheUsesSameTieBreakOrderAsPriceHistory() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(WORKSPACE_ID, "Produit égalité", "boîte")
        val purchaseA = "purchase-tie-a"
        val purchaseZ = "purchase-tie-z"
        val sameDate = FIXED_TIME - 1_000L
        val sameRecordedAt = FIXED_TIME - 500L
        listOf(purchaseA, purchaseZ).forEach { purchaseId ->
            database.operationDao().insert(
                OperationEntity(
                    id = purchaseId,
                    workspaceId = WORKSPACE_ID,
                    operationType = "PURCHASE",
                    amountMinor = 1_000L,
                    occurredAt = sameDate,
                    createdAt = sameRecordedAt,
                    note = null
                )
            )
        }

        // Insert in reverse tie-break order: the cache must still follow the
        // exact ORDER BY used by priceHistory(), not whichever row was inserted last.
        database.productDao().recordPurchasePrice(
            PriceHistoryEntity(
                id = "history-z",
                workspaceId = WORKSPACE_ID,
                productId = product.id,
                purchaseOperationId = purchaseZ,
                priceMinor = 900L,
                purchaseAt = sameDate,
                recordedAt = sameRecordedAt
            )
        )
        database.productDao().recordPurchasePrice(
            PriceHistoryEntity(
                id = "history-a",
                workspaceId = WORKSPACE_ID,
                productId = product.id,
                purchaseOperationId = purchaseA,
                priceMinor = 100L,
                purchaseAt = sameDate,
                recordedAt = sameRecordedAt
            )
        )

        val orderedHistory = repository.getPriceHistory(WORKSPACE_ID, product.id)
        val expectedLatest = orderedHistory.first()
        val cachedProduct = database.productDao().getProduct(WORKSPACE_ID, product.id)
        assertEquals("history-z", expectedLatest.id)
        assertEquals(expectedLatest.priceMinor, cachedProduct?.latestPurchasePriceMinor)
        assertEquals(expectedLatest.purchaseAt, cachedProduct?.latestPurchaseAt)
    }


    @Test
    fun archivedWorkspaceRejectsAllCatalogueMutationsWithoutPartialWrites() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(WORKSPACE_ID, "Produit protégé", "boîte")
        val code = repository.addProductCode(WORKSPACE_ID, product.id, "ARCHIVE-PROTECTED-CODE", "CODE_128")
        database.workspaceDao().archive(WORKSPACE_ID, FIXED_TIME)

        val createError = runCatching { repository.createProduct(WORKSPACE_ID, "Produit interdit", "unité") }.exceptionOrNull()
        val editError = runCatching { repository.updateProduct(WORKSPACE_ID, product.id, "Nom modifié", "unité") }.exceptionOrNull()
        val archiveError = runCatching { repository.setProductArchived(WORKSPACE_ID, product.id, true) }.exceptionOrNull()
        val addCodeError = runCatching { repository.addProductCode(WORKSPACE_ID, product.id, "NEW-ARCHIVE-CODE", "QR_CODE") }.exceptionOrNull()
        val removeCodeError = runCatching { repository.removeProductCode(WORKSPACE_ID, product.id, code.id) }.exceptionOrNull()

        assertNotNull(createError)
        assertNotNull(editError)
        assertNotNull(archiveError)
        assertNotNull(addCodeError)
        assertNotNull(removeCodeError)
        val products = repository.observeProducts(WORKSPACE_ID).first()
        assertEquals(1, products.size)
        assertEquals("Produit protégé", products.single().name)
        assertEquals(false, products.single().isArchived)
        val codes = repository.observeProductCodes(WORKSPACE_ID, product.id).first()
        assertEquals(1, codes.size)
        assertEquals(code.id, codes.single().id)
        assertEquals("ARCHIVE-PROTECTED-CODE", codes.single().value)
    }


    @Test
    fun createProductNormalizesWhitespaceAndDefaultsBlankUnit() = runBlocking {
        seedWorkspace()

        val product = repository.createProduct(
            WORKSPACE_ID,
            "  Produit   avec    espaces  ",
            "   "
        )

        assertEquals("Produit avec espaces", product.name)
        assertEquals("unité", product.unit)
        assertEquals(1, repository.observeProducts(WORKSPACE_ID).first().size)
    }

    @Test
    fun createProductRejectsNameBeyondPolicyLimitWithoutPartialWrite() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.createProduct(
                WORKSPACE_ID,
                "N".repeat(ProductNamePolicy.MAX_LENGTH + 1),
                "unité"
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(repository.observeProducts(WORKSPACE_ID).first().isEmpty())
    }

    @Test
    fun createProductRejectsUnitBeyondLimitWithoutPartialWrite() = runBlocking {
        seedWorkspace()
        val error = runCatching {
            repository.createProduct(
                WORKSPACE_ID,
                "Produit unité trop longue",
                "u".repeat(31)
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(repository.observeProducts(WORKSPACE_ID).first().isEmpty())
    }

    @Test
    fun createProductRejectsUnknownWorkspaceWithoutWriting() = runBlocking {
        val error = runCatching {
            repository.createProduct("missing-workspace", "Produit orphelin", "unité")
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(repository.observeProducts("missing-workspace").first().isEmpty())
    }

    @Test
    fun createProductRejectsArchivedWorkspaceWithoutWriting() = runBlocking {
        seedWorkspace()
        database.workspaceDao().archive(WORKSPACE_ID, FIXED_TIME)

        val error = runCatching {
            repository.createProduct(WORKSPACE_ID, "Produit interdit", "unité")
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(repository.observeProducts(WORKSPACE_ID).first().isEmpty())
    }

    @Test
    fun updateProductRejectsUnknownProductWithoutWriting() = runBlocking {
        seedWorkspace()

        val error = runCatching {
            repository.updateProduct(WORKSPACE_ID, "missing-product", "Nom modifié", "unité")
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(repository.observeProducts(WORKSPACE_ID).first().isEmpty())
    }

    @Test
    fun updateProductRejectsProductFromAnotherWorkspaceWithoutMutation() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val foreign = repository.createProduct("other-workspace", "Produit étranger", "boîte")

        val error = runCatching {
            repository.updateProduct(WORKSPACE_ID, foreign.id, "Nom détourné", "unité")
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(
            "Produit étranger",
            repository.getProduct("other-workspace", foreign.id)?.name
        )
        assertTrue(repository.observeProducts(WORKSPACE_ID).first().isEmpty())
    }

    @Test
    fun updateProductRejectsArchivedProductWithoutChangingItsDetails() = runBlocking {
        seedWorkspace()
        val product = repository.createProduct(WORKSPACE_ID, "Produit archivé", "boîte")
        repository.setProductArchived(WORKSPACE_ID, product.id, true)

        val error = runCatching {
            repository.updateProduct(WORKSPACE_ID, product.id, "Nom interdit", "unité")
        }.exceptionOrNull()

        assertNotNull(error)
        val archived = repository.observeCatalogue(WORKSPACE_ID, includeArchived = true).first()
        assertEquals(1, archived.size)
        assertEquals("Produit archivé", archived.single().name)
        assertEquals("boîte", archived.single().unit)
        assertTrue(archived.single().isArchived)
    }

    @Test
    fun archiveProductRejectsProductFromAnotherWorkspaceWithoutMutation() = runBlocking {
        seedWorkspace()
        seedWorkspace("other-workspace")
        val foreign = repository.createProduct("other-workspace", "Produit étranger", "boîte")

        val error = runCatching {
            repository.setProductArchived(WORKSPACE_ID, foreign.id, true)
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(
            false,
            repository.getProduct("other-workspace", foreign.id)?.isArchived
        )
    }

    @Test
    fun removeProductCodeRejectsCodeOwnedByAnotherProductWithoutDeletingIt() = runBlocking {
        seedWorkspace()
        val owner = repository.createProduct(WORKSPACE_ID, "Produit propriétaire", "boîte")
        val other = repository.createProduct(WORKSPACE_ID, "Autre produit", "boîte")
        val code = repository.addProductCode(WORKSPACE_ID, owner.id, "OWNED-CODE-001", "CODE_128")

        val error = runCatching {
            repository.removeProductCode(WORKSPACE_ID, other.id, code.id)
        }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(code.id, repository.observeProductCodes(WORKSPACE_ID, owner.id).first().single().id)
        assertTrue(repository.observeProductCodes(WORKSPACE_ID, other.id).first().isEmpty())
        assertEquals(owner.id, repository.findByCode(WORKSPACE_ID, "OWNED-CODE-001")?.product?.id)
    }

    private suspend fun seedWorkspace(id: String = WORKSPACE_ID) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = "Workspace $id",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
        )
    }

    private companion object {
        const val WORKSPACE_ID = "catalogue-workspace"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
