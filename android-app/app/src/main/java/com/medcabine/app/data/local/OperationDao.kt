package com.medcabine.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medcabine.app.data.local.TransferEntity
import kotlinx.coroutines.flow.Flow

data class PaymentAllocationDetailRow(
    val purchaseOperationId: String,
    val purchaseAmountMinor: Long,
    val allocatedAmountMinor: Long,
    val occurredAt: Long,
    val supplierName: String?,
    val note: String?,
    val purchaseIsVoided: Boolean
)

data class SaleHistoryRow(
    val id: String,
    val workspaceId: String,
    val amountMinor: Long,
    val occurredAt: Long,
    val createdAt: Long,
    val note: String?,
    val isVoided: Boolean,
    val customerName: String?
)

data class PurchaseLineDetailRow(
    val id: String,
    val productId: String,
    val productName: String,
    val unit: String,
    val quantityMilli: Long,
    val unitPriceMinor: Long,
    val lineTotalMinor: Long
)

data class SaleLineDetailRow(
    val id: String,
    val productId: String,
    val productName: String,
    val unit: String,
    val quantityMilli: Long,
    val unitPriceMinor: Long,
    val lineTotalMinor: Long
)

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
        SELECT op.id AS id, op.workspaceId AS workspaceId, op.operationType AS operationType,
               op.amountMinor AS amountMinor, op.occurredAt AS occurredAt, op.createdAt AS createdAt,
               op.note AS note, op.isVoided AS isVoided, op.supplierName AS supplierName,
               wt.id AS transferId,
               CASE WHEN wt.id IS NULL THEN NULL
                    WHEN wt.sourceOperationId = op.id THEN 'OUTGOING' ELSE 'INCOMING' END AS transferDirection,
               counterparty.name AS counterpartyWorkspaceName
        FROM operations op
        LEFT JOIN workspace_transfers wt
          ON wt.sourceOperationId = op.id OR wt.destinationOperationId = op.id
        LEFT JOIN workspaces counterparty
          ON counterparty.id = CASE
              WHEN wt.sourceWorkspaceId = op.workspaceId THEN wt.destinationWorkspaceId
              ELSE wt.sourceWorkspaceId END
        WHERE op.workspaceId = :workspaceId
          AND op.isVoided = 0
          AND (:operationType IS NULL OR op.operationType = :operationType)
          AND (:fromInclusive IS NULL OR op.occurredAt >= :fromInclusive)
          AND (:toExclusive IS NULL OR op.occurredAt < :toExclusive)
          AND (:search = '' OR
               instr(lower(COALESCE(op.note, '')), lower(:search)) > 0 OR
               instr(lower(COALESCE(op.supplierName, '')), lower(:search)) > 0 OR
               instr(lower(COALESCE(counterparty.name, '')), lower(:search)) > 0)
        ORDER BY
          CASE WHEN :sortOrder = 'DATE_ASC' THEN op.occurredAt END ASC,
          CASE WHEN :sortOrder = 'AMOUNT_ASC' THEN op.amountMinor END ASC,
          CASE WHEN :sortOrder = 'AMOUNT_DESC' THEN op.amountMinor END DESC,
          op.occurredAt DESC, op.createdAt DESC, op.id ASC
        LIMIT :limit OFFSET :offset
    """)
    fun observeHistoryPage(
        workspaceId: String,
        operationType: String?,
        search: String,
        fromInclusive: Long?,
        toExclusive: Long?,
        sortOrder: String,
        limit: Int,
        offset: Int
    ): Flow<List<OperationHistoryRow>>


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


    @Query("""
        SELECT strftime('%Y-%m', op.occurredAt / 1000, 'unixepoch', 'localtime') AS monthKey,
               COALESCE(SUM(CASE WHEN op.operationType = 'PURCHASE' THEN op.amountMinor ELSE 0 END), 0) AS purchaseAmountMinor,
               COALESCE(SUM(CASE WHEN op.operationType = 'EXPENSE' THEN op.amountMinor ELSE 0 END), 0) AS expenseAmountMinor,
               COALESCE(SUM(CASE WHEN op.operationType = 'INCOME' THEN op.amountMinor ELSE 0 END), 0) AS incomeAmountMinor,
               COALESCE(SUM(CASE WHEN op.operationType = 'PAYMENT' THEN op.amountMinor ELSE 0 END), 0) AS paymentAmountMinor,
               COALESCE(SUM(CASE WHEN op.operationType = 'SALE' THEN op.amountMinor ELSE 0 END), 0) AS saleAmountMinor,
               COALESCE(SUM(CASE WHEN wt.sourceWorkspaceId = :workspaceId THEN wt.amountMinor ELSE 0 END), 0) AS outgoingTransferAmountMinor,
               COALESCE(SUM(CASE WHEN wt.destinationWorkspaceId = :workspaceId THEN wt.amountMinor ELSE 0 END), 0) AS incomingTransferAmountMinor
        FROM operations op
        LEFT JOIN workspace_transfers wt
          ON (wt.sourceWorkspaceId = op.workspaceId AND wt.sourceOperationId = op.id)
          OR (wt.destinationWorkspaceId = op.workspaceId AND wt.destinationOperationId = op.id)
        WHERE op.workspaceId = :workspaceId
          AND op.isVoided = 0
          AND op.occurredAt >= :fromInclusive
          AND op.occurredAt < :toExclusive
          AND (
              op.operationType IN ('PURCHASE', 'EXPENSE', 'INCOME', 'PAYMENT', 'SALE')
              OR (op.operationType = 'TRANSFER' AND wt.id IS NOT NULL)
          )
        GROUP BY monthKey
        ORDER BY monthKey ASC
    """)
    fun observeMonthlyFinancialTotals(
        workspaceId: String,
        fromInclusive: Long,
        toExclusive: Long
    ): Flow<List<MonthlyFinancialTotals>>

    @Query("""
        SELECT COALESCE(SUM(balance.remainingMinor), 0)
        FROM (
            SELECT purchase.amountMinor -
                   COALESCE(SUM(CASE WHEN payment.id IS NOT NULL THEN allocation.amountMinor ELSE 0 END), 0)
                   AS remainingMinor
            FROM operations purchase
            LEFT JOIN payment_allocations allocation
              ON allocation.purchaseOperationId = purchase.id
            LEFT JOIN operations payment
              ON payment.id = allocation.paymentOperationId
             AND payment.operationType = 'PAYMENT'
             AND payment.isVoided = 0
             AND payment.workspaceId = purchase.workspaceId
            WHERE purchase.workspaceId = :workspaceId
              AND purchase.operationType = 'PURCHASE'
              AND purchase.isVoided = 0
            GROUP BY purchase.id
        ) balance
        WHERE balance.remainingMinor > 0
    """)
    fun observeOutstandingPurchaseBalance(workspaceId: String): Flow<Long>

    @Query("SELECT * FROM purchase_requests WHERE workspaceId = :workspaceId AND requestId = :requestId LIMIT 1")
    suspend fun getPurchaseRequest(workspaceId: String, requestId: String): PurchaseRequestEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPurchaseRequest(request: PurchaseRequestEntity)

    @Query("SELECT * FROM operations WHERE id = :id AND workspaceId = :workspaceId LIMIT 1")
    suspend fun getById(workspaceId: String, id: String): OperationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(operation: OperationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPurchaseLines(lines: List<PurchaseLineEntity>)

    @Query("""
        SELECT * FROM purchase_lines
        WHERE workspaceId = :workspaceId AND operationId = :operationId
        ORDER BY id ASC
    """)
    suspend fun getPurchaseLines(workspaceId: String, operationId: String): List<PurchaseLineEntity>

    @Query("""
        SELECT line.id AS id, line.productId AS productId, product.name AS productName,
               product.unit AS unit, line.quantityMilli AS quantityMilli,
               line.unitPriceMinor AS unitPriceMinor, line.lineTotalMinor AS lineTotalMinor
        FROM purchase_lines line
        INNER JOIN products product
          ON product.workspaceId = line.workspaceId AND product.id = line.productId
        WHERE line.workspaceId = :workspaceId AND line.operationId = :operationId
        ORDER BY line.id ASC
    """)
    suspend fun getPurchaseLineDetails(
        workspaceId: String,
        operationId: String
    ): List<PurchaseLineDetailRow>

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
        SELECT COUNT(*)
        FROM payment_allocations allocation
        INNER JOIN operations linkedOperation
          ON linkedOperation.workspaceId = allocation.workspaceId
         AND linkedOperation.id = allocation.paymentOperationId
        WHERE allocation.workspaceId = :workspaceId
          AND allocation.purchaseOperationId = :purchaseOperationId
          AND linkedOperation.isVoided = 0
    """)
    suspend fun countActiveAllocationsForPurchase(
        workspaceId: String,
        purchaseOperationId: String
    ): Int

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
        ORDER BY purchase.occurredAt ASC, purchase.createdAt ASC, purchase.id ASC
    """)
    suspend fun getOpenPurchaseBalancesForFifo(workspaceId: String): List<PurchaseBalanceRow>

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
        ORDER BY purchase.occurredAt DESC, purchase.createdAt DESC
        LIMIT :limit OFFSET :offset
    """)
    fun observePurchaseBalances(workspaceId: String, limit: Int, offset: Int): Flow<List<PurchaseBalanceRow>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAllocation(allocation: PaymentAllocationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransfer(transfer: TransferEntity)
    @Query("""
        SELECT op.id AS id, op.workspaceId AS workspaceId, op.amountMinor AS amountMinor,
               op.occurredAt AS occurredAt, op.createdAt AS createdAt, op.note AS note,
               op.isVoided AS isVoided, request.customerName AS customerName
        FROM operations op
        INNER JOIN sale_requests request
          ON request.workspaceId = op.workspaceId AND request.operationId = op.id
        WHERE op.workspaceId = :workspaceId AND op.operationType = 'SALE'
          AND (:search = '' OR
               instr(lower(COALESCE(request.customerName, '')), lower(:search)) > 0 OR
               instr(lower(COALESCE(op.note, '')), lower(:search)) > 0 OR
               EXISTS (
                   SELECT 1 FROM sale_lines line
                   INNER JOIN products product
                     ON product.workspaceId = line.workspaceId AND product.id = line.productId
                   WHERE line.workspaceId = op.workspaceId AND line.operationId = op.id
                     AND (instr(lower(product.name), lower(:search)) > 0
                          OR instr(lower(COALESCE(product.internalCode, '')), lower(:search)) > 0)
               ))
        ORDER BY op.occurredAt DESC, op.createdAt DESC, op.id ASC
        LIMIT :limit
    """)
    fun observeSaleHistory(workspaceId: String, search: String, limit: Int): Flow<List<SaleHistoryRow>>

    @Query("""
        SELECT line.id AS id, line.productId AS productId, product.name AS productName,
               product.unit AS unit, line.quantityMilli AS quantityMilli,
               line.unitPriceMinor AS unitPriceMinor, line.lineTotalMinor AS lineTotalMinor
        FROM sale_lines line
        INNER JOIN products product
          ON product.workspaceId = line.workspaceId AND product.id = line.productId
        WHERE line.workspaceId = :workspaceId AND line.operationId = :operationId
        ORDER BY line.id ASC
    """)
    fun observeSaleLines(workspaceId: String, operationId: String): Flow<List<SaleLineDetailRow>>

    @Query("""
        SELECT * FROM sale_lines
        WHERE workspaceId = :workspaceId AND operationId = :operationId
        ORDER BY id ASC
    """)
    suspend fun getSaleLines(workspaceId: String, operationId: String): List<SaleLineEntity>


    @Query("""
        SELECT line.id AS id, line.productId AS productId, product.name AS productName,
               product.unit AS unit, line.quantityMilli AS quantityMilli,
               line.unitPriceMinor AS unitPriceMinor, line.lineTotalMinor AS lineTotalMinor
        FROM sale_lines line
        INNER JOIN products product
          ON product.workspaceId = line.workspaceId AND product.id = line.productId
        WHERE line.workspaceId = :workspaceId AND line.operationId = :operationId
        ORDER BY line.id ASC
    """)
    suspend fun getSaleLineDetails(
        workspaceId: String,
        operationId: String
    ): List<SaleLineDetailRow>

    @Query("SELECT * FROM sale_requests WHERE workspaceId = :workspaceId AND requestId = :requestId LIMIT 1")
    suspend fun getSaleRequest(workspaceId: String, requestId: String): SaleRequestEntity?

    @Query("SELECT * FROM sale_requests WHERE workspaceId = :workspaceId AND operationId = :operationId LIMIT 1")
    suspend fun getSaleRequestByOperation(workspaceId: String, operationId: String): SaleRequestEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSaleRequest(request: SaleRequestEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSaleLines(lines: List<SaleLineEntity>)

    @Query("SELECT * FROM sale_drafts WHERE workspaceId = :workspaceId LIMIT 1")
    suspend fun getSaleDraft(workspaceId: String): SaleDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSaleDraft(draft: SaleDraftEntity)

    @Query("DELETE FROM sale_drafts WHERE workspaceId = :workspaceId")
    suspend fun deleteSaleDraft(workspaceId: String)

    @Query("UPDATE operations SET isVoided = :isVoided WHERE workspaceId = :workspaceId AND id = :operationId")
    suspend fun setVoided(workspaceId: String, operationId: String, isVoided: Boolean)

    @Query("""
        SELECT * FROM workspace_transfers
        WHERE (sourceWorkspaceId = :workspaceId AND sourceOperationId = :operationId)
           OR (destinationWorkspaceId = :workspaceId AND destinationOperationId = :operationId)
        LIMIT 1
    """)
    suspend fun getTransferForOperation(workspaceId: String, operationId: String): TransferEntity?

    @Query("""
        SELECT * FROM payment_allocations
        WHERE workspaceId = :workspaceId AND paymentOperationId = :operationId
        LIMIT 1
    """)
    suspend fun getPaymentAllocationForOperation(workspaceId: String, operationId: String): PaymentAllocationEntity?

    @Query("""
        SELECT * FROM payment_allocations
        WHERE workspaceId = :workspaceId AND paymentOperationId = :operationId
        ORDER BY purchaseOperationId ASC
    """)
    suspend fun getPaymentAllocationsForOperation(
        workspaceId: String,
        operationId: String
    ): List<PaymentAllocationEntity>

    @Query("""
        UPDATE payment_allocations
        SET amountMinor = :amountMinor
        WHERE workspaceId = :workspaceId
          AND paymentOperationId = :operationId
          AND id = :allocationId
    """)
    suspend fun updateAllocationAmount(
        workspaceId: String,
        operationId: String,
        allocationId: String,
        amountMinor: Long
    ): Int

    @Query("""
        SELECT purchase.id AS purchaseOperationId,
               purchase.amountMinor AS purchaseAmountMinor,
               allocation.amountMinor AS allocatedAmountMinor,
               purchase.occurredAt AS occurredAt,
               purchase.supplierName AS supplierName,
               purchase.note AS note,
               purchase.isVoided AS purchaseIsVoided
        FROM payment_allocations allocation
        INNER JOIN operations payment
          ON payment.workspaceId = allocation.workspaceId
         AND payment.id = allocation.paymentOperationId
         AND payment.operationType = 'PAYMENT'
        INNER JOIN operations purchase
          ON purchase.workspaceId = allocation.workspaceId
         AND purchase.id = allocation.purchaseOperationId
         AND purchase.operationType = 'PURCHASE'
        WHERE allocation.workspaceId = :workspaceId
          AND allocation.paymentOperationId = :operationId
        ORDER BY purchase.occurredAt ASC, purchase.createdAt ASC, purchase.id ASC
    """)
    suspend fun getPaymentAllocationDetails(
        workspaceId: String,
        operationId: String
    ): List<PaymentAllocationDetailRow>

    @Query("""
        SELECT COUNT(*) FROM payment_allocations
        WHERE workspaceId = :workspaceId AND paymentOperationId = :operationId
    """)
    suspend fun countPaymentAllocationsForOperation(workspaceId: String, operationId: String): Int

    @Query("""
        DELETE FROM payment_allocations
        WHERE workspaceId = :workspaceId AND paymentOperationId = :operationId
    """)
    suspend fun deletePaymentAllocationsForOperation(workspaceId: String, operationId: String): Int
}