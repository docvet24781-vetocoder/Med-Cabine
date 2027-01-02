package com.medcabine.app.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.database.sqlite.SQLiteConstraintException
import com.medcabine.app.data.local.ProductCodeEntity
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProductCodeRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = ProductCodeRepository(database.productCodeDao()) { FIXED_TIME }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun supportsMultipleCodesForOneProductAndResolvesEachCode() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")

        val ean = repository.addCode("w1", "p1", " 0012345678905 ", "ean_13")
        val qr = repository.addCode("w1", "p1", "https://example.invalid/item/1", "qr_code")

        assertEquals("0012345678905", ean.value)
        assertEquals("EAN_13", ean.format)
        assertEquals(FIXED_TIME, ean.createdAt)
        assertEquals(ean.id, repository.findProductByCode("w1", "0012345678905")?.id)
        assertEquals(qr.id, repository.findProductByCode("w1", "https://example.invalid/item/1")?.id)
        assertEquals(2, repository.observeCodes("w1", "p1").first().size)
    }

    @Test
    fun sameCodeCannotBeAssignedTwiceInsideOneWorkspace() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        seedProduct("w1", "p2")
        repository.addCode("w1", "p1", "1234567890123", "EAN_13")

        val error = runCatching {
            repository.addCode("w1", "p2", "1234567890123", "EAN_13")
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException || error is android.database.sqlite.SQLiteConstraintException)
        assertNull(repository.findProductByCode("w1", "1234567890123").let { code ->
            if (code?.productId == "p2") code else null
        })
        assertEquals(1, repository.observeCodes("w1", "p1").first().size)
        assertTrue(repository.observeCodes("w1", "p2").first().isEmpty())
    }

    @Test
    fun sameCodeCanExistInDifferentWorkspaces() = runBlocking {
        seedWorkspace("w1")
        seedWorkspace("w2")
        seedProduct("w1", "p1")
        seedProduct("w2", "p2")

        val first = repository.addCode("w1", "p1", "shared-code", "CODE_128")
        val second = repository.addCode("w2", "p2", "shared-code", "CODE_128")

        assertEquals("p1", repository.findProductByCode("w1", "shared-code")?.productId)
        assertEquals("p2", repository.findProductByCode("w2", "shared-code")?.productId)
        assertTrue(first.id != second.id)
    }

    @Test
    fun rejectsProductFromAnotherWorkspaceWithoutWritingCode() = runBlocking {
        seedWorkspace("w1")
        seedWorkspace("w2")
        seedProduct("w2", "p2")

        val error = runCatching {
            repository.addCode("w1", "p2", "wrong-workspace", "QR_CODE")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertNull(repository.findProductByCode("w1", "wrong-workspace"))
        assertTrue(repository.observeCodes("w2", "p2").first().isEmpty())
    }

    @Test
    fun removeIsWorkspaceScopedAndReportsWhetherAnythingWasDeleted() = runBlocking {
        seedWorkspace("w1")
        seedWorkspace("w2")
        seedProduct("w1", "p1")
        seedProduct("w2", "p2")
        val code = repository.addCode("w1", "p1", "remove-me", "QR_CODE")

        assertFalse(repository.removeCode("w2", code.id))
        assertNotNull(repository.findProductByCode("w1", "remove-me"))
        assertTrue(repository.removeCode("w1", code.id))
        assertFalse(repository.removeCode("w1", code.id))
        assertNull(repository.findProductByCode("w1", "remove-me"))
    }

    @Test
    fun lookupIsWorkspaceScopedAndNormalizesInput() = runBlocking {
        seedWorkspace("w1")
        seedWorkspace("w2")
        seedProduct("w1", "p1")
        repository.addCode("w1", "p1", "  000123  ", "EAN_8")

        assertEquals("000123", repository.findProductByCode("w1", " 000123 ")?.value)
        assertNull(repository.findProductByCode("w2", "000123"))
    }

    @Test
    fun rejectsBlankWorkspaceAndProductIdentifiers() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")

        assertTrue(runCatching { repository.findProductByCode(" ", "123") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { repository.addCode("w1", " ", "123", "QR_CODE") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun databaseRejectsCrossWorkspaceProductCodeEvenWhenDaoGuardIsBypassed() = runBlocking {
        seedWorkspace("w1")
        seedWorkspace("w2")
        seedProduct("w2", "p2")

        val error = runCatching {
            database.productCodeDao().insert(
                ProductCodeEntity(
                    id = "invalid-cross-workspace",
                    workspaceId = "w1",
                    productId = "p2",
                    value = "must-not-cross",
                    format = "QR_CODE",
                    createdAt = FIXED_TIME
                )
            )
        }.exceptionOrNull()

        assertTrue(
            "Expected SQLite foreign-key protection (SQLite result code 787), got $error",
            error.isForeignKeyConstraintFailure()
        )
        assertNull(repository.findProductByCode("w1", "must-not-cross"))
    }


    @Test
    fun rejectsBlankCodeWithoutWriting() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")

        val error = runCatching {
            repository.addCode("w1", "p1", "   ", "QR_CODE")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(repository.observeCodes("w1", "p1").first().isEmpty())
    }

    @Test
    fun rejectsOversizedCodeWithoutWriting() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")

        val error = runCatching {
            repository.addCode(
                "w1",
                "p1",
                "x".repeat(ProductCodePolicy.MAX_CODE_LENGTH + 1),
                "QR_CODE"
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(repository.observeCodes("w1", "p1").first().isEmpty())
    }

    @Test
    fun rejectsUnsupportedFormatWithoutWriting() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")

        val error = runCatching {
            repository.addCode("w1", "p1", "valid-value", "NOT_A_REAL_FORMAT")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(repository.observeCodes("w1", "p1").first().isEmpty())
    }

    @Test
    fun rejectsBlankWorkspaceWhenAddingCode() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")

        val error = runCatching {
            repository.addCode(" ", "p1", "valid-value", "QR_CODE")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(repository.observeCodes("w1", "p1").first().isEmpty())
    }

    @Test
    fun rejectsArchivedProductWithoutWritingCode() = runBlocking {
        seedWorkspace("w1")
        database.productDao().insertProduct(
            ProductEntity(
                id = "archived",
                workspaceId = "w1",
                name = "Archived product",
                internalCode = null,
                unit = "piece",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME,
                isArchived = true
            )
        )

        val error = runCatching {
            repository.addCode("w1", "archived", "archived-code", "QR_CODE")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertNull(repository.findProductByCode("w1", "archived-code"))
        assertTrue(repository.observeCodes("w1", "archived").first().isEmpty())
    }

    @Test
    fun lookupReturnsNullForUnknownCode() = runBlocking {
        seedWorkspace("w1")

        assertNull(repository.findProductByCode("w1", "not-present"))
    }

    @Test
    fun removingOneCodeKeepsOtherCodesForSameProduct() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        val first = repository.addCode("w1", "p1", "first-code", "CODE_128")
        val second = repository.addCode("w1", "p1", "second-code", "QR_CODE")

        assertTrue(repository.removeCode("w1", first.id))
        val remaining = repository.observeCodes("w1", "p1").first()

        assertEquals(listOf(second.id), remaining.map { it.id })
        assertNull(repository.findProductByCode("w1", "first-code"))
        assertEquals(second.id, repository.findProductByCode("w1", "second-code")?.id)
    }

    @Test
    fun removedCodeCanBeAssignedAgain() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        seedProduct("w1", "p2")
        val original = repository.addCode("w1", "p1", "reusable-code", "QR_CODE")

        assertTrue(repository.removeCode("w1", original.id))
        val replacement = repository.addCode("w1", "p2", "reusable-code", "QR_CODE")

        assertEquals("p2", repository.findProductByCode("w1", "reusable-code")?.productId)
        assertTrue(original.id != replacement.id)
    }

    @Test
    fun observeCodesOrdersByCreationTime() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        var clock = FIXED_TIME
        val timedRepository = ProductCodeRepository(database.productCodeDao()) { clock++ }

        val later = timedRepository.addCode("w1", "p1", "later-code", "QR_CODE")
        val earlier = ProductCodeEntity(
            id = "earlier-code-id",
            workspaceId = "w1",
            productId = "p1",
            value = "earlier-code",
            format = "EAN_13",
            createdAt = FIXED_TIME - 10
        )
        database.productCodeDao().addToProduct(earlier)

        assertEquals(
            listOf(earlier.id, later.id),
            timedRepository.observeCodes("w1", "p1").first().map { it.id }
        )
    }

    @Test
    fun sameProductCannotReceiveSameCodeTwice() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        repository.addCode("w1", "p1", "same-product-code", "QR_CODE")

        val error = runCatching {
            repository.addCode("w1", "p1", "same-product-code", "QR_CODE")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals(1, repository.observeCodes("w1", "p1").first().size)
    }

    @Test
    fun observeCodesRejectsBlankWorkspaceIdentifier() {
        val error = runCatching { repository.observeCodes(" ", "p1") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun observeCodesRejectsBlankProductIdentifier() {
        val error = runCatching { repository.observeCodes("w1", " ") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun lookupRejectsBlankCodeValue() = runBlocking {
        seedWorkspace("w1")
        val error = runCatching { repository.findProductByCode("w1", "   ") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun removeRejectsBlankCodeIdentifier() = runBlocking {
        seedWorkspace("w1")
        val error = runCatching { repository.removeCode("w1", " ") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun acceptsCodeAtMaximumSupportedLengthAndResolvesItExactly() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        val maximumValue = "X".repeat(ProductCodePolicy.MAX_CODE_LENGTH)

        val saved = repository.addCode("w1", "p1", maximumValue, "CODE_128")

        assertEquals(maximumValue, saved.value)
        assertEquals(saved.id, repository.findProductByCode("w1", maximumValue)?.id)
        assertEquals(1, repository.observeCodes("w1", "p1").first().size)
    }

    @Test
    fun catalogueSearchFindsProductByPartialBarcode() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        repository.addCode("w1", "p1", "SKU-ABC-123", "CODE_128")

        val results = database.productDao()
            .observeCatalogue("w1", "ABC-1", false)
            .first()

        assertEquals(listOf("p1"), results.map { it.id })
    }

    @Test
    fun catalogueBarcodeSearchIsWorkspaceScoped() = runBlocking {
        seedWorkspace("w1")
        seedWorkspace("w2")
        seedProduct("w1", "p1")
        seedProduct("w2", "p2")
        repository.addCode("w1", "p1", "SHARED-BARCODE", "CODE_128")
        repository.addCode("w2", "p2", "SHARED-BARCODE", "CODE_128")

        val firstWorkspace = database.productDao()
            .observeCatalogue("w1", "SHARED", false)
            .first()
        val secondWorkspace = database.productDao()
            .observeCatalogue("w2", "SHARED", false)
            .first()

        assertEquals(listOf("p1"), firstWorkspace.map { it.id })
        assertEquals(listOf("p2"), secondWorkspace.map { it.id })
    }

    @Test
    fun catalogueBarcodeSearchExcludesArchivedProductsByDefault() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "active")
        seedProduct("w1", "archived")
        repository.addCode("w1", "active", "ARCHIVE-CHECK-A", "QR_CODE")
        repository.addCode("w1", "archived", "ARCHIVE-CHECK-B", "QR_CODE")
        database.productDao().setArchived("w1", "archived", true, FIXED_TIME + 1)

        val activeOnly = database.productDao()
            .observeCatalogue("w1", "ARCHIVE-CHECK", false)
            .first()
        val includingArchived = database.productDao()
            .observeCatalogue("w1", "ARCHIVE-CHECK", true)
            .first()

        assertEquals(listOf("active"), activeOnly.map { it.id })
        assertEquals(setOf("active", "archived"), includingArchived.map { it.id }.toSet())
    }

    @Test
    fun catalogueBarcodeSearchIsCaseInsensitive() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        repository.addCode("w1", "p1", "Vet-Med-QR-908", "QR_CODE")

        val results = database.productDao()
            .observeCatalogue("w1", "vet-med-qr", false)
            .first()

        assertEquals(listOf("p1"), results.map { it.id })
    }

    @Test
    fun catalogueSearchMatchesBarcodeWithoutMatchingProductName() = runBlocking {
        seedWorkspace("w1")
        seedProduct("w1", "p1")
        repository.addCode("w1", "p1", "ONLY-IN-CODE-771", "EAN_13")

        val results = database.productDao()
            .observeCatalogue("w1", "ONLY-IN-CODE", false)
            .first()

        assertEquals(1, results.size)
        assertEquals("p1", results.single().id)
        assertEquals("Product p1", results.single().name)
    }

    private suspend fun seedWorkspace(id: String) {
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

    private suspend fun seedProduct(workspaceId: String, productId: String) {
        database.productDao().insertProduct(
            ProductEntity(
                id = productId,
                workspaceId = workspaceId,
                name = "Product $productId",
                internalCode = null,
                unit = "piece",
                latestPurchasePriceMinor = null,
                latestPurchaseAt = null,
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
        )
    }

    private companion object {
        const val FIXED_TIME = 1_800_000_000_000L
    }
}


private fun Throwable?.isForeignKeyConstraintFailure(): Boolean {
    var current = this
    while (current != null) {
        if (current is SQLiteConstraintException) return true

        val message = current.message.orEmpty()
        if (message.contains("787") && message.contains("FOREIGN KEY constraint failed")) {
            return true
        }
        current = current.cause
    }
    return false
}
