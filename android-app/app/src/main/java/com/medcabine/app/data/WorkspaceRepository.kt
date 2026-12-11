package com.medcabine.app.data

import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.WorkspaceDao
import com.medcabine.app.data.local.WorkspaceEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class WorkspaceRepository(
    private val workspaceDao: WorkspaceDao,
    private val operationGate: DatabaseOperationGate = DatabaseOperationGate(1L),
    private val now: () -> Long = System::currentTimeMillis
) {
    fun observeActive(): Flow<List<WorkspaceEntity>> =
        operationGate.observe(workspaceDao.observeActive())

    suspend fun createWorkspace(rawName: String): WorkspaceEntity =
        operationGate.withOperation {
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
            workspace
        }

    suspend fun archiveWorkspace(id: String) {
        operationGate.withOperation {
            workspaceDao.archive(id = id, updatedAt = now())
        }
    }
}
