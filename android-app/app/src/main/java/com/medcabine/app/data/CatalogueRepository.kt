package com.medcabine.app.data

import androidx.room.withTransaction
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductCodeEntity
import com.medcabine.app.data.local.ProductCodeDao
import com.medcabine.app.data.local.ProductDao
import com.medcabine.app.data.local.ProductEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

data class ProductCodeLookup(val code: ProductCodeEntity, val product: ProductEntity)

data class ProductCodeInput(val value: String, val format: String)

class CatalogueRepository(
    private val database: MedCabineDatabase,
    private val productDao: ProductDao,
    private val productCodeDao: ProductCodeDao,
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeProducts(workspaceId: String): Flow<List<ProductEntity>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        return productDao.observeProducts(workspaceId)
    }

    suspend fun findByCode(workspaceId: String, rawCode: String): ProductCodeLookup? {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        val code = productCodeDao.findByValue(workspaceId, ProductCodePolicy.normalizeValue(rawCode))
            ?: return null
        val product = productDao.getProduct(workspaceId, code.productId)
            ?: error("The product linked to this code could not be found.")
        return ProductCodeLookup(code, product)
    }

    suspend fun createProduct(
        workspaceId: String,
        rawName: String,
        rawUnit: String,
        scannedCode: ProductCodeInput? = null
    ): ProductEntity = database.withTransaction {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        val name = ProductNamePolicy.normalize(rawName)
        val unit = rawUnit.trim().ifEmpty { "unité" }
        require(unit.length <= 30) { "Product unit is too long." }
        val timestamp = now()
        val product = ProductEntity(
            id = UUID.randomUUID().toString(),
            workspaceId = workspaceId,
            name = name,
            internalCode = null,
            unit = unit,
            latestPurchasePriceMinor = null,
            latestPurchaseAt = null,
            createdAt = timestamp,
            updatedAt = timestamp
        )
        productDao.insertProduct(product)
        scannedCode?.let { scanned ->
            productCodeDao.addToProduct(
                ProductCodeEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspaceId,
                    productId = product.id,
                    value = ProductCodePolicy.normalizeValue(scanned.value),
                    format = ProductCodePolicy.normalizeFormat(scanned.format),
                    createdAt = timestamp
                )
            )
        }
        product
    }
}
