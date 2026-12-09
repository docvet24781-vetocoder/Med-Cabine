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
            parentColumns = ["id"],
            childColumns = ["operationId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["operationId"]),
        Index(value = ["productId"])
    ]
)
data class PurchaseLineEntity(
    @PrimaryKey val id: String,
    val operationId: String,
    val productId: String,
    val quantityMilli: Long,
    val unitPriceMinor: Long,
    val lineTotalMinor: Long
)
