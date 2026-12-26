package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.GatedPagingSource
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductCodeEntity
import com.medcabine.app.data.local.ProductCodeDao
import com.medcabine.app.data.local.ProductDao
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.PriceHistoryRecord
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import kotlinx.coroutines.flow.Flow
import java.util.UUID

data class ProductCodeLookup(val code: ProductCodeEntity, val product: ProductEntity)
data class ProductCodeInput(val value: String, val format: String)

class CatalogueRepository(
    private val database: MedCabineDatabase,
    private val productDao: ProductDao,
    private val productCodeDao: ProductCodeDao,
    private val operationGate: DatabaseOperationGate = DatabaseOperationGate(1L),
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeCatalogue(workspaceId: String, query: String = "", includeArchived: Boolean = false, limit: Int = DEFAULT_PAGE_SIZE): Flow<List<ProductEntity>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(limit in 1..MAX_PAGE_SIZE) { "Catalogue page size is out of range." }
        val normalizedQuery = query.trim().take(MAX_QUERY_LENGTH)
        return operationGate.observe(productDao.observeCatalogue(workspaceId, normalizedQuery, includeArchived, limit))
    }

    fun observeProducts(workspaceId: String): Flow<List<ProductEntity>> = observeCatalogue(workspaceId)

    fun pagedCatalogue(
        workspaceId: String,
        query: String = "",
        includeArchived: Boolean = false
    ): Flow<PagingData<ProductEntity>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        val normalizedQuery = query.trim().take(MAX_QUERY_LENGTH)
        return Pager(
            config = PagingConfig(
                pageSize = CATALOGUE_PAGE_SIZE,
                initialLoadSize = CATALOGUE_PAGE_SIZE,
                prefetchDistance = CATALOGUE_PREFETCH_DISTANCE,
                enablePlaceholders = false,
                maxSize = CATALOGUE_MAX_IN_MEMORY_ITEMS
            ),
            pagingSourceFactory = {
                GatedPagingSource<Int, ProductEntity>(
                    upstream = productDao.pagingCatalogue(workspaceId, normalizedQuery, includeArchived),
                    gate = operationGate
                )
            }
        ).flow
    }

    suspend fun getProduct(workspaceId: String, productId: String): ProductEntity? =
        operationGate.withOperation {
            require(workspaceId.isNotBlank()) { "Workspace is required." }
            require(productId.isNotBlank()) { "Product is required." }
            productDao.getProduct(workspaceId, productId)
        }

    suspend fun findByCode(workspaceId: String, rawCode: String): ProductCodeLookup? =
        operationGate.withOperation {
            require(workspaceId.isNotBlank()) { "Workspace is required." }
            val code = productCodeDao.findByValue(workspaceId, ProductCodePolicy.normalizeValue(rawCode))
                ?: return@withOperation null
            val product = productDao.getProduct(workspaceId, code.productId)
                ?: error("The product linked to this code could not be found.")
            ProductCodeLookup(code, product)
        }

    suspend fun createProduct(workspaceId: String, rawName: String, rawUnit: String, scannedCode: ProductCodeInput? = null): ProductEntity =
        operationGate.withOperation {
            database.withWriterTransaction {
                require(workspaceId.isNotBlank()) { "Workspace is required." }
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot create products." }
                val name = ProductNamePolicy.normalize(rawName)
                val unit = normalizeUnit(rawUnit)
                val timestamp = now()
                val product = ProductEntity(
                    id = UUID.randomUUID().toString(), workspaceId = workspaceId, name = name,
                    internalCode = null, unit = unit, latestPurchasePriceMinor = null,
                    latestPurchaseAt = null, createdAt = timestamp, updatedAt = timestamp
                )
                productDao.insertProduct(product)
                scannedCode?.let { scanned ->
                    productCodeDao.addToProduct(ProductCodeEntity(
                        id = UUID.randomUUID().toString(), workspaceId = workspaceId,
                        productId = product.id, value = ProductCodePolicy.normalizeValue(scanned.value),
                        format = ProductCodePolicy.normalizeFormat(scanned.format), createdAt = timestamp
                    ))
                }
                product
            }
        }

    suspend fun updateProduct(workspaceId: String, productId: String, rawName: String, rawUnit: String): ProductEntity =
        operationGate.withOperation {
            database.withWriterTransaction {
                require(workspaceId.isNotBlank()) { "Workspace is required." }
                require(productId.isNotBlank()) { "Product is required." }
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot edit products." }
                val existing = productDao.getProduct(workspaceId, productId)
                    ?: throw IllegalArgumentException("Product does not belong to this workspace.")
                require(!existing.isArchived) { "Restore this product before editing it." }
                val name = ProductNamePolicy.normalize(rawName)
                val unit = normalizeUnit(rawUnit)
                val changed = productDao.updateProductDetails(workspaceId, productId, name, unit, now())
                check(changed == 1) { "The product could not be updated." }
                productDao.getProduct(workspaceId, productId)
                    ?: error("The updated product could not be reloaded.")
            }
        }

    suspend fun setProductArchived(workspaceId: String, productId: String, archived: Boolean) =
        operationGate.withOperation {
            database.withWriterTransaction {
                require(workspaceId.isNotBlank()) { "Workspace is required." }
                require(productId.isNotBlank()) { "Product is required." }
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot change product archive state." }
                require(productDao.getProduct(workspaceId, productId) != null) {
                    "Product does not belong to this workspace."
                }
                val changed = productDao.setArchived(workspaceId, productId, archived, now())
                check(changed == 1) { "The product archive state could not be changed." }
            }
        }

    fun observeProductCodes(workspaceId: String, productId: String): Flow<List<ProductCodeEntity>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(productId.isNotBlank()) { "Product is required." }
        return operationGate.observe(productCodeDao.observeForProduct(workspaceId, productId))
    }

    suspend fun getPriceHistory(workspaceId: String, productId: String, limit: Int = DEFAULT_HISTORY_LIMIT): List<PriceHistoryRecord> =
        operationGate.withOperation {
            require(workspaceId.isNotBlank()) { "Workspace is required." }
            require(productId.isNotBlank()) { "Product is required." }
            require(limit in 1..MAX_HISTORY_LIMIT) { "Price history limit is out of range." }
            require(productDao.getProduct(workspaceId, productId) != null) {
                "Product does not belong to this workspace."
            }
            productDao.priceHistory(workspaceId, productId, limit)
        }

    suspend fun addProductCode(workspaceId: String, productId: String, rawValue: String, rawFormat: String): ProductCodeEntity =
        operationGate.withOperation {
            database.withWriterTransaction {
                require(workspaceId.isNotBlank()) { "Workspace is required." }
                require(productId.isNotBlank()) { "Product is required." }
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot add product identifiers." }
                val product = productDao.getProduct(workspaceId, productId)
                    ?: throw IllegalArgumentException("Product does not belong to this workspace.")
                require(!product.isArchived) { "Restore this product before adding identifiers." }
                val timestamp = now()
                val code = ProductCodeEntity(
                    id = UUID.randomUUID().toString(), workspaceId = workspaceId, productId = productId,
                    value = ProductCodePolicy.normalizeValue(rawValue),
                    format = ProductCodePolicy.normalizeFormat(rawFormat), createdAt = timestamp
                )
                productCodeDao.addToProduct(code)
                code
            }
        }

    suspend fun removeProductCode(workspaceId: String, productId: String, codeId: String): Boolean =
        operationGate.withOperation {
            database.withWriterTransaction {
                require(workspaceId.isNotBlank()) { "Workspace is required." }
                require(productId.isNotBlank() && codeId.isNotBlank()) { "Product and code are required." }
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot remove product identifiers." }
                require(productDao.getProduct(workspaceId, productId) != null) {
                    "Product does not belong to this workspace."
                }
                require(productCodeDao.findById(workspaceId, productId, codeId) != null) {
                    "This identifier does not belong to the selected product."
                }
                productCodeDao.delete(workspaceId, productId, codeId) == 1
            }
        }

    private fun normalizeUnit(rawUnit: String): String {
        val unit = rawUnit.trim().ifEmpty { "unité" }
        require(unit.length <= MAX_UNIT_LENGTH) { "Product unit is too long." }
        return unit
    }

    private companion object {
        const val DEFAULT_PAGE_SIZE = 200
        const val MAX_PAGE_SIZE = 500
        const val CATALOGUE_PAGE_SIZE = 50
        const val CATALOGUE_PREFETCH_DISTANCE = 15
        const val CATALOGUE_MAX_IN_MEMORY_ITEMS = 200
        const val MAX_QUERY_LENGTH = 100
        const val MAX_UNIT_LENGTH = 30
        const val DEFAULT_HISTORY_LIMIT = 100
        const val MAX_HISTORY_LIMIT = 200
    }
}
