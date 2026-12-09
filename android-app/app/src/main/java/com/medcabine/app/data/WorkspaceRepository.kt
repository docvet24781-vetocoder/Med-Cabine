package com.medcabine.app.data

import com.medcabine.app.data.local.WorkspaceDao
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class WorkspaceRepository(
    private val workspaceDao: WorkspaceDao,
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeActive(): Flow<List<WorkspaceEntity>> = workspaceDao.observeActive()

    suspend fun createWorkspace(rawName: String): WorkspaceEntity {
        val name = WorkspaceNamePolicy.normalize(rawName)
        val timestamp = now()
        val workspace = WorkspaceEntity(
            id = UUID.randomUUID().toString(),
            name = name,
            iconKey = "wallet",
            colorKey = "emerald",
            currencyCode = "DZD",
            createdAt = timestamp,
            updatedAt = timestamp
        )
        workspaceDao.insert(workspace)
        return workspace
    }

    suspend fun archiveWorkspace(id: String) {
        workspaceDao.archive(id = id, updatedAt = now())
    }
}
