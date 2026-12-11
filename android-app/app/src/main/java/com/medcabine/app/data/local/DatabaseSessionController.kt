package com.medcabine.app.data.local

import android.content.Context
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.DashboardRepository
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.WorkspaceRepository

/**
 * Owns the single production Room instance and the repositories bound to it.
 *
 * The controller is intentionally application-scoped. Activity recreation must reuse
 * this session rather than opening a second Room instance while retained ViewModels
 * still reference repositories from the previous Activity.
 *
 * Closing/replacing the database is deliberately not supported yet. That capability
 * will be added only after operation admission, Flow cancellation and quiescence are
 * coordinated and covered by lifecycle tests.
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
            val operationRepository = OperationRepository(
                database = database,
                operationDao = database.operationDao(),
                productDao = database.productDao()
            )
            MedCabineDatabaseSession(
                generation = 1L,
                database = database,
                workspaceRepository = WorkspaceRepository(database.workspaceDao()),
                catalogueRepository = CatalogueRepository(
                    database = database,
                    productDao = database.productDao(),
                    productCodeDao = database.productCodeDao()
                ),
                operationRepository = operationRepository,
                dashboardRepository = DashboardRepository(database.operationDao())
            )
        } catch (failure: Throwable) {
            database.close()
            throw failure
        }
    }
}

/**
 * Immutable object graph for one open Room generation.
 * A future replacement must publish a new instance, never mutate this graph in place.
 */
data class MedCabineDatabaseSession internal constructor(
    val generation: Long,
    val database: MedCabineDatabase,
    val workspaceRepository: WorkspaceRepository,
    val catalogueRepository: CatalogueRepository,
    val operationRepository: OperationRepository,
    val dashboardRepository: DashboardRepository
)
