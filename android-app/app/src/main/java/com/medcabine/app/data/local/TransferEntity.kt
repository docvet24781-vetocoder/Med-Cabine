package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "workspace_transfers",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceWorkspaceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["destinationWorkspaceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["sourceWorkspaceId", "sourceOperationId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["destinationWorkspaceId", "destinationOperationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["sourceOperationId"], unique = true),
        Index(value = ["destinationOperationId"], unique = true),
        Index(value = ["sourceWorkspaceId", "sourceOperationId"]),
        Index(value = ["destinationWorkspaceId", "destinationOperationId"]),
        Index(value = ["sourceWorkspaceId", "occurredAt"]),
        Index(value = ["destinationWorkspaceId", "occurredAt"])
    ]
)
data class TransferEntity(
    @PrimaryKey val id: String,
    val sourceWorkspaceId: String,
    val destinationWorkspaceId: String,
    val sourceOperationId: String,
    val destinationOperationId: String,
    val amountMinor: Long,
    val occurredAt: Long,
    val createdAt: Long,
    val note: String?
)
