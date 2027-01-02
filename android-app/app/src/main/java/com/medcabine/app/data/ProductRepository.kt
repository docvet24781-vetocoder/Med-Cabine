package com.medcabine.app.data

import com.medcabine.app.data.local.PriceHistoryEntity
import com.medcabine.app.data.local.ProductDao
import com.medcabine.app.data.local.ProductEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class ProductRepository(
    private val productDao: ProductDao,
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeProducts(workspaceId: String): Flow<List<ProductEntity>> =
        productDao.observeProducts(workspaceId)

    suspend fun createProduct(
        workspaceId: String,
        rawName: String,
        rawCode: String? = null,
        unit: String = "unité"
    ): ProductEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        val name = ProductNamePolicy.normalize(rawName)
        val code = ProductNamePolicy.normalizeCode(rawCode)
        val unitValue = unit.trim().ifEmpty { "unité" }
        val timestamp = now()
        return ProductEntity(
            id = UUID.randomUUID().toString(),
            workspaceId = workspaceId,
            name = name,
            internalCode = code,
            unit = unitValue,
            latestPurchasePriceMinor = null,
            latestPurchaseAt = null,
            createdAt = timestamp,
            updatedAt = timestamp
        ).also { productDao.insertProduct(it) }
    }

    suspend fun recordPurchasePrice(
        workspaceId: String,
        productId: String,
        purchaseOperationId: String,
        priceMinor: Long,
        purchaseAt: Long
    ) {
        require(purchaseOperationId.isNotBlank()) { "Purchase operation ID is required." }
        require(priceMinor >= 0) { "Purchase price cannot be negative." }
        val timestamp = now()
        productDao.recordPurchasePrice(
            PriceHistoryEntity(
                id = UUID.randomUUID().toString(),
                workspaceId = workspaceId,
                productId = productId,
                purchaseOperationId = purchaseOperationId,
                priceMinor = priceMinor,
                purchaseAt = purchaseAt,
                recordedAt = timestamp
            )
        )
    }

    suspend fun findPotentialDuplicates(workspaceId: String, rawName: String): List<ProductEntity> {
        val name = ProductNamePolicy.normalize(rawName)
        return productDao.findExactNameMatches(workspaceId, name)
    }

    suspend fun search(workspaceId: String, query: String): List<ProductEntity> {
        if (query.isBlank()) return emptyList()
        return productDao.searchProducts(workspaceId, query.trim())
    }

    suspend fun priceHistory(workspaceId: String, productId: String) =
        productDao.priceHistory(workspaceId, productId)
}
