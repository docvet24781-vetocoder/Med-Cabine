package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "product_codes",
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "productId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["workspaceId", "value"], unique = true),
        Index(value = ["productId"]),
        Index(value = ["workspaceId", "productId"])
    ]
)
data class ProductCodeEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val productId: String,
    val value: String,
    val format: String,
    val createdAt: Long
)
