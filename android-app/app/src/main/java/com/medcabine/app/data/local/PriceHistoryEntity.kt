package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "price_history",
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "productId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "purchaseOperationId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["workspaceId", "productId", "purchaseAt"]),
        Index(value = ["productId"]),
        Index(value = ["workspaceId", "purchaseOperationId"]),
        Index(value = ["purchaseOperationId", "productId"], unique = true)
    ]
)
data class PriceHistoryEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val productId: String,
    val purchaseOperationId: String,
    val priceMinor: Long,
    val purchaseAt: Long,
    val recordedAt: Long
)

/** Read model that keeps cancelled purchases visible but explicitly labelled. */
data class PriceHistoryRecord(
    val id: String,
    val workspaceId: String,
    val productId: String,
    val purchaseOperationId: String,
    val priceMinor: Long,
    val purchaseAt: Long,
    val recordedAt: Long,
    val purchaseVoided: Boolean
)
