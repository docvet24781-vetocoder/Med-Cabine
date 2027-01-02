package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "operations",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["workspaceId", "occurredAt"]),
        Index(value = ["workspaceId", "operationType", "occurredAt"]),
        Index(value = ["workspaceId", "id"], unique = true)
    ]
)
data class OperationEntity(
    @PrimaryKey val id: String,
    val workspaceId: String,
    val operationType: String,
    val amountMinor: Long,
    val occurredAt: Long,
    val createdAt: Long,
    val note: String?,
    val isVoided: Boolean = false,
    val supplierName: String? = null
)
