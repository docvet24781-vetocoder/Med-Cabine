package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey

@Entity(
    tableName = "sale_drafts",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class SaleDraftEntity(
    @androidx.room.PrimaryKey val workspaceId: String,
    val requestId: String,
    val customerName: String,
    val note: String,
    val linesPayload: String,
    val updatedAt: Long
)
