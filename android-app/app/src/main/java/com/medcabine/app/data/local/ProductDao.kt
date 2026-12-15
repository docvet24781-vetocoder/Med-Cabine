package com.medcabine.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.paging.PagingSource
import kotlinx.coroutines.flow.Flow

@Dao
abstract class ProductDao {
    @Query("""
        SELECT p.* FROM products AS p
        WHERE p.workspaceId = :workspaceId
          AND (:includeArchived = 1 OR p.isArchived = 0)
          AND (
            :query = ''
            OR instr(lower(p.name), lower(:query)) > 0
            OR instr(lower(COALESCE(p.internalCode, '')), lower(:query)) > 0
            OR EXISTS (
                SELECT 1 FROM product_codes AS pc
                WHERE pc.workspaceId = p.workspaceId
                  AND pc.productId = p.id
                  AND instr(lower(pc.value), lower(:query)) > 0
            )
          )
        ORDER BY p.isArchived ASC, p.name COLLATE NOCASE ASC, p.id ASC
        LIMIT :limit
    """)
    abstract fun observeCatalogue(
        workspaceId: String,
        query: String,
        includeArchived: Boolean,
        limit: Int = 200
    ): Flow<List<ProductEntity>>

    @Query("""
        SELECT p.* FROM products AS p
        WHERE p.workspaceId = :workspaceId
          AND (:includeArchived = 1 OR p.isArchived = 0)
          AND (
            :query = ''
            OR instr(lower(p.name), lower(:query)) > 0
            OR instr(lower(COALESCE(p.internalCode, '')), lower(:query)) > 0
            OR EXISTS (
                SELECT 1 FROM product_codes AS pc
                WHERE pc.workspaceId = p.workspaceId
                  AND pc.productId = p.id
                  AND instr(lower(pc.value), lower(:query)) > 0
            )
          )
        ORDER BY p.isArchived ASC, p.name COLLATE NOCASE ASC, p.id ASC
    """)
    abstract fun pagingCatalogue(workspaceId: String, query: String, includeArchived: Boolean): PagingSource<Int, ProductEntity>

    @Query("SELECT COUNT(*) FROM products WHERE workspaceId = :workspaceId")
    abstract suspend fun countWorkspaceProducts(workspaceId: String): Int

    @Query("SELECT COUNT(*) FROM products WHERE workspaceId = :workspaceId")
    abstract fun observeWorkspaceProductCount(workspaceId: String): Flow<Int>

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
    abstract suspend fun insertProducts(products: List<ProductEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertPriceHistory(history: PriceHistoryEntity)

    @Query("""
        UPDATE products
        SET name = :name,
            unit = :unit,
            updatedAt = :updatedAt
        WHERE workspaceId = :workspaceId
          AND id = :productId
          AND isArchived = 0
    """)
    abstract suspend fun updateProductDetails(
        workspaceId: String,
        productId: String,
        name: String,
        unit: String,
        updatedAt: Long
    ): Int

    @Query("""
        UPDATE products
        SET isArchived = :archived,
            updatedAt = :updatedAt
        WHERE workspaceId = :workspaceId AND id = :productId
    """)
    abstract suspend fun setArchived(
        workspaceId: String,
        productId: String,
        archived: Boolean,
        updatedAt: Long
    ): Int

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
        getProduct(history.workspaceId, history.productId)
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
        ORDER BY purchaseAt DESC, recordedAt DESC, id DESC
        LIMIT :limit
    """)
    abstract suspend fun priceHistory(
        workspaceId: String,
        productId: String,
        limit: Int = 100
    ): List<PriceHistoryEntity>
}
