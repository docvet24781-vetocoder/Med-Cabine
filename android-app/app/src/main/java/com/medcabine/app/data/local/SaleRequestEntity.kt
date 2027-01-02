package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "sale_requests",
    primaryKeys = ["workspaceId", "requestId"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["workspaceId", "id"],
            childColumns = ["workspaceId", "operationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["workspaceId", "operationId"], unique = true)]
)
data class SaleRequestEntity(
    val workspaceId: String,
    val requestId: String,
    val operationId: String,
    val payloadFingerprint: String,
    val customerName: String?
)
