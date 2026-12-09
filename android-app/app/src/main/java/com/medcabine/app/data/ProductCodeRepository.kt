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
        val value = normalizeValue(rawValue)
        return dao.findByValue(workspaceId, value)
    }

    fun observeCodes(workspaceId: String, productId: String): Flow<List<ProductCodeEntity>> =
        dao.observeForProduct(workspaceId, productId)

    suspend fun addCode(
        workspaceId: String,
        productId: String,
        rawValue: String,
        format: String
    ): ProductCodeEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(productId.isNotBlank()) { "Product is required." }
        val value = normalizeValue(rawValue)
        val normalizedFormat = format.trim().uppercase()
        require(normalizedFormat in SUPPORTED_FORMATS) { "Unsupported product code format." }
        return ProductCodeEntity(
            id = UUID.randomUUID().toString(),
            workspaceId = workspaceId,
            productId = productId,
            value = value,
            format = normalizedFormat,
            createdAt = now()
        ).also { dao.addToProduct(it) }
    }

    suspend fun removeCode(workspaceId: String, codeId: String): Boolean {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(codeId.isNotBlank()) { "Code ID is required." }
        return dao.delete(workspaceId, codeId) == 1
    }

    private fun normalizeValue(rawValue: String): String {
        val value = rawValue.trim()
        require(value.isNotEmpty()) { "Product code cannot be blank." }
        require(value.length <= MAX_CODE_LENGTH) { "Product code is too long." }
        return value
    }

    companion object {
        const val MAX_CODE_LENGTH = 2048
        val SUPPORTED_FORMATS = setOf(
            "EAN_8", "EAN_13", "UPC_A", "UPC_E", "CODE_128",
            "CODE_39", "ITF", "CODABAR", "QR_CODE", "DATA_MATRIX", "PDF_417", "AZTEC", "UNKNOWN"
        )
    }
}
