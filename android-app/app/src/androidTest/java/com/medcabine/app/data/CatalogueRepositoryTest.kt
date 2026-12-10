package com.medcabine.app.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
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
    ).allowMainThreadQueries().build()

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
