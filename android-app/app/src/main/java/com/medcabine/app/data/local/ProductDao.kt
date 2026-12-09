package com.medcabine.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
abstract class ProductDao {
    @Query("""
        SELECT * FROM products
        WHERE workspaceId = :workspaceId AND isArchived = 0
        ORDER BY name COLLATE NOCASE ASC
    """)
    abstract fun observeProducts(workspaceId: String): Flow<List<ProductEntity>>

    @Query("""
        SELECT * FROM products
        WHERE workspaceId = :workspaceId AND isArchived = 0
          AND name LIKE '%' || :query || '%'
        ORDER BY name COLLATE NOCASE ASC
        LIMIT :limit
    """)
    abstract suspend fun searchProducts(
        workspaceId: String,
        query: String,
        limit: Int = 50
    ): List<ProductEntity>

    @Query("SELECT * FROM products WHERE id = :productId AND workspaceId = :workspaceId LIMIT 1")
    abstract suspend fun getProduct(workspaceId: String, productId: String): ProductEntity?

    @Query("""
        SELECT * FROM products
        WHERE workspaceId = :workspaceId AND isArchived = 0
          AND lower(name) = lower(:name)
        ORDER BY name COLLATE NOCASE ASC
        LIMIT 10
    """)
    abstract suspend fun findExactNameMatches(workspaceId: String, name: String): List<ProductEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertProduct(product: ProductEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertPriceHistory(history: PriceHistoryEntity)

    @Query("""
        UPDATE products
        SET latestPurchasePriceMinor = :priceMinor,
            latestPurchaseAt = :purchaseAt,
            updatedAt = :recordedAt
        WHERE id = :productId AND workspaceId = :workspaceId
          AND (latestPurchaseAt IS NULL OR latestPurchaseAt <= :purchaseAt)
    """)
    abstract suspend fun updateLatestPrice(
        workspaceId: String,
        productId: String,
        priceMinor: Long,
        purchaseAt: Long,
        recordedAt: Long
    ): Int

    @Transaction
    open suspend fun recordPurchasePrice(history: PriceHistoryEntity) {
        require(history.priceMinor >= 0) { "Purchase price cannot be negative." }
        val product = getProduct(history.workspaceId, history.productId)
            ?: throw IllegalArgumentException("Product does not belong to this workspace.")
        insertPriceHistory(history)
        updateLatestPrice(
            workspaceId = history.workspaceId,
            productId = history.productId,
            priceMinor = history.priceMinor,
            purchaseAt = history.purchaseAt,
            recordedAt = history.recordedAt
        )
    }

    @Query("""
        SELECT * FROM price_history
        WHERE workspaceId = :workspaceId AND productId = :productId
        ORDER BY purchaseAt DESC, recordedAt DESC
        LIMIT :limit
    """)
    abstract suspend fun priceHistory(
        workspaceId: String,
        productId: String,
        limit: Int = 100
    ): List<PriceHistoryEntity>
}
