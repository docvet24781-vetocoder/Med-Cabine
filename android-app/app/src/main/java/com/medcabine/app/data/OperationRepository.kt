package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationDao
import com.medcabine.app.data.local.OperationHistoryRow
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.PriceHistoryEntity
import com.medcabine.app.data.local.PaymentAllocationEntity
import com.medcabine.app.data.local.PaymentAllocationDetailRow
import com.medcabine.app.data.local.PurchaseLineDetailRow
import com.medcabine.app.data.local.TransferEntity
import com.medcabine.app.data.local.ProductDao
import com.medcabine.app.data.local.PurchaseLineEntity
import com.medcabine.app.data.local.StockMovementEntity
import com.medcabine.app.data.local.PurchaseRequestEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import java.security.MessageDigest

data class PurchaseLineDraft(
    val productId: String,
    val quantityMilli: Long,
    val unitPriceMinor: Long
)

class OperationRepository(
    private val database: MedCabineDatabase,
    private val operationDao: OperationDao,
    private val productDao: ProductDao,
    private val operationGate: DatabaseOperationGate = DatabaseOperationGate(1L),
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeOperations(
        workspaceId: String,
        limit: Int = 50,
        offset: Int = 0
    ): Flow<List<OperationEntity>> {
        require(workspaceId.isNotBlank())
        require(limit in 1..200)
        require(offset >= 0)
        return operationGate.observe(operationDao.observePage(workspaceId, limit, offset))
    }


    fun observeHistory(workspaceId: String, filter: OperationHistoryFilter): Flow<List<OperationHistoryRow>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(filter.limit in 1..100) { "History page size must be between 1 and 100." }
        require(filter.offset >= 0) { "History offset cannot be negative." }
        require(filter.search.length <= 100) { "History search cannot exceed 100 characters." }
        require(filter.fromInclusive == null || filter.toExclusive == null || filter.toExclusive >= filter.fromInclusive) {
            "The end date must not be earlier than the start date."
        }
        return operationGate.observe(operationDao.observeHistoryPage(
            workspaceId = workspaceId,
            operationType = filter.operationType?.name,
            search = filter.search.trim(),
            fromInclusive = filter.fromInclusive,
            toExclusive = filter.toExclusive,
            sortOrder = filter.sortOrder.name,
            limit = filter.limit,
            offset = filter.offset
        ))
    }

    suspend fun getPurchaseLineDetails(
        workspaceId: String,
        operationId: String
    ): List<PurchaseLineDetailRow> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Purchase reference is required." }
        val purchase = operationDao.getById(workspaceId, operationId)
            ?: throw IllegalArgumentException("Purchase was not found in this workspace.")
        require(purchase.operationType == OperationType.PURCHASE.name) {
            "Line details are available only for purchases."
        }
        val lines = operationDao.getPurchaseLineDetails(workspaceId, operationId)
        require(lines.isNotEmpty()) { "Purchase line details are missing." }
        val total = lines.fold(0L) { sum, line ->
            require(line.quantityMilli > 0L && line.unitPriceMinor >= 0L && line.lineTotalMinor >= 0L) {
                "Purchase line contains an invalid quantity or amount."
            }
            Math.addExact(sum, line.lineTotalMinor)
        }
        require(total == purchase.amountMinor) {
            "Purchase line total does not match the recorded operation."
        }
        return lines
    }

    suspend fun getPaymentAllocationDetails(
        workspaceId: String,
        operationId: String
    ): List<PaymentAllocationDetailRow> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Payment reference is required." }
        val payment = operationDao.getById(workspaceId, operationId)
            ?: throw IllegalArgumentException("Payment was not found in this workspace.")
        require(payment.operationType == OperationType.PAYMENT.name) {
            "Allocation details are available only for payments."
        }
        val allocations = operationDao.getPaymentAllocationDetails(workspaceId, operationId)
        require(allocations.isNotEmpty()) { "Payment allocation details are missing." }
        require(operationDao.countPaymentAllocationsForOperation(workspaceId, operationId) == allocations.size) {
            "Payment allocation rows contain missing or invalid purchase references."
        }
        require(allocations.map { it.purchaseOperationId }.distinct().size == allocations.size) {
            "Payment allocation contains duplicate purchase references."
        }
        val allocatedTotal = allocations.fold(0L) { total, row ->
            require(row.allocatedAmountMinor > 0L) { "Payment allocation contains a non-positive amount." }
            Math.addExact(total, row.allocatedAmountMinor)
        }
        require(allocatedTotal == payment.amountMinor) {
            "Payment allocation total does not match the recorded payment."
        }
        return allocations
    }

    fun observeTotal(
        workspaceId: String,
        type: OperationType,
        fromInclusive: Long,
        toExclusive: Long
    ): Flow<Long> {
        require(workspaceId.isNotBlank())
        require(toExclusive >= fromInclusive)
        return operationGate.observe(operationDao.observeTotal(
            workspaceId,
            type.name,
            fromInclusive,
            toExclusive
        ))
    }

    suspend fun recordPurchase(
        workspaceId: String,
        lines: List<PurchaseLineDraft>,
        occurredAt: Long = now(),
        note: String? = null,
        supplierName: String? = null,
        requestId: String = UUID.randomUUID().toString()
    ): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(requestId.isNotBlank() && requestId.length <= 120) { "Purchase request ID is invalid." }
        require(occurredAt > 0) { "Purchase date is invalid." }
        require(lines.isNotEmpty()) { "A purchase must contain at least one product." }
        require(supplierName.isNullOrBlank() || supplierName.trim().length <= 120) {
            "Supplier name must not exceed 120 characters."
        }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) {
            "Purchase note must not exceed 2,000 characters."
        }
        require(lines.map { it.productId }.distinct().size == lines.size) {
            "A product can appear only once in a purchase. Combine its quantity instead."
        }
        lines.forEach {
            require(it.productId.isNotBlank()) { "Product is required." }
            require(it.quantityMilli > 0) { "Quantity must be greater than zero." }
            require(it.unitPriceMinor >= 0) { "Unit price cannot be negative." }
        }

        val cleanSupplierName = supplierName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
        val fingerprint = purchasePayloadFingerprint(workspaceId, lines, occurredAt, cleanSupplierName, cleanNote)

        return operationGate.withOperation {
            database.withWriterTransaction {
            val workspace = database.workspaceDao().getById(workspaceId)
                ?: throw IllegalArgumentException("Workspace was not found.")
            require(!workspace.isArchived) { "Archived workspaces cannot accept new purchases." }
            val existingRequest = operationDao.getPurchaseRequest(workspaceId, requestId)
            if (existingRequest != null) {
                require(existingRequest.payloadFingerprint == fingerprint) {
                    "This purchase request ID was already used with different purchase data."
                }
                val existingOperation = operationDao.getById(workspaceId, existingRequest.operationId)
                    ?: error("The saved purchase request has no matching operation.")
                require(!existingOperation.isVoided) {
                    "This purchase request was already cancelled and cannot be replayed."
                }
                return@withWriterTransaction existingOperation
            }

            val timestamp = now()
            val preparedLines = lines.map { draft ->
                val product = productDao.getProduct(workspaceId, draft.productId)
                    ?: throw IllegalArgumentException("A selected product does not belong to this workspace.")
                require(!product.isArchived) { "Archived products cannot be used in new purchases." }
                val lineTotal = PurchaseMath.calculateLineTotal(draft.quantityMilli, draft.unitPriceMinor)
                PurchaseLineEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspaceId,
                    operationId = "",
                    productId = product.id,
                    quantityMilli = draft.quantityMilli,
                    unitPriceMinor = draft.unitPriceMinor,
                    lineTotalMinor = lineTotal
                )
            }
            val total = preparedLines.fold(0L) { sum, line -> Math.addExact(sum, line.lineTotalMinor) }
            val operationId = UUID.randomUUID().toString()
            val operation = OperationEntity(
                id = operationId,
                workspaceId = workspaceId,
                operationType = OperationType.PURCHASE.name,
                amountMinor = total,
                occurredAt = occurredAt,
                createdAt = timestamp,
                note = cleanNote,
                supplierName = cleanSupplierName
            )
            operationDao.insert(operation)
            operationDao.insertPurchaseLines(
                preparedLines.map { it.copy(operationId = operationId) }
            )

            val stockMovements = preparedLines.map { line ->
                val before = database.stockMovementDao().getBalance(workspaceId, line.productId)
                val after = Math.addExact(before, line.quantityMilli)
                StockMovementEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspaceId,
                    productId = line.productId,
                    quantityDeltaMilli = line.quantityMilli,
                    quantityBeforeMilli = before,
                    quantityAfterMilli = after,
                    movementType = "PURCHASE",
                    sourceOperationId = operationId,
                    sourceLineId = line.id,
                    reversalOfMovementId = null,
                    idempotencyKey = "purchase-request:$requestId:${line.productId}",
                    occurredAt = occurredAt,
                    createdAt = timestamp,
                    note = "Purchase stock receipt"
                )
            }
            database.stockMovementDao().insertAll(stockMovements)
            preparedLines.forEach { line ->
                productDao.recordPurchasePrice(
                    PriceHistoryEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspaceId,
                        productId = line.productId,
                        purchaseOperationId = operationId,
                        priceMinor = line.unitPriceMinor,
                        purchaseAt = occurredAt,
                        recordedAt = timestamp
                    )
                )
            }
            operationDao.insertPurchaseRequest(
                PurchaseRequestEntity(workspaceId, requestId, operationId, fingerprint)
            )
            operation
            }
        }
    }

    /**
     * Cancels a purchase only when its financial and stock effects can be reversed safely.
     * Original purchase, lines, price history and receipt movements remain for audit.
     */
    suspend fun voidPurchase(workspaceId: String, operationId: String): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Purchase is required." }
        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot cancel purchases." }
                val purchase = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Purchase was not found in this workspace.")
                require(purchase.operationType == OperationType.PURCHASE.name && !purchase.isVoided) {
                    "Only an active purchase can be cancelled."
                }
                require(operationDao.countActiveAllocationsForPurchase(workspaceId, operationId) == 0) {
                    "This purchase has active linked payments or allocations. Cancel or correct them before cancelling the purchase."
                }
                val lines = operationDao.getPurchaseLines(workspaceId, operationId)
                require(lines.isNotEmpty()) { "Purchase lines are missing; cancellation is blocked." }
                val stockDao = database.stockMovementDao()
                val receipts = stockDao.getBySourceOperation(workspaceId, operationId)
                require(receipts.size == lines.size) {
                    "Purchase stock ledger does not match its lines; cancellation is blocked."
                }
                val receiptsByLine = receipts.associateBy { it.sourceLineId }
                require(receipts.all { it.movementType == "PURCHASE" &&
                    it.quantityDeltaMilli > 0 && it.reversalOfMovementId == null }) {
                    "Purchase stock ledger contains an invalid receipt; cancellation is blocked."
                }
                val timestamp = now()
                val reversals = lines.map { line ->
                    val receipt = receiptsByLine[line.id]
                        ?: throw IllegalStateException("A purchase stock receipt is missing; cancellation is blocked.")
                    require(receipt.productId == line.productId &&
                        receipt.quantityDeltaMilli == line.quantityMilli) {
                        "Purchase receipt quantity does not match its line; cancellation is blocked."
                    }
                    require(stockDao.getByReversalOfMovement(workspaceId, receipt.id) == null) {
                        "A purchase stock receipt has already been reversed."
                    }
                    val before = stockDao.getBalance(workspaceId, line.productId)
                    require(before >= line.quantityMilli) {
                        "Insufficient current stock to reverse this purchase. Adjust or restore stock first."
                    }
                    val after = Math.subtractExact(before, line.quantityMilli)
                    StockMovementEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspaceId,
                        productId = line.productId,
                        quantityDeltaMilli = -line.quantityMilli,
                        quantityBeforeMilli = before,
                        quantityAfterMilli = after,
                        movementType = "PURCHASE_REVERSAL",
                        sourceOperationId = operationId,
                        sourceLineId = line.id,
                        reversalOfMovementId = receipt.id,
                        idempotencyKey = "purchase-cancel:$operationId:${receipt.id}",
                        occurredAt = timestamp,
                        createdAt = timestamp,
                        note = "Purchase cancellation reversal"
                    )
                }
                stockDao.insertAll(reversals)
                operationDao.setVoided(workspaceId, operationId, true)
                lines.map { it.productId }.distinct().forEach { productId ->
                    require(productDao.refreshLatestActivePurchasePrice(
                        workspaceId = workspaceId,
                        productId = productId,
                        updatedAt = timestamp
                    ) == 1) { "Product disappeared while refreshing its latest purchase price." }
                }
                purchase.copy(isVoided = true)
            }
        }
    }

    private fun purchasePayloadFingerprint(
        workspaceId: String,
        lines: List<PurchaseLineDraft>,
        occurredAt: Long,
        supplierName: String?,
        note: String?
    ): String {
        val canonical = buildString {
            append("purchase-v1|").append(workspaceId.length).append(':').append(workspaceId)
            append('|').append(occurredAt)
            append('|').append(supplierName.orEmpty().length).append(':').append(supplierName.orEmpty())
            append('|').append(note.orEmpty().length).append(':').append(note.orEmpty())
            lines.forEach { line ->
                append('|').append(line.productId.length).append(':').append(line.productId)
                append(':').append(line.quantityMilli).append(':').append(line.unitPriceMinor)
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    suspend fun recordExpense(
        workspaceId: String,
        amountMinor: Long,
        occurredAt: Long = now(),
        note: String? = null
    ): OperationEntity = recordSimple(
        workspaceId, OperationType.EXPENSE, amountMinor, occurredAt, note
    )

    suspend fun recordIncome(
        workspaceId: String,
        amountMinor: Long,
        occurredAt: Long = now(),
        note: String? = null
    ): OperationEntity = recordSimple(
        workspaceId, OperationType.INCOME, amountMinor, occurredAt, note
    )

    fun observeOpenPurchaseBalances(workspaceId: String, limit: Int = 100, offset: Int = 0): Flow<List<com.medcabine.app.data.local.PurchaseBalanceRow>> {
        require(workspaceId.isNotBlank())
        require(limit in 1..200)
        require(offset >= 0)
        return operationGate.observe(operationDao.observeOpenPurchaseBalances(workspaceId, limit, offset))
    }

    fun observePurchaseBalances(workspaceId: String, limit: Int = 100, offset: Int = 0): Flow<List<com.medcabine.app.data.local.PurchaseBalanceRow>> {
        require(workspaceId.isNotBlank())
        require(limit in 1..200)
        require(offset >= 0)
        return operationGate.observe(operationDao.observePurchaseBalances(workspaceId, limit, offset))
    }

    suspend fun recordPayment(
        workspaceId: String,
        purchaseOperationId: String,
        amountMinor: Long,
        occurredAt: Long = now(),
        note: String? = null
    ): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(amountMinor > 0) { "Payment must be greater than zero." }
        require(purchaseOperationId.isNotBlank()) { "Purchase is required." }
        require(occurredAt > 0) { "Payment date is invalid." }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) { "Payment note must not exceed 2,000 characters." }

        return operationGate.withOperation {
            database.withWriterTransaction {
            val workspace = database.workspaceDao().getById(workspaceId)
                ?: throw IllegalArgumentException("Workspace was not found.")
            require(!workspace.isArchived) { "Archived workspaces cannot accept payments." }
            val purchase = operationDao.getById(workspaceId, purchaseOperationId)
                ?: throw IllegalArgumentException("Purchase was not found in this workspace.")
            require(purchase.operationType == OperationType.PURCHASE.name && !purchase.isVoided) {
                "Payments can only be allocated to a valid purchase."
            }
            val alreadyPaid = operationDao.allocatedAmount(purchaseOperationId)
            require(purchase.amountMinor > 0 && alreadyPaid in 0..purchase.amountMinor) { "Invalid purchase balance; payment is blocked." }
            val outstanding = Math.subtractExact(purchase.amountMinor, alreadyPaid)
            require(outstanding > 0) { "This purchase is already fully paid." }
            require(amountMinor <= outstanding) { "Payment exceeds the outstanding purchase balance." }

            val timestamp = now()
            val payment = OperationEntity(
                id = UUID.randomUUID().toString(),
                workspaceId = workspaceId,
                operationType = OperationType.PAYMENT.name,
                amountMinor = amountMinor,
                occurredAt = occurredAt,
                createdAt = timestamp,
                note = note?.trim()?.takeIf { it.isNotEmpty() }
            )
            operationDao.insert(payment)
            operationDao.insertAllocation(
                PaymentAllocationEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspaceId,
                    paymentOperationId = payment.id,
                    purchaseOperationId = purchaseOperationId,
                    amountMinor = amountMinor
                )
            )
            payment
            }
        }
    }

    /**
     * Records one payment and allocates it across the oldest open purchases first.
     * The balance read, payment row and every allocation share one writer transaction.
     */
    suspend fun recordPaymentAcrossPurchases(
        workspaceId: String,
        purchaseOperationIds: List<String>,
        amountMinor: Long,
        occurredAt: Long = now(),
        note: String? = null
    ): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(purchaseOperationIds.isNotEmpty()) { "Select at least one purchase." }
        require(purchaseOperationIds.all { it.isNotBlank() } &&
            purchaseOperationIds.distinct().size == purchaseOperationIds.size) {
            "Selected purchases are invalid or duplicated."
        }
        require(amountMinor > 0) { "Payment must be greater than zero." }
        require(occurredAt > 0) { "Payment date is invalid." }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) {
            "Payment note must not exceed 2,000 characters."
        }

        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot accept payments." }
                val openPurchases = operationDao.getOpenPurchaseBalancesForFifo(workspaceId)
                    .filter { it.purchaseOperationId in purchaseOperationIds }
                require(openPurchases.size == purchaseOperationIds.size) {
                    "One or more selected purchases are missing, fully paid, cancelled or outside this workspace."
                }
                var totalOutstanding = 0L
                openPurchases.forEach { purchase ->
                    require(purchase.purchaseAmountMinor > 0L &&
                        purchase.paidAmountMinor in 0L..purchase.purchaseAmountMinor) {
                        "An open purchase has an invalid balance; payment is blocked."
                    }
                    totalOutstanding = Math.addExact(totalOutstanding, purchase.outstandingAmountMinor)
                }
                require(amountMinor <= totalOutstanding) {
                    "Payment exceeds the total outstanding purchase balance."
                }

                val timestamp = now()
                val payment = OperationEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspaceId,
                    operationType = OperationType.PAYMENT.name,
                    amountMinor = amountMinor,
                    occurredAt = occurredAt,
                    createdAt = timestamp,
                    note = note?.trim()?.takeIf { it.isNotEmpty() }
                )
                operationDao.insert(payment)

                var unallocated = amountMinor
                openPurchases.forEach { purchase ->
                    if (unallocated == 0L) return@forEach
                    val allocationAmount = minOf(unallocated, purchase.outstandingAmountMinor)
                    if (allocationAmount > 0L) {
                        operationDao.insertAllocation(
                            PaymentAllocationEntity(
                                id = UUID.randomUUID().toString(),
                                workspaceId = workspaceId,
                                paymentOperationId = payment.id,
                                purchaseOperationId = purchase.purchaseOperationId,
                                amountMinor = allocationAmount
                            )
                        )
                        unallocated = Math.subtractExact(unallocated, allocationAmount)
                    }
                }
                check(unallocated == 0L) {
                    "Payment allocation did not reconcile with the recorded amount."
                }
                payment
            }
        }
    }

    suspend fun recordTransfer(sourceWorkspaceId: String, destinationWorkspaceId: String, amountMinor: Long, occurredAt: Long = now(), note: String? = null): TransferEntity {
        require(sourceWorkspaceId.isNotBlank() && destinationWorkspaceId.isNotBlank()) { "Both workspaces are required." }
        require(sourceWorkspaceId != destinationWorkspaceId) { "Source and destination workspaces must be different." }
        require(amountMinor > 0) { "Transfer amount must be greater than zero." }
        require(occurredAt > 0) { "Transfer date is invalid." }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) { "Transfer note must not exceed 2,000 characters." }
        return operationGate.withOperation {
            database.withWriterTransaction {
            val workspaces = database.workspaceDao()
            val source = workspaces.getById(sourceWorkspaceId) ?: throw IllegalArgumentException("Source workspace was not found.")
            val destination = workspaces.getById(destinationWorkspaceId) ?: throw IllegalArgumentException("Destination workspace was not found.")
            require(!source.isArchived && !destination.isArchived) { "Transfers are only allowed between active workspaces." }
            require(source.currencyCode == destination.currencyCode) { "Transfers require the same currency in both workspaces." }
            val timestamp = now()
            val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
            val sourceOp = OperationEntity(UUID.randomUUID().toString(), sourceWorkspaceId, OperationType.TRANSFER.name, amountMinor, occurredAt, timestamp, cleanNote?.let { "Transfert sortant — $it" } ?: "Transfert sortant vers ${destination.name}")
            val destinationOp = OperationEntity(UUID.randomUUID().toString(), destinationWorkspaceId, OperationType.TRANSFER.name, amountMinor, occurredAt, timestamp, cleanNote?.let { "Transfert entrant — $it" } ?: "Transfert reçu de ${source.name}")
            operationDao.insert(sourceOp)
            operationDao.insert(destinationOp)
            val transfer = TransferEntity(UUID.randomUUID().toString(), sourceWorkspaceId, destinationWorkspaceId, sourceOp.id, destinationOp.id, amountMinor, occurredAt, timestamp, cleanNote)
            operationDao.insertTransfer(transfer)
            transfer
            }
        }
    }

    /**
     * Replaces an expense or income without destroying its original audit record.
     * The original row is voided and remains visible in operation history.
     */
    /**
     * Corrects a payment atomically while retaining the original operation and allocation
     * as an immutable audit record.
     */
    suspend fun updatePayment(
        workspaceId: String, operationId: String, amountMinor: Long,
        occurredAt: Long, note: String?
    ): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Payment is required." }
        require(amountMinor > 0) { "Payment must be greater than zero." }
        require(occurredAt > 0) { "Payment date is invalid." }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) { "Payment note must not exceed 2,000 characters." }
        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot correct payments." }
                val original = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Payment was not found in this workspace.")
                require(original.operationType == OperationType.PAYMENT.name && !original.isVoided) {
                    "Only an active payment can be corrected."
                }
                val originalAllocations = operationDao.getPaymentAllocationsForOperation(workspaceId, operationId)
                require(originalAllocations.isNotEmpty()) {
                    "Payment has no purchase allocations; correction is blocked."
                }
                require(originalAllocations.all { it.workspaceId == workspaceId && it.amountMinor > 0L } &&
                    originalAllocations.map { it.purchaseOperationId }.distinct().size == originalAllocations.size) {
                    "Payment allocations are invalid or duplicated; correction is blocked."
                }
                val originalAllocatedTotal = originalAllocations.fold(0L) { total, allocation ->
                    Math.addExact(total, allocation.amountMinor)
                }
                require(originalAllocatedTotal == original.amountMinor) {
                    "Payment allocation total does not match the payment amount; correction is blocked."
                }
                val selectedPurchaseIds = originalAllocations.map { it.purchaseOperationId }.toSet()
                selectedPurchaseIds.forEach { purchaseId ->
                    val purchase = operationDao.getById(workspaceId, purchaseId)
                        ?: throw IllegalStateException("A linked purchase is missing; correction is blocked.")
                    require(purchase.operationType == OperationType.PURCHASE.name && !purchase.isVoided) {
                        "A linked purchase is no longer valid; correction is blocked."
                    }
                }

                // Void only inside this transaction. Any failed preflight below rolls it back.
                operationDao.setVoided(workspaceId, operationId, true)
                val openPurchases = operationDao.getOpenPurchaseBalancesForFifo(workspaceId)
                    .filter { it.purchaseOperationId in selectedPurchaseIds }
                val totalOutstanding = openPurchases.fold(0L) { total, purchase ->
                    require(purchase.purchaseAmountMinor > 0L &&
                        purchase.paidAmountMinor in 0L..purchase.purchaseAmountMinor) {
                        "A linked purchase has an invalid balance; payment correction is blocked."
                    }
                    Math.addExact(total, purchase.outstandingAmountMinor)
                }
                require(amountMinor <= totalOutstanding) {
                    "Corrected payment exceeds the outstanding purchase balance for its linked purchases."
                }

                val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
                val replacement = OperationEntity(
                    id = UUID.randomUUID().toString(), workspaceId = workspaceId,
                    operationType = OperationType.PAYMENT.name, amountMinor = amountMinor,
                    occurredAt = occurredAt, createdAt = now(),
                    note = buildString {
                        append("Correction of payment ").append(original.id)
                        if (cleanNote != null) append(" — ").append(cleanNote)
                    }
                )
                operationDao.insert(replacement)
                var unallocated = amountMinor
                openPurchases.forEach { purchase ->
                    if (unallocated == 0L) return@forEach
                    val allocationAmount = minOf(unallocated, purchase.outstandingAmountMinor)
                    if (allocationAmount > 0L) {
                        operationDao.insertAllocation(PaymentAllocationEntity(
                            id = UUID.randomUUID().toString(), workspaceId = workspaceId,
                            paymentOperationId = replacement.id,
                            purchaseOperationId = purchase.purchaseOperationId,
                            amountMinor = allocationAmount
                        ))
                        unallocated = Math.subtractExact(unallocated, allocationAmount)
                    }
                }
                check(unallocated == 0L) {
                    "Corrected payment allocation did not reconcile with its amount."
                }
                replacement
            }
        }
    }

    /**
     * Replaces both sides of a transfer as one atomic operation. The old pair and relation
     * remain untouched except for their void status, preserving complete audit history.
     */
    suspend fun updateTransfer(
        workspaceId: String, operationId: String, amountMinor: Long,
        occurredAt: Long, note: String?
    ): TransferEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Transfer is required." }
        require(amountMinor > 0) { "Transfer amount must be greater than zero." }
        require(occurredAt > 0) { "Transfer date is invalid." }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) { "Transfer note must not exceed 2,000 characters." }
        return operationGate.withOperation {
            database.withWriterTransaction {
                val original = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Transfer was not found in this workspace.")
                require(original.operationType == OperationType.TRANSFER.name && !original.isVoided) {
                    "Only an active transfer can be corrected."
                }
                val relation = operationDao.getTransferForOperation(workspaceId, operationId)
                    ?: throw IllegalStateException("Transfer relation is missing; correction is blocked.")
                val isSource = relation.sourceWorkspaceId == workspaceId && relation.sourceOperationId == operationId
                val isDestination = relation.destinationWorkspaceId == workspaceId && relation.destinationOperationId == operationId
                require(isSource xor isDestination) { "Transfer relation does not match this operation; correction is blocked." }
                val source = database.workspaceDao().getById(relation.sourceWorkspaceId)
                    ?: throw IllegalStateException("Source workspace is missing; correction is blocked.")
                val destination = database.workspaceDao().getById(relation.destinationWorkspaceId)
                    ?: throw IllegalStateException("Destination workspace is missing; correction is blocked.")
                require(relation.sourceWorkspaceId != relation.destinationWorkspaceId &&
                    relation.amountMinor > 0 &&
                    !source.isArchived && !destination.isArchived &&
                    source.currencyCode == destination.currencyCode) {
                    "Transfer relation or workspaces are no longer valid; correction is blocked."
                }
                val sourceOperation = operationDao.getById(relation.sourceWorkspaceId, relation.sourceOperationId)
                    ?: throw IllegalStateException("Outgoing transfer entry is missing; correction is blocked.")
                val destinationOperation = operationDao.getById(relation.destinationWorkspaceId, relation.destinationOperationId)
                    ?: throw IllegalStateException("Incoming transfer entry is missing; correction is blocked.")
                require(sourceOperation.operationType == OperationType.TRANSFER.name &&
                    destinationOperation.operationType == OperationType.TRANSFER.name &&
                    sourceOperation.amountMinor == relation.amountMinor &&
                    destinationOperation.amountMinor == relation.amountMinor &&
                    original.amountMinor == relation.amountMinor &&
                    !sourceOperation.isVoided && !destinationOperation.isVoided) {
                    "Transfer entries are inconsistent; correction is blocked."
                }
                operationDao.setVoided(relation.sourceWorkspaceId, relation.sourceOperationId, true)
                operationDao.setVoided(relation.destinationWorkspaceId, relation.destinationOperationId, true)
                val timestamp = now()
                val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
                val outgoing = OperationEntity(
                    id = UUID.randomUUID().toString(), workspaceId = relation.sourceWorkspaceId,
                    operationType = OperationType.TRANSFER.name, amountMinor = amountMinor,
                    occurredAt = occurredAt, createdAt = timestamp,
                    note = cleanNote?.let { "Transfert sortant — $it" } ?: "Transfert sortant vers ${destination.name}"
                )
                val incoming = OperationEntity(
                    id = UUID.randomUUID().toString(), workspaceId = relation.destinationWorkspaceId,
                    operationType = OperationType.TRANSFER.name, amountMinor = amountMinor,
                    occurredAt = occurredAt, createdAt = timestamp,
                    note = cleanNote?.let { "Transfert entrant — $it" } ?: "Transfert reçu de ${source.name}"
                )
                operationDao.insert(outgoing)
                operationDao.insert(incoming)
                val replacement = TransferEntity(
                    id = UUID.randomUUID().toString(),
                    sourceWorkspaceId = relation.sourceWorkspaceId,
                    destinationWorkspaceId = relation.destinationWorkspaceId,
                    sourceOperationId = outgoing.id, destinationOperationId = incoming.id,
                    amountMinor = amountMinor, occurredAt = occurredAt,
                    createdAt = timestamp, note = cleanNote
                )
                operationDao.insertTransfer(replacement)
                replacement
            }
        }
    }

    suspend fun updateSimpleOperation(
        workspaceId: String,
        operationId: String,
        amountMinor: Long,
        occurredAt: Long,
        note: String?
    ): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Operation is required." }
        require(amountMinor > 0) { "Amount must be greater than zero." }
        require(occurredAt > 0) { "Operation date is invalid." }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) {
            "Operation note must not exceed 2,000 characters."
        }

        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot correct operations." }
                val original = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Operation was not found in this workspace.")
                require(original.operationType == OperationType.EXPENSE.name ||
                    original.operationType == OperationType.INCOME.name) {
                    "Only expenses and incomes can be edited here."
                }
                require(!original.isVoided) { "A voided operation cannot be edited." }

                val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
                val auditNote = buildString {
                    append("Correction of operation ").append(original.id)
                    if (cleanNote != null) append(" — ").append(cleanNote)
                }
                operationDao.setVoided(workspaceId, operationId, true)
                val replacement = OperationEntity(
                    id = UUID.randomUUID().toString(),
                    workspaceId = workspaceId,
                    operationType = original.operationType,
                    amountMinor = amountMinor,
                    occurredAt = occurredAt,
                    createdAt = now(),
                    note = auditNote,
                    supplierName = original.supplierName
                )
                operationDao.insert(replacement)
                replacement
            }
        }
    }

    /**
     * Soft-voids an expense or income. The row remains in history for traceability.
     */
    suspend fun voidSimpleOperation(workspaceId: String, operationId: String): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Operation is required." }
        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot cancel operations." }
                val original = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Operation was not found in this workspace.")
                require(original.operationType == OperationType.EXPENSE.name ||
                    original.operationType == OperationType.INCOME.name) {
                    "Only expenses and incomes can be voided here."
                }
                require(!original.isVoided) { "Operation is already voided." }
                operationDao.setVoided(workspaceId, operationId, true)
                original.copy(isVoided = true)
            }
        }
    }

    /**
     * Voids linked financial operations atomically while preserving their relations for audit.
     * A transfer is always voided at both ends; a payment is voided without deleting its allocation.
     */
    suspend fun voidLinkedOperation(workspaceId: String, operationId: String): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Operation is required." }
        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot cancel operations." }
                val original = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Operation was not found in this workspace.")
                require(!original.isVoided) { "Operation is already voided." }
                when (original.operationType) {
                    OperationType.EXPENSE.name, OperationType.INCOME.name -> {
                        operationDao.setVoided(workspaceId, operationId, true)
                    }
                    OperationType.PAYMENT.name -> {
                        val allocations = operationDao.getPaymentAllocationsForOperation(workspaceId, operationId)
                        require(allocations.isNotEmpty()) {
                            "Payment has no purchase allocations; cancellation is blocked."
                        }
                        require(allocations.all { it.workspaceId == workspaceId && it.amountMinor > 0L } &&
                            allocations.map { it.purchaseOperationId }.distinct().size == allocations.size) {
                            "Payment allocations are invalid or duplicated; cancellation is blocked."
                        }
                        val allocatedTotal = allocations.fold(0L) { total, allocation ->
                            Math.addExact(total, allocation.amountMinor)
                        }
                        require(allocatedTotal == original.amountMinor) {
                            "Payment allocation total does not match the payment amount; cancellation is blocked."
                        }
                        allocations.forEach { allocation ->
                            val purchase = operationDao.getById(workspaceId, allocation.purchaseOperationId)
                                ?: throw IllegalStateException("A linked purchase is missing; cancellation is blocked.")
                            require(purchase.operationType == OperationType.PURCHASE.name && !purchase.isVoided) {
                                "A linked purchase is no longer valid; cancellation is blocked."
                            }
                        }
                        // Keep every allocation row intact; voiding the payment restores all linked balances.
                        operationDao.setVoided(workspaceId, operationId, true)
                    }
                    OperationType.TRANSFER.name -> {
                        val transfer = operationDao.getTransferForOperation(workspaceId, operationId)
                            ?: throw IllegalStateException("Transfer relation is missing; cancellation is blocked.")
                        val isSource = transfer.sourceWorkspaceId == workspaceId &&
                            transfer.sourceOperationId == operationId
                        val isDestination = transfer.destinationWorkspaceId == workspaceId &&
                            transfer.destinationOperationId == operationId
                        require(isSource xor isDestination) {
                            "Transfer relation does not match this operation; cancellation is blocked."
                        }
                        val sourceWorkspace = database.workspaceDao().getById(transfer.sourceWorkspaceId)
                            ?: throw IllegalStateException("Source workspace is missing; cancellation is blocked.")
                        val destinationWorkspace = database.workspaceDao().getById(transfer.destinationWorkspaceId)
                            ?: throw IllegalStateException("Destination workspace is missing; cancellation is blocked.")
                        require(!sourceWorkspace.isArchived && !destinationWorkspace.isArchived) {
                            "Transfers cannot be cancelled while either workspace is archived."
                        }
                        val sourceOperation = operationDao.getById(
                            transfer.sourceWorkspaceId, transfer.sourceOperationId
                        ) ?: throw IllegalStateException("Outgoing transfer entry is missing; cancellation is blocked.")
                        val destinationOperation = operationDao.getById(
                            transfer.destinationWorkspaceId, transfer.destinationOperationId
                        ) ?: throw IllegalStateException("Incoming transfer entry is missing; cancellation is blocked.")
                        require(
                            transfer.sourceWorkspaceId != transfer.destinationWorkspaceId &&
                                transfer.amountMinor > 0 &&
                                sourceOperation.operationType == OperationType.TRANSFER.name &&
                                destinationOperation.operationType == OperationType.TRANSFER.name &&
                                sourceOperation.amountMinor == transfer.amountMinor &&
                                destinationOperation.amountMinor == transfer.amountMinor &&
                                original.amountMinor == transfer.amountMinor &&
                                !sourceOperation.isVoided && !destinationOperation.isVoided
                        ) {
                            "Transfer entries are inconsistent; cancellation is blocked."
                        }
                        operationDao.setVoided(
                            transfer.sourceWorkspaceId, transfer.sourceOperationId, true
                        )
                        operationDao.setVoided(
                            transfer.destinationWorkspaceId, transfer.destinationOperationId, true
                        )
                    }
                    else -> throw IllegalArgumentException("This operation type must be cancelled through its own workflow.")
                }
                original.copy(isVoided = true)
            }
        }
    }

    private suspend fun recordSimple(workspaceId: String, type: OperationType, amountMinor: Long, occurredAt: Long, note: String?): OperationEntity =
        operationGate.withOperation {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(type == OperationType.EXPENSE || type == OperationType.INCOME) { "Only expense and income operations can use this entry path." }
        require(amountMinor > 0) { "Amount must be greater than zero." }
        require(occurredAt > 0) { "Operation date is invalid." }
        require(note.isNullOrBlank() || note.trim().length <= 2_000) { "Operation note must not exceed 2,000 characters." }
        database.withWriterTransaction {
            val workspace = database.workspaceDao().getById(workspaceId)
                ?: throw IllegalArgumentException("Workspace was not found.")
            require(!workspace.isArchived) { "Archived workspaces cannot accept new operations." }
            val operation = OperationEntity(
                UUID.randomUUID().toString(), workspaceId, type.name, amountMinor,
                occurredAt, now(), note?.trim()?.takeIf { it.isNotEmpty() }
            )
            operationDao.insert(operation)
            operation
        }
        }

}
