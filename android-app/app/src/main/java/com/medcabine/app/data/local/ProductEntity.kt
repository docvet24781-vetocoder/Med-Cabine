package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "products",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["workspaceId", "isArchived", "name"]),
        Index(value = ["workspaceId", "id"], unique = true),
        Index(value = ["workspaceId", "internalCode"], unique = true)
    ]
)
data class ProductEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val name: String,
    val internalCode: String?,
    val unit: String,
    val latestPurchasePriceMinor: Long?,
    val latestPurchaseAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    val isArchived: Boolean = false
)
