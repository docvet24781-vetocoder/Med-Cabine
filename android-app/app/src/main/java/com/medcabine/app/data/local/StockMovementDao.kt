package com.medcabine.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class StockBalanceRow(
    val productId: String,
    val productName: String,
    val unit: String,
    val quantityMilli: Long
)

@Dao
interface StockMovementDao {
    @Query("""
        SELECT COALESCE(SUM(quantityDeltaMilli), 0)
        FROM stock_movements
        WHERE workspaceId = :workspaceId AND productId = :productId
    """)
    suspend fun getBalance(workspaceId: String, productId: String): Long

    @Query("""
        SELECT p.id AS productId, p.name AS productName, p.unit AS unit,
               COALESCE(SUM(sm.quantityDeltaMilli), 0) AS quantityMilli
        FROM products p
        LEFT JOIN stock_movements sm
          ON sm.workspaceId = p.workspaceId AND sm.productId = p.id
        WHERE p.workspaceId = :workspaceId
          AND p.isArchived = 0
          AND (:query = '' OR instr(lower(p.name), lower(:query)) > 0
               OR instr(lower(COALESCE(p.internalCode, '')), lower(:query)) > 0)
        GROUP BY p.workspaceId, p.id, p.name, p.unit
        ORDER BY p.name COLLATE NOCASE ASC, p.id ASC
    """)
    fun observeBalances(workspaceId: String, query: String): Flow<List<StockBalanceRow>>

    @Query("""
        SELECT * FROM stock_movements
        WHERE workspaceId = :workspaceId AND productId = :productId
        ORDER BY occurredAt DESC, createdAt DESC, id DESC
        LIMIT :limit
    """)
    fun observeProductMovements(
        workspaceId: String,
        productId: String,
        limit: Int
    ): Flow<List<StockMovementEntity>>

    @Query("""
        SELECT * FROM stock_movements
        WHERE workspaceId = :workspaceId AND idempotencyKey = :idempotencyKey
        LIMIT 1
    """)
    suspend fun getByIdempotencyKey(workspaceId: String, idempotencyKey: String): StockMovementEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(movements: List<StockMovementEntity>)
    @Query("""
        SELECT * FROM stock_movements
        WHERE workspaceId = :workspaceId AND sourceOperationId = :operationId
        ORDER BY id ASC
    """)
    suspend fun getBySourceOperation(workspaceId: String, operationId: String): List<StockMovementEntity>

    @Query("DELETE FROM stock_movements WHERE workspaceId = :workspaceId AND sourceOperationId = :operationId")
    suspend fun deleteBySourceOperation(workspaceId: String, operationId: String)

    @Query("""
        SELECT * FROM stock_movements
        WHERE workspaceId = :workspaceId AND reversalOfMovementId = :movementId
        LIMIT 1
    """)
    suspend fun getByReversalOfMovement(workspaceId: String, movementId: String): StockMovementEntity?

}