package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductDao
import com.medcabine.app.data.local.StockBalanceRow
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.StockMovementDao
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Inventory reads and adjustments use the immutable stock movement ledger.
 * Product rows never carry a separately mutable stock counter.
 */
class InventoryRepository(
    private val database: MedCabineDatabase,
    private val productDao: ProductDao,
    private val stockMovementDao: StockMovementDao,
    private val operationGate: DatabaseOperationGate = DatabaseOperationGate(1L),
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeBalances(workspaceId: String, query: String = ""): Flow<List<StockBalanceRow>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(query.length <= MAX_QUERY_LENGTH) { "Stock search is too long." }
        return operationGate.observe(stockMovementDao.observeBalances(workspaceId, query.trim()))
    }

    fun observeMovements(
        workspaceId: String,
        productId: String,
        limit: Int = DEFAULT_MOVEMENT_HISTORY_LIMIT
    ): Flow<List<StockMovementEntity>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(productId.isNotBlank()) { "Product is required." }
        require(limit in 1..MAX_MOVEMENT_HISTORY_LIMIT) { "Movement history limit is out of range." }
        return operationGate.observe(stockMovementDao.observeProductMovements(workspaceId, productId, limit))
    }

    /**
     * Posts an audited manual correction. Positive deltas add stock; negative deltas
     * remove stock. The movement, resulting balance and idempotency check are serialized
     * in the same writer transaction.
     */
    suspend fun adjustStock(
        workspaceId: String,
        productId: String,
        quantityDeltaMilli: Long,
        reason: String,
        requestId: String = UUID.randomUUID().toString()
    ): StockMovementEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(productId.isNotBlank()) { "Product is required." }
        require(quantityDeltaMilli != 0L) { "Adjustment quantity cannot be zero." }
        require(reason.isNotBlank() && reason.trim().length <= MAX_REASON_LENGTH) {
            "An adjustment reason is required and must not exceed 2,000 characters."
        }
        require(requestId.isNotBlank() && requestId.length <= MAX_REQUEST_ID_LENGTH) {
            "Adjustment request ID is invalid."
        }

        val cleanReason = reason.trim()
        val idempotencyKey = "stock-adjustment:$requestId"
        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot adjust stock." }
                val previousRequest = stockMovementDao.getByIdempotencyKey(workspaceId, idempotencyKey)
                if (previousRequest != null) {
                    require(
                        previousRequest.productId == productId &&
                            previousRequest.quantityDeltaMilli == quantityDeltaMilli &&
                            previousRequest.note == cleanReason
                    ) { "This adjustment request ID was already used with different data." }
                    return@withWriterTransaction previousRequest
                }

                val product = productDao.getProduct(workspaceId, productId)
                    ?: throw IllegalArgumentException("Product does not belong to this workspace.")
                require(!product.isArchived) { "Archived products cannot be adjusted." }

                val before = stockMovementDao.getBalance(workspaceId, productId)
                val after = Math.addExact(before, quantityDeltaMilli)
                require(after >= 0L) { "Adjustment would make stock negative." }

                val timestamp = now()
                val movement = StockMovementEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspaceId,
                    productId = productId,
                    quantityDeltaMilli = quantityDeltaMilli,
                    quantityBeforeMilli = before,
                    quantityAfterMilli = after,
                    movementType = if (quantityDeltaMilli > 0L) "ADJUSTMENT_IN" else "ADJUSTMENT_OUT",
                    sourceOperationId = null,
                    sourceLineId = null,
                    reversalOfMovementId = null,
                    idempotencyKey = idempotencyKey,
                    occurredAt = timestamp,
                    createdAt = timestamp,
                    note = cleanReason
                )
                stockMovementDao.insertAll(listOf(movement))
                movement
            }
        }
    }

    private companion object {
        const val MAX_QUERY_LENGTH = 100
        const val MAX_REASON_LENGTH = 2_000
        const val MAX_REQUEST_ID_LENGTH = 120
        const val DEFAULT_MOVEMENT_HISTORY_LIMIT = 50
        const val MAX_MOVEMENT_HISTORY_LIMIT = 100
    }
}
