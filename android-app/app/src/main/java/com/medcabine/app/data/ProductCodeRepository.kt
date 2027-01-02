package com.medcabine.app.data

import com.medcabine.app.data.local.ProductCodeDao
import com.medcabine.app.data.local.ProductCodeEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class ProductCodeRepository(
    private val dao: ProductCodeDao,
    private val now: () -> Long = System::currentTimeMillis
) {
    suspend fun findProductByCode(workspaceId: String, rawValue: String): ProductCodeEntity? {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        return dao.findByValue(workspaceId, ProductCodePolicy.normalizeValue(rawValue))
    }

    fun observeCodes(workspaceId: String, productId: String): Flow<List<ProductCodeEntity>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(productId.isNotBlank()) { "Product is required." }
        return dao.observeForProduct(workspaceId, productId)
    }

    suspend fun addCode(workspaceId: String, productId: String, rawValue: String, format: String): ProductCodeEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(productId.isNotBlank()) { "Product is required." }
        return ProductCodeEntity(
            id = UUID.randomUUID().toString(),
            workspaceId = workspaceId,
            productId = productId,
            value = ProductCodePolicy.normalizeValue(rawValue),
            format = ProductCodePolicy.normalizeFormat(format),
            createdAt = now()
        ).also { dao.addToProduct(it) }
    }

    suspend fun removeCode(workspaceId: String, codeId: String): Boolean {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(codeId.isNotBlank()) { "Code ID is required." }
        return dao.deleteById(workspaceId, codeId) == 1
    }
}
