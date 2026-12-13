package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "purchase_lines",
    foreignKeys = [
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "operationId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "productId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["workspaceId", "operationId"]),
        Index(value = ["workspaceId", "productId"])
    ]
)
data class PurchaseLineEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val operationId: String,
    val productId: String,
    val quantityMilli: Long,
    val unitPriceMinor: Long,
    val lineTotalMinor: Long
)
