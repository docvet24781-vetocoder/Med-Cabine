package com.medcabine.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
abstract class ProductCodeDao {
    @Query("""
        SELECT * FROM product_codes
        WHERE workspaceId = :workspaceId AND value = :value
        LIMIT 1
    """)
    abstract suspend fun findByValue(workspaceId: String, value: String): ProductCodeEntity?

    @Query("""
        SELECT * FROM product_codes
        WHERE workspaceId = :workspaceId AND productId = :productId
        ORDER BY createdAt ASC
    """)
    abstract fun observeForProduct(workspaceId: String, productId: String): Flow<List<ProductCodeEntity>>

    @Query("SELECT * FROM products WHERE id = :productId AND workspaceId = :workspaceId AND isArchived = 0 LIMIT 1")
    abstract suspend fun findProduct(workspaceId: String, productId: String): ProductEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insert(code: ProductCodeEntity)

    @Query("""
        SELECT * FROM product_codes
        WHERE workspaceId = :workspaceId AND productId = :productId AND id = :codeId
        LIMIT 1
    """)
    abstract suspend fun findById(workspaceId: String, productId: String, codeId: String): ProductCodeEntity?

    @Query("""
        SELECT * FROM product_codes
        WHERE workspaceId = :workspaceId AND id = :codeId
        LIMIT 1
    """)
    abstract suspend fun findById(workspaceId: String, codeId: String): ProductCodeEntity?

    @Query("""
        DELETE FROM product_codes
        WHERE id = :codeId AND workspaceId = :workspaceId AND productId = :productId
    """)
    abstract suspend fun delete(workspaceId: String, productId: String, codeId: String): Int

    @Transaction
    open suspend fun deleteById(workspaceId: String, codeId: String): Int {
        val existing = findById(workspaceId, codeId) ?: return 0
        return delete(workspaceId, existing.productId, codeId)
    }

    @Transaction
    open suspend fun addToProduct(code: ProductCodeEntity) {
        require(code.value.isNotBlank()) { "Product code cannot be blank." }
        require(code.format.isNotBlank()) { "Product code format is required." }
        require(findProduct(code.workspaceId, code.productId) != null) {
            "Product does not belong to this workspace."
        }
        val existing = findByValue(code.workspaceId, code.value)
        require(existing == null) {
            if (existing?.productId == code.productId) {
                "This code is already assigned to this product."
            } else {
                "This code is already assigned to another product in this workspace."
            }
        }
        insert(code)
    }
}
