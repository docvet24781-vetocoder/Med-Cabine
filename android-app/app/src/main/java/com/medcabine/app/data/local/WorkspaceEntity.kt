package com.medcabine.app.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "workspaces",
    indices = [Index(value = ["isArchived", "updatedAt"])]
)
data class WorkspaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val iconKey: String,
    val colorKey: String,
    val currencyCode: String,
    val createdAt: Long,
    val updatedAt: Long,
    val isArchived: Boolean = false
)
