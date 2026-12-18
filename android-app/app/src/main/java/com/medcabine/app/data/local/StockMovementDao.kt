package com.medcabine.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface StockMovementDao {
    @Query("""
        SELECT COALESCE(SUM(quantityDeltaMilli), 0)
        FROM stock_movements
        WHERE workspaceId = :workspaceId AND productId = :productId
    """)
    suspend fun getBalance(workspaceId: String, productId: String): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(movements: List<StockMovementEntity>)
}
