package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationDao
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.SaleHistoryRow
import com.medcabine.app.data.local.SaleLineDetailRow
import com.medcabine.app.data.local.SaleLineEntity
import com.medcabine.app.data.local.SaleRequestEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.StockMovementDao
import com.medcabine.app.data.local.ProductDao
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest
import java.util.UUID

data class SaleLineDraft(
    val productId: String,
    val quantityMilli: Long,
    val unitPriceMinor: Long
)

/** A sale commits its financial operation, itemized lines and stock-out ledger atomically. */
class SaleRepository(
    private val database: MedCabineDatabase,
    private val operationDao: OperationDao,
    private val productDao: ProductDao,
    private val stockMovementDao: StockMovementDao,
    private val operationGate: DatabaseOperationGate = DatabaseOperationGate(1L),
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeSales(workspaceId: String, search: String = "", limit: Int = 100): Flow<List<SaleHistoryRow>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(search.length <= 100) { "Sale search is too long." }
        require(limit in 1..200) { "Sale history limit is out of range." }
        return operationGate.observe(operationDao.observeSaleHistory(workspaceId, search.trim(), limit))
    }

    fun observeSaleLines(workspaceId: String, operationId: String): Flow<List<SaleLineDetailRow>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Sale is required." }
        return operationGate.observe(operationDao.observeSaleLines(workspaceId, operationId))
    }

    suspend fun recordSale(
        workspaceId: String,
        lines: List<SaleLineDraft>,
        occurredAt: Long = now(),
        customerName: String? = null,
        note: String? = null,
        requestId: String = UUID.randomUUID().toString()
    ): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(requestId.isNotBlank() && requestId.length <= 120) { "Sale request ID is invalid." }
        require(lines.isNotEmpty()) { "A sale must contain at least one product." }
        require(customerName.isNullOrBlank() || customerName.trim().length <= 120) {
            "Customer name must not exceed 120 characters."
        }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) {
            "Sale note must not exceed 2,000 characters."
        }
        require(lines.map { it.productId }.distinct().size == lines.size) {
            "A product can appear only once in a sale. Combine its quantity instead."
        }
        lines.forEach {
            require(it.productId.isNotBlank()) { "Product is required." }
            require(it.quantityMilli > 0) { "Quantity must be greater than zero." }
            require(it.unitPriceMinor >= 0) { "Sale price cannot be negative." }
        }

        val cleanCustomer = customerName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
        val fingerprint = payloadFingerprint(workspaceId, lines, occurredAt, cleanCustomer, cleanNote)

        return operationGate.withOperation {
            database.withWriterTransaction {
                val existing = operationDao.getSaleRequest(workspaceId, requestId)
                if (existing != null) {
                    require(existing.payloadFingerprint == fingerprint) {
                        "This sale request ID was already used with different sale data."
                    }
                    return@withWriterTransaction operationDao.getById(workspaceId, existing.operationId)
                        ?: error("The saved sale request has no matching operation.")
                }

                val timestamp = now()
                val prepared = lines.map { draft ->
                    val product = productDao.getProduct(workspaceId, draft.productId)
                        ?: throw IllegalArgumentException("A selected product does not belong to this workspace.")
                    require(!product.isArchived) { "Archived products cannot be sold." }
                    val lineTotal = PurchaseMath.calculateLineTotal(draft.quantityMilli, draft.unitPriceMinor)
                    SaleLineEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspaceId,
                        operationId = "",
                        productId = product.id,
                        quantityMilli = draft.quantityMilli,
                        unitPriceMinor = draft.unitPriceMinor,
                        lineTotalMinor = lineTotal
                    )
                }
                val total = prepared.fold(0L) { sum, line -> Math.addExact(sum, line.lineTotalMinor) }
                val operationId = UUID.randomUUID().toString()
                val operation = OperationEntity(
                    id = operationId,
                    workspaceId = workspaceId,
                    operationType = OperationType.SALE.name,
                    amountMinor = total,
                    occurredAt = occurredAt,
                    createdAt = timestamp,
                    note = cleanNote
                )
                operationDao.insert(operation)
                operationDao.insertSaleLines(prepared.map { it.copy(operationId = operationId) })

                val movements = prepared.map { line ->
                    val before = stockMovementDao.getBalance(workspaceId, line.productId)
                    require(before >= line.quantityMilli) {
                        "Insufficient stock for product " + line.productId +
                            ". Available: " + before + "; requested: " + line.quantityMilli + "."
                    }
                    val after = Math.subtractExact(before, line.quantityMilli)
                    StockMovementEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspaceId,
                        productId = line.productId,
                        quantityDeltaMilli = Math.negateExact(line.quantityMilli),
                        quantityBeforeMilli = before,
                        quantityAfterMilli = after,
                        movementType = "SALE",
                        sourceOperationId = operationId,
                        sourceLineId = line.id,
                        reversalOfMovementId = null,
                        idempotencyKey = "sale-request:" + requestId + ":" + line.productId,
                        occurredAt = occurredAt,
                        createdAt = timestamp,
                        note = "Sale stock issue"
                    )
                }
                stockMovementDao.insertAll(movements)
                operationDao.insertSaleRequest(
                    SaleRequestEntity(workspaceId, requestId, operationId, fingerprint, cleanCustomer)
                )
                operation
            }
        }
    }

    /** Keeps the original sale and posts compensating stock movements for auditability. */
    suspend fun cancelSale(workspaceId: String, operationId: String): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Sale is required." }
        return operationGate.withOperation {
            database.withWriterTransaction {
                val sale = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Sale was not found in this workspace.")
                require(sale.operationType == OperationType.SALE.name) { "Only sales can be cancelled here." }
                if (sale.isVoided) return@withWriterTransaction sale

                val originals = stockMovementDao.getBySourceOperation(workspaceId, operationId)
                require(originals.isNotEmpty() && originals.all {
                    it.movementType == "SALE" && it.quantityDeltaMilli < 0L
                }) { "Sale stock ledger is incomplete; cancellation is blocked." }

                val timestamp = now()
                val reversals = originals.map { original ->
                    require(stockMovementDao.getByReversalOfMovement(workspaceId, original.id) == null) {
                        "A stock reversal already exists for this sale line."
                    }
                    val before = stockMovementDao.getBalance(workspaceId, original.productId)
                    val delta = Math.negateExact(original.quantityDeltaMilli)
                    val after = Math.addExact(before, delta)
                    StockMovementEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspaceId,
                        productId = original.productId,
                        quantityDeltaMilli = delta,
                        quantityBeforeMilli = before,
                        quantityAfterMilli = after,
                        movementType = "SALE_REVERSAL",
                        sourceOperationId = operationId,
                        sourceLineId = original.sourceLineId,
                        reversalOfMovementId = original.id,
                        idempotencyKey = "sale-reversal:" + operationId + ":" + original.id,
                        occurredAt = timestamp,
                        createdAt = timestamp,
                        note = "Audited sale cancellation"
                    )
                }
                stockMovementDao.insertAll(reversals)
                operationDao.setVoided(workspaceId, operationId, true)
                sale.copy(isVoided = true)
            }
        }
    }

    private fun payloadFingerprint(
        workspaceId: String,
        lines: List<SaleLineDraft>,
        occurredAt: Long,
        customerName: String?,
        note: String?
    ): String {
        val canonical = buildString {
            append("sale-v1|").append(workspaceId.length).append(':').append(workspaceId)
            append('|').append(occurredAt)
            append('|').append(customerName.orEmpty().length).append(':').append(customerName.orEmpty())
            append('|').append(note.orEmpty().length).append(':').append(note.orEmpty())
            lines.forEach { line ->
                append('|').append(line.productId.length).append(':').append(line.productId)
                append(':').append(line.quantityMilli).append(':').append(line.unitPriceMinor)
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}
