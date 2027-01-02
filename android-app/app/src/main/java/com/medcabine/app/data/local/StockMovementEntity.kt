package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "stock_movements",
    foreignKeys = [
        ForeignKey(entity = WorkspaceEntity::class, parentColumns = ["id"], childColumns = ["workspaceId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ProductEntity::class, parentColumns = ["workspaceId", "id"], childColumns = ["workspaceId", "productId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = OperationEntity::class, parentColumns = ["workspaceId", "id"], childColumns = ["workspaceId", "sourceOperationId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = StockMovementEntity::class, parentColumns = ["workspaceId", "id"], childColumns = ["workspaceId", "reversalOfMovementId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index(value = ["workspaceId", "productId", "occurredAt", "createdAt"]),
        Index(value = ["workspaceId", "idempotencyKey"], unique = true),
        Index(value = ["workspaceId", "id"], unique = true),
        Index(value = ["workspaceId", "sourceOperationId"]),
        Index(value = ["workspaceId", "sourceLineId"])
    ]
)
data class StockMovementEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val productId: String,
    val quantityDeltaMilli: Long,
    val quantityBeforeMilli: Long,
    val quantityAfterMilli: Long,
    val movementType: String,
    val sourceOperationId: String?,
    val sourceLineId: String?,
    val reversalOfMovementId: String?,
    val idempotencyKey: String,
    val occurredAt: Long,
    val createdAt: Long,
    val note: String?
)
