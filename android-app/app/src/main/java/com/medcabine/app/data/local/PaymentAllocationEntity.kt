package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "payment_allocations",
    foreignKeys = [
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "paymentOperationId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "purchaseOperationId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["workspaceId", "paymentOperationId"]),
        Index(value = ["workspaceId", "purchaseOperationId"])
    ]
)
data class PaymentAllocationEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val paymentOperationId: String,
    val purchaseOperationId: String,
    val amountMinor: Long
)
