package com.medcabine.app.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.ui.scanner.ScannedProductCode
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
            scannedCode = ScannedProductCode("0001234567890", "EAN_13")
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
            ScannedProductCode("shared-code", "QR_CODE")
        )

        val error = runCatching {
            repository.createProduct(
                WORKSPACE_ID, "Produit qui ne doit pas rester", "unité",
                ScannedProductCode("shared-code", "QR_CODE")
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
