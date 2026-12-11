package com.medcabine.app

import android.app.Application
import com.medcabine.app.data.local.DatabaseSessionController
import com.medcabine.app.ui.SessionPresentationLifecycleHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MedCabineApplication : Application() {
    val databaseSessionController: DatabaseSessionController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DatabaseSessionController(applicationContext)
    }
    val sessionPresentationLifecycleHost: SessionPresentationLifecycleHost by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SessionPresentationLifecycleHost()
    }

    /** Stop UI Flow collectors first, then wait until every database lease drains. */
    suspend fun beginDatabaseQuiescence() {
        withContext(Dispatchers.Main.immediate) {
            sessionPresentationLifecycleHost.pauseForQuiescence()
        }
        databaseSessionController.currentSession().operationGate.awaitQuiescence()
    }

    /** Resume only after every lease from the aborted attempt has drained. */
    suspend fun abortDatabaseQuiescence() {
        val gate = databaseSessionController.currentSession().operationGate
        gate.awaitQuiescence()
        gate.resumeAfterAbortedQuiescence()
        withContext(Dispatchers.Main.immediate) {
            sessionPresentationLifecycleHost.resumeAfterAbortedQuiescence()
        }
    }
}
