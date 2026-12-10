package com.medcabine.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medcabine.app.data.local.TransferEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OperationDao {
    @Query("""
        SELECT * FROM operations
        WHERE workspaceId = :workspaceId AND isVoided = 0
        ORDER BY occurredAt DESC, createdAt DESC
        LIMIT :limit OFFSET :offset
    """)
    fun observePage(workspaceId: String, limit: Int, offset: Int): Flow<List<OperationEntity>>

    @Query("""
        SELECT COALESCE(SUM(amountMinor), 0) FROM operations
        WHERE workspaceId = :workspaceId AND operationType = :operationType
          AND isVoided = 0 AND occurredAt >= :fromInclusive AND occurredAt < :toExclusive
    """)
    fun observeTotal(
        workspaceId: String,
        operationType: String,
        fromInclusive: Long,
        toExclusive: Long
    ): Flow<Long>

    @Query("SELECT * FROM operations WHERE id = :id AND workspaceId = :workspaceId LIMIT 1")
    suspend fun getById(workspaceId: String, id: String): OperationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(operation: OperationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPurchaseLines(lines: List<PurchaseLineEntity>)

    @Query("""
        SELECT COALESCE(SUM(pa.amountMinor), 0)
        FROM payment_allocations pa
        INNER JOIN operations payment ON payment.id = pa.paymentOperationId
        INNER JOIN operations purchase ON purchase.id = pa.purchaseOperationId
        WHERE pa.purchaseOperationId = :purchaseOperationId
          AND payment.operationType = 'PAYMENT' AND payment.isVoided = 0
          AND purchase.operationType = 'PURCHASE' AND purchase.isVoided = 0
          AND payment.workspaceId = purchase.workspaceId
    """)
    suspend fun allocatedAmount(purchaseOperationId: String): Long

    @Query("""
        SELECT purchase.id AS purchaseOperationId,
               purchase.amountMinor AS purchaseAmountMinor,
               COALESCE(SUM(CASE WHEN payment.id IS NOT NULL THEN pa.amountMinor ELSE 0 END), 0) AS paidAmountMinor,
               purchase.occurredAt AS occurredAt,
               purchase.supplierName AS supplierName,
               purchase.note AS note
        FROM operations purchase
        LEFT JOIN payment_allocations pa ON pa.purchaseOperationId = purchase.id
        LEFT JOIN operations payment ON payment.id = pa.paymentOperationId
          AND payment.operationType = 'PAYMENT' AND payment.isVoided = 0
          AND payment.workspaceId = purchase.workspaceId
        WHERE purchase.workspaceId = :workspaceId
          AND purchase.operationType = 'PURCHASE' AND purchase.isVoided = 0
        GROUP BY purchase.id
        HAVING purchase.amountMinor > COALESCE(
          SUM(CASE WHEN payment.id IS NOT NULL THEN pa.amountMinor ELSE 0 END), 0
        )
        ORDER BY purchase.occurredAt DESC, purchase.createdAt DESC
        LIMIT :limit OFFSET :offset
    """)
    fun observeOpenPurchaseBalances(
        workspaceId: String,
        limit: Int,
        offset: Int
    ): Flow<List<PurchaseBalanceRow>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAllocation(allocation: PaymentAllocationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransfer(transfer: TransferEntity)
}
