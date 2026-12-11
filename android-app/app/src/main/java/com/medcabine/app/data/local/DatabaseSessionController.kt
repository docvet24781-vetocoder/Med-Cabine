package com.medcabine.app.data.local

import android.content.Context
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.DashboardRepository
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.WorkspaceRepository

/**
 * Owns the single production Room instance and the repositories bound to it.
 * Closing/replacing the database remains blocked until every repository is guarded
 * and UI-owned Flow collectors can be explicitly stopped and drained.
 */
class DatabaseSessionController(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    private var activeSession: MedCabineDatabaseSession? = null

    fun currentSession(): MedCabineDatabaseSession {
        activeSession?.let { return it }
        return synchronized(lock) {
            activeSession ?: openSession().also { activeSession = it }
        }
    }

    private fun openSession(): MedCabineDatabaseSession {
        val database = MedCabineDatabaseFactory.create(appContext)
        return try {
            val generation = 1L
            val operationGate = DatabaseOperationGate(generation)
            val operationRepository = OperationRepository(
                database = database,
                operationDao = database.operationDao(),
                productDao = database.productDao(),
                operationGate = operationGate
            )
            MedCabineDatabaseSession(
                generation = generation,
                database = database,
                operationGate = operationGate,
                workspaceRepository = WorkspaceRepository(
                    workspaceDao = database.workspaceDao(),
                    operationGate = operationGate
                ),
                catalogueRepository = CatalogueRepository(
                    database = database,
                    productDao = database.productDao(),
                    productCodeDao = database.productCodeDao(),
                    operationGate = operationGate
                ),
                operationRepository = operationRepository,
                dashboardRepository = DashboardRepository(
                    operationDao = database.operationDao(),
                    operationGate = operationGate
                )
            )
        } catch (failure: Throwable) {
            try {
                database.close()
            } catch (cleanupFailure: Throwable) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
    }
}

/** Immutable object graph for one open Room generation. */
data class MedCabineDatabaseSession internal constructor(
    val generation: Long,
    val database: MedCabineDatabase,
    val operationGate: DatabaseOperationGate,
    val workspaceRepository: WorkspaceRepository,
    val catalogueRepository: CatalogueRepository,
    val operationRepository: OperationRepository,
    val dashboardRepository: DashboardRepository
)
