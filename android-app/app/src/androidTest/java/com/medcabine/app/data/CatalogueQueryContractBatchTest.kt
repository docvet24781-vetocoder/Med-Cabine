package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogueQueryContractBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = CatalogueRepository(
        database,
        database.productDao(),
        database.productCodeDao()
    ) { FIXED_TIME }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun minimumPageLimitReturnsAtMostOneProduct() = runBlocking {
        seedWorkspace()
        repository.createProduct(WORKSPACE, "Alpha", "unit")
        repository.createProduct(WORKSPACE, "Beta", "unit")

        assertEquals(1, repository.observeCatalogue(WORKSPACE, limit = 1).first().size)
    }

    @Test
    fun maximumPageLimitAcceptsFiveHundredAndReturnsAllAvailableProducts() = runBlocking {
        seedWorkspace()
        repeat(3) { repository.createProduct(WORKSPACE, "Product $it", "unit") }

        assertEquals(3, repository.observeCatalogue(WORKSPACE, limit = 500).first().size)
    }

    @Test
    fun zeroPageLimitIsRejectedBeforeQuerySubscription() {
        assertThrows(IllegalArgumentException::class.java) {
            repository.observeCatalogue(WORKSPACE, limit = 0)
        }
    }

    @Test
    fun pageLimitAboveFiveHundredIsRejectedBeforeQuerySubscription() {
        assertThrows(IllegalArgumentException::class.java) {
            repository.observeCatalogue(WORKSPACE, limit = 501)
        }
    }

    @Test
    fun blankWorkspaceIdIsRejectedBeforeQuerySubscription() {
        assertThrows(IllegalArgumentException::class.java) {
            repository.observeCatalogue("")
        }
    }

    @Test
    fun whitespaceWorkspaceIdIsRejectedBeforeQuerySubscription() {
        assertThrows(IllegalArgumentException::class.java) {
            repository.observeCatalogue("   ")
        }
    }

    @Test
    fun catalogueSearchTrimsSurroundingWhitespace() = runBlocking {
        seedWorkspace()
        repository.createProduct(WORKSPACE, "Respiratory vaccine", "flacon")

        val result = repository.observeCatalogue(WORKSPACE, "   respiratory   ").first()

        assertEquals(listOf("Respiratory vaccine"), result.map { it.name })
    }

    @Test
    fun catalogueSearchUsesOnlyFirstOneHundredCharacters() = runBlocking {
        seedWorkspace()
        val codePrefix = "a".repeat(100)
        repository.createProduct(
            WORKSPACE,
            "Long identifier product",
            "unit",
            ProductCodeInput(codePrefix, "CODE_128")
        )

        val result = repository.observeCatalogue(WORKSPACE, codePrefix + "ignored-suffix").first()

        assertEquals(listOf("Long identifier product"), result.map { it.name })
    }

    @Test
    fun archivedProductsAreExcludedByDefaultEvenWhenTheyMatchSearch() = runBlocking {
        seedWorkspace()
        val active = repository.createProduct(WORKSPACE, "Respiratory active", "unit")
        val archived = repository.createProduct(WORKSPACE, "Respiratory archived", "unit")
        repository.setProductArchived(WORKSPACE, archived.id, true)

        val result = repository.observeCatalogue(WORKSPACE, "respiratory").first()

        assertEquals(listOf(active.id), result.map { it.id })
        assertTrue(result.none { it.isArchived })
    }

    @Test
    fun includeArchivedReturnsMatchingRowsAfterActiveRows() = runBlocking {
        seedWorkspace()
        val archived = repository.createProduct(WORKSPACE, "Alpha archived", "unit")
        val active = repository.createProduct(WORKSPACE, "Zulu active", "unit")
        repository.setProductArchived(WORKSPACE, archived.id, true)

        val result = repository.observeCatalogue(WORKSPACE, includeArchived = true).first()

        assertEquals(listOf(active.id, archived.id), result.map { it.id })
        assertEquals(listOf(false, true), result.map { it.isArchived })
    }

    private suspend fun seedWorkspace() {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = WORKSPACE,
                name = "Catalogue contract",
                iconKey = "wallet",
                colorKey = "emerald",
                currencyCode = "DZD",
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
        )
    }

    private companion object {
        const val WORKSPACE = "catalogue-query-contract"
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
