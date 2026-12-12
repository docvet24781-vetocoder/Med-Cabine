package com.medcabine.app.data.local

import android.content.Context
import androidx.room.useReaderConnection
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.DashboardRepository
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.WorkspaceRepository
import kotlinx.coroutines.sync.Mutex

/**
 * Owns the single production Room instance and the repositories bound to it.
 *
 * A replacement is permitted only after the application has stopped presentation,
 * closed admission and drained every operation/observation lease. A failed or
 * uncertain close/open leaves the controller permanently fail-closed for this process.
 */
internal data class DatabaseSessionDependencies(
    val openDatabase: (Context) -> MedCabineDatabase = { context ->
        MedCabineDatabaseFactory.create(context)
    },
    val closeDatabase: (MedCabineDatabase) -> Unit = { database ->
        database.close()
    },
    val validateDatabase: suspend (MedCabineDatabase) -> Unit = { database ->
        validateRoomDatabase(database)
    }
)

private suspend fun validateRoomDatabase(database: MedCabineDatabase) {
    database.useReaderConnection { reader ->
        reader.usePrepared("PRAGMA integrity_check") { statement ->
            check(statement.step()) { "Room integrity_check returned no result." }
            val result = statement.getText(0)
            check(result == "ok") { "Room integrity_check failed: $result" }
        }
        reader.usePrepared("PRAGMA foreign_key_check") { statement ->
            check(!statement.step()) { "Room database contains a foreign-key violation." }
        }
        reader.usePrepared("PRAGMA user_version") { statement ->
            check(statement.step()) { "Room database has no schema version." }
            val version = statement.getLong(0).toInt()
            check(version == 7) {
                "Room database schema version $version does not match expected version 7."
            }
        }
    }
}

class DatabaseSessionController internal constructor(
    context: Context,
    private val dependencies: DatabaseSessionDependencies = DatabaseSessionDependencies()
) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val transitionMutex = Mutex()

    private enum class ControllerState { UNINITIALIZED, ACTIVE, TRANSITIONING, FAILED }

    @Volatile
    private var activeSession: MedCabineDatabaseSession? = null
    private var controllerState = ControllerState.UNINITIALIZED

    fun currentSession(): MedCabineDatabaseSession = synchronized(lock) {
        when (controllerState) {
            ControllerState.UNINITIALIZED -> openSession(1L).also {
                activeSession = it
                controllerState = ControllerState.ACTIVE
            }
            ControllerState.ACTIVE -> checkNotNull(activeSession)
            ControllerState.TRANSITIONING ->
                error("Database session transition is in progress.")
            ControllerState.FAILED ->
                error("Database session is unavailable after an uncertain transition.")
        }
    }

    /**
     * Closes and reopens the same database name after the caller has paused presentation
     * and drained the old gate. No database file is copied, renamed or deleted.
     */
    suspend fun reopenAfterQuiescence(): MedCabineDatabaseSession {
        transitionMutex.lock()
        return try {
            val previous = synchronized(lock) {
                check(controllerState == ControllerState.ACTIVE) {
                    "Database session controller is not in the active state."
                }
                val current = checkNotNull(activeSession)
                val snapshot = current.operationGate.snapshot()
                check(snapshot.state == DatabaseOperationGate.State.QUIESCING) {
                    "Database admission must be stopped before Room can close."
                }
                check(snapshot.activeLeases == 0) {
                    "Database consumers must drain before Room can close."
                }
                controllerState = ControllerState.TRANSITIONING
                current
            }

            try {
                dependencies.closeDatabase(previous.database)
                previous.operationGate.markClosed()

                val nextGeneration = Math.addExact(previous.generation, 1L)
                val next = openValidatedSession(nextGeneration)

                synchronized(lock) {
                    activeSession = next
                    controllerState = ControllerState.ACTIVE
                }
                next
            } catch (failure: Throwable) {
                synchronized(lock) {
                    // The previous Room close or the new open/validation may have an
                    // uncertain outcome. Never republish the old graph or resume it.
                    controllerState = ControllerState.FAILED
                }
                throw failure
            }
        } finally {
            transitionMutex.unlock()
        }
    }

    private fun openSession(generation: Long): MedCabineDatabaseSession {
        val database = dependencies.openDatabase(appContext)
        return try {
            buildSession(generation, database)
        } catch (failure: Throwable) {
            closeAfterConstructionFailure(database, failure)
            throw failure
        }
    }

    private suspend fun openValidatedSession(generation: Long): MedCabineDatabaseSession {
        val database = MedCabineDatabaseFactory.create(appContext)
        return try {
            dependencies.validateDatabase(database)
            buildSession(generation, database)
        } catch (failure: Throwable) {
            closeAfterConstructionFailure(database, failure)
            throw failure
        }
    }

    private fun buildSession(
        generation: Long,
        database: MedCabineDatabase
    ): MedCabineDatabaseSession {
        val operationGate = DatabaseOperationGate(generation)
        val operationRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao(),
            operationGate = operationGate
        )
        return MedCabineDatabaseSession(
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
    }

    private fun closeAfterConstructionFailure(
        database: MedCabineDatabase,
        failure: Throwable
    ) {
        try {
            dependencies.closeDatabase(database)
        } catch (cleanupFailure: Throwable) {
            failure.addSuppressed(cleanupFailure)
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
