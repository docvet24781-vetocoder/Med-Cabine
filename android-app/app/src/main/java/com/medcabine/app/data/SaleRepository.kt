package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.OperationDao
import com.medcabine.app.data.local.OperationEntity
import com.medcabine.app.data.local.SaleHistoryRow
import com.medcabine.app.data.local.SaleLineDetailRow
import com.medcabine.app.data.local.SaleLineEntity
import com.medcabine.app.data.local.SaleRequestEntity
import com.medcabine.app.data.local.SaleDraftEntity
import com.medcabine.app.data.local.ProductEntity
import org.json.JSONArray
import org.json.JSONObject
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

data class SaleDraftLineInput(
    val productId: String,
    val quantity: String,
    val unitPrice: String
)

data class SaleDraftLineSnapshot(
    val product: ProductEntity,
    val quantity: String,
    val unitPrice: String
)

data class SaleDraftSnapshot(
    val requestId: String,
    val customerName: String,
    val note: String,
    val lines: List<SaleDraftLineSnapshot>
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

    suspend fun getSaleLineDetails(
        workspaceId: String,
        operationId: String
    ): List<SaleLineDetailRow> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Sale reference is required." }
        return operationGate.withOperation {
            val sale = operationDao.getById(workspaceId, operationId)
                ?: throw IllegalArgumentException("Sale was not found in this workspace.")
            require(sale.operationType == OperationType.SALE.name) {
                "Line details are available only for sales."
            }
            val lines = operationDao.getSaleLineDetails(workspaceId, operationId)
            require(lines.isNotEmpty()) { "Sale line details are missing." }
            val total = lines.fold(0L) { sum, line ->
                require(line.quantityMilli > 0L && line.unitPriceMinor >= 0L && line.lineTotalMinor >= 0L) {
                    "Sale line contains an invalid quantity or amount."
                }
                val expectedLineTotal = PurchaseMath.calculateLineTotal(
                    line.quantityMilli,
                    line.unitPriceMinor
                )
                require(line.lineTotalMinor == expectedLineTotal) {
                    "Sale line total does not match its quantity and unit price."
                }
                Math.addExact(sum, line.lineTotalMinor)
            }
            require(total == sale.amountMinor) {
                "Sale line total does not match the recorded operation."
            }
            lines
        }
    }

    fun observeSaleLines(workspaceId: String, operationId: String): Flow<List<SaleLineDetailRow>> {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Sale is required." }
        return operationGate.observe(operationDao.observeSaleLines(workspaceId, operationId))
    }

    suspend fun loadSaleDraft(workspaceId: String): SaleDraftSnapshot? = operationGate.withOperation {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        val stored = operationDao.getSaleDraft(workspaceId) ?: return@withOperation null
        val payload = runCatching { JSONArray(stored.linesPayload) }
            .getOrElse { throw IllegalStateException("The saved sale draft is damaged and was preserved.", it) }
        val restoredLines = (0 until payload.length()).map { index ->
            val item = payload.getJSONObject(index)
            val productId = item.getString("productId")
            val product = productDao.getProduct(workspaceId, productId)
                ?: throw IllegalStateException("A product in the saved sale draft is no longer available.")
            SaleDraftLineSnapshot(
                product = product,
                quantity = item.getString("quantity"),
                unitPrice = item.getString("unitPrice")
            )
        }
        SaleDraftSnapshot(stored.requestId, stored.customerName, stored.note, restoredLines)
    }

    suspend fun saveSaleDraft(
        workspaceId: String,
        requestId: String,
        customerName: String,
        note: String,
        lines: List<SaleDraftLineInput>
    ) {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(requestId.isNotBlank() && requestId.length <= 120) { "Sale request ID is invalid." }
        require(customerName.length <= 120) { "Customer name must not exceed 120 characters." }
        require(note.length <= 2_000) { "Sale note must not exceed 2,000 characters." }
        require(lines.size <= 200) { "A sale draft cannot contain more than 200 lines." }
        lines.forEach { line ->
            require(line.productId.isNotBlank() && line.quantity.length <= 24 && line.unitPrice.length <= 24) {
                "Sale draft line is invalid."
            }
        }
        val payload = JSONArray().apply {
            lines.forEach { line ->
                put(JSONObject()
                    .put("productId", line.productId)
                    .put("quantity", line.quantity)
                    .put("unitPrice", line.unitPrice))
            }
        }.toString()
        operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot save sale drafts." }
                lines.forEach { line ->
                    require(productDao.getProduct(workspaceId, line.productId) != null) {
                        "A sale draft product does not belong to this workspace."
                    }
                }
                if (lines.isEmpty() && customerName.isBlank() && note.isBlank()) {
                    operationDao.deleteSaleDraft(workspaceId)
                } else {
                    operationDao.upsertSaleDraft(
                        SaleDraftEntity(
                            workspaceId = workspaceId,
                            requestId = requestId,
                            customerName = customerName,
                            note = note,
                            linesPayload = payload,
                            updatedAt = now()
                        )
                    )
                }
            }
        }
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
        require(occurredAt > 0) { "Sale date is invalid." }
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
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot accept new sales." }
                val existing = operationDao.getSaleRequest(workspaceId, requestId)
                if (existing != null) {
                    require(existing.payloadFingerprint == fingerprint) {
                        "This sale request ID was already used with different sale data."
                    }
                    val existingOperation = operationDao.getById(workspaceId, existing.operationId)
                        ?: error("The saved sale request has no matching operation.")
                    require(!existingOperation.isVoided) {
                        "This sale request was already cancelled and cannot be replayed."
                    }
                    operationDao.deleteSaleDraft(workspaceId)
                    return@withWriterTransaction existingOperation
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
                operationDao.deleteSaleDraft(workspaceId)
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
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot cancel sales." }
                val sale = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Sale was not found in this workspace.")
                require(sale.operationType == OperationType.SALE.name) { "Only sales can be cancelled here." }
                if (sale.isVoided) return@withWriterTransaction sale

                val saleLines = operationDao.getSaleLines(workspaceId, operationId)
                require(saleLines.isNotEmpty()) { "Sale lines are missing; cancellation is blocked." }
                validateSaleFinancialSnapshot(sale, saleLines)
                val originals = stockMovementDao.getBySourceOperation(workspaceId, operationId)
                require(originals.size == saleLines.size) {
                    "Sale stock ledger does not match its sale lines; cancellation is blocked."
                }
                val movementsByLine = originals.associateBy { it.sourceLineId }
                require(movementsByLine.size == saleLines.size && saleLines.all { line ->
                    val movement = movementsByLine[line.id]
                    movement != null &&
                        movement.movementType == "SALE" &&
                        movement.productId == line.productId &&
                        movement.quantityDeltaMilli == Math.negateExact(line.quantityMilli) &&
                        movement.quantityDeltaMilli < 0L &&
                        movement.quantityAfterMilli == Math.addExact(
                            movement.quantityBeforeMilli,
                            movement.quantityDeltaMilli
                        ) &&
                        movement.reversalOfMovementId == null
                }) { "Sale stock ledger is inconsistent; cancellation is blocked."}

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


    /**
     * Replaces a recorded sale without deleting its history. The original operation is
     * voided, its stock movements are reversed, and the replacement sale is posted in
     * the same Room transaction. A failed validation leaves both history and stock intact.
     */
    suspend fun updateSale(
        workspaceId: String,
        operationId: String,
        lines: List<SaleLineDraft>,
        occurredAt: Long = now(),
        customerName: String? = null,
        note: String? = null,
        requestId: String = UUID.randomUUID().toString()
    ): OperationEntity {
        require(workspaceId.isNotBlank()) { "Workspace is required." }
        require(operationId.isNotBlank()) { "Sale is required." }
        require(requestId.isNotBlank() && requestId.length <= 120) { "Sale edit request ID is invalid." }
        require(occurredAt > 0) { "Sale date is invalid." }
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
        val fingerprint = editPayloadFingerprint(
            workspaceId, operationId, lines, occurredAt, cleanCustomer, cleanNote
        )

        return operationGate.withOperation {
            database.withWriterTransaction {
                val workspace = database.workspaceDao().getById(workspaceId)
                    ?: throw IllegalArgumentException("Workspace was not found.")
                require(!workspace.isArchived) { "Archived workspaces cannot accept sale corrections." }
                val replay = operationDao.getSaleRequest(workspaceId, requestId)
                if (replay != null) {
                    require(replay.payloadFingerprint == fingerprint) {
                        "This sale edit request ID was already used with different sale data."
                    }
                    val replayedOperation = operationDao.getById(workspaceId, replay.operationId)
                        ?: error("The saved sale edit request has no matching operation.")
                    require(!replayedOperation.isVoided) {
                        "This sale edit request was already cancelled and cannot be replayed."
                    }
                    return@withWriterTransaction replayedOperation
                }

                val original = operationDao.getById(workspaceId, operationId)
                    ?: throw IllegalArgumentException("Sale was not found in this workspace.")
                require(original.operationType == OperationType.SALE.name && !original.isVoided) {
                    "Only an active sale can be edited."
                }
                require(operationDao.getSaleRequestByOperation(workspaceId, operationId) != null) {
                    "Sale audit metadata is missing; editing is blocked."
                }

                val originalLines = operationDao.getSaleLines(workspaceId, operationId)
                require(originalLines.isNotEmpty()) {
                    "Original sale lines are missing; editing is blocked."
                }
                validateSaleFinancialSnapshot(original, originalLines)
                val originalMovements = stockMovementDao.getBySourceOperation(workspaceId, operationId)
                require(originalMovements.size == originalLines.size) {
                    "Sale stock ledger does not match its original lines; editing is blocked."
                }
                val movementsByLine = originalMovements.associateBy { it.sourceLineId }
                require(movementsByLine.size == originalLines.size && originalLines.all { line ->
                    val movement = movementsByLine[line.id]
                    movement != null &&
                        movement.movementType == "SALE" &&
                        movement.productId == line.productId &&
                        movement.quantityDeltaMilli == Math.negateExact(line.quantityMilli) &&
                        movement.quantityDeltaMilli < 0L &&
                        movement.quantityAfterMilli == Math.addExact(
                            movement.quantityBeforeMilli,
                            movement.quantityDeltaMilli
                        ) &&
                        movement.reversalOfMovementId == null
                }) { "Sale stock ledger is inconsistent or already reversed; editing is blocked." }
                require(originalMovements.all {
                    stockMovementDao.getByReversalOfMovement(workspaceId, it.id) == null
                }) { "Sale stock ledger is already reversed; editing is blocked." }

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
                val restoredByProduct = originalMovements.associate { movement ->
                    movement.productId to Math.negateExact(movement.quantityDeltaMilli)
                }
                val currentBalances = (originalMovements.map { it.productId } + prepared.map { it.productId })
                    .distinct()
                    .associateWith { productId -> stockMovementDao.getBalance(workspaceId, productId) }
                prepared.forEach { line ->
                    val availableAfterReversal = Math.addExact(
                        currentBalances.getValue(line.productId),
                        restoredByProduct[line.productId] ?: 0L
                    )
                    require(availableAfterReversal >= line.quantityMilli) {
                        "Insufficient stock for product " + line.productId +
                            ". Available after replacing the old sale: " + availableAfterReversal +
                            "; requested: " + line.quantityMilli + "."
                    }
                }

                val timestamp = now()
                val reversals = originalMovements.map { movement ->
                    val before = currentBalances.getValue(movement.productId)
                    val delta = Math.negateExact(movement.quantityDeltaMilli)
                    StockMovementEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspaceId,
                        productId = movement.productId,
                        quantityDeltaMilli = delta,
                        quantityBeforeMilli = before,
                        quantityAfterMilli = Math.addExact(before, delta),
                        movementType = "SALE_EDIT_REVERSAL",
                        sourceOperationId = operationId,
                        sourceLineId = movement.sourceLineId,
                        reversalOfMovementId = movement.id,
                        idempotencyKey = "sale-edit-reversal:" + requestId + ":" + movement.id,
                        occurredAt = timestamp,
                        createdAt = timestamp,
                        note = "Audited reversal while replacing sale " + operationId
                    )
                }
                stockMovementDao.insertAll(reversals)
                operationDao.setVoided(workspaceId, operationId, true)

                val replacementId = UUID.randomUUID().toString()
                val auditNote = buildString {
                    append("Modification de vente ").append(operationId)
                    if (!cleanNote.isNullOrBlank()) append(" — ").append(cleanNote)
                }
                val replacement = OperationEntity(
                    id = replacementId,
                    workspaceId = workspaceId,
                    operationType = OperationType.SALE.name,
                    amountMinor = total,
                    occurredAt = occurredAt,
                    createdAt = timestamp,
                    note = auditNote
                )
                operationDao.insert(replacement)
                val replacementLines = prepared.map { it.copy(operationId = replacementId) }
                operationDao.insertSaleLines(replacementLines)

                val replacementMovements = replacementLines.map { line ->
                    val before = Math.addExact(
                        currentBalances.getValue(line.productId),
                        restoredByProduct[line.productId] ?: 0L
                    )
                    val after = Math.subtractExact(before, line.quantityMilli)
                    StockMovementEntity(
                        id = UUID.randomUUID().toString(),
                        workspaceId = workspaceId,
                        productId = line.productId,
                        quantityDeltaMilli = Math.negateExact(line.quantityMilli),
                        quantityBeforeMilli = before,
                        quantityAfterMilli = after,
                        movementType = "SALE",
                        sourceOperationId = replacementId,
                        sourceLineId = line.id,
                        reversalOfMovementId = null,
                        idempotencyKey = "sale-edit:" + requestId + ":" + line.productId,
                        occurredAt = occurredAt,
                        createdAt = timestamp,
                        note = "Replacement sale stock issue"
                    )
                }
                stockMovementDao.insertAll(replacementMovements)
                operationDao.insertSaleRequest(
                    SaleRequestEntity(workspaceId, requestId, replacementId, fingerprint, cleanCustomer)
                )
                replacement
            }
        }
    }

    private fun validateSaleFinancialSnapshot(sale: OperationEntity, lines: List<SaleLineEntity>) {
        require(lines.isNotEmpty()) { "Sale financial lines are missing." }
        val calculatedTotal = lines.fold(0L) { sum, line ->
            require(line.quantityMilli > 0L && line.unitPriceMinor >= 0L) {
                "Sale financial line contains an invalid quantity or unit price."
            }
            val expectedLineTotal = PurchaseMath.calculateLineTotal(
                line.quantityMilli,
                line.unitPriceMinor
            )
            require(line.lineTotalMinor == expectedLineTotal) {
                "Sale financial line total does not match its quantity and unit price."
            }
            Math.addExact(sum, line.lineTotalMinor)
        }
        require(calculatedTotal == sale.amountMinor) {
            "Sale operation total does not match its financial lines."
        }
    }

    private fun editPayloadFingerprint(
        workspaceId: String,
        originalOperationId: String,
        lines: List<SaleLineDraft>,
        occurredAt: Long,
        customerName: String?,
        note: String?
    ): String {
        val payload = payloadFingerprint(workspaceId, lines, occurredAt, customerName, note)
        val canonical = buildString {
            append("sale-edit-v1|")
            append(originalOperationId.length).append(':').append(originalOperationId)
            append('|').append(payload)
        }
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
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
