package com.medcabine.app

import android.app.Application
import com.medcabine.app.data.local.DatabaseSessionController
import com.medcabine.app.data.local.MedCabineDatabaseSession
import com.medcabine.app.ui.SessionPresentationLifecycleHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

class MedCabineApplication : Application() {
    val databaseSessionController: DatabaseSessionController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DatabaseSessionController(applicationContext)
    }
    val sessionPresentationLifecycleHost: SessionPresentationLifecycleHost by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SessionPresentationLifecycleHost()
    }
    private val databaseSessionTransitionMutex = Mutex()

    /** Stop UI Flow collectors first, then wait until every database lease drains. */
    suspend fun beginDatabaseQuiescence() {
        withContext(Dispatchers.Main.immediate) {
            sessionPresentationLifecycleHost.pauseForQuiescence()
        }
        databaseSessionController.currentSession().operationGate.awaitQuiescence()
    }

    /**
     * Controlled same-file Room handoff. The new repository graph is published only
     * after schema, integrity and foreign-key validation; the old Activity ViewModels
     * are cleared before the Activity is recreated against the new generation.
     */
    suspend fun reopenDatabaseSession(): MedCabineDatabaseSession {
        databaseSessionTransitionMutex.lock()
        try {
            beginDatabaseQuiescence()
            val next = databaseSessionController.reopenAfterQuiescence()
            // Once the new graph is published, UI rebinding must complete even if
            // the initiating caller is cancelled.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                sessionPresentationLifecycleHost.recreateForDatabaseSessionReplacement()
            }
            return next
        } finally {
            databaseSessionTransitionMutex.unlock()
        }
    }

    /** Resume only after every lease from the aborted pre-close attempt has drained. */
    suspend fun abortDatabaseQuiescence() {
        databaseSessionTransitionMutex.lock()
        try {
            val gate = databaseSessionController.currentSession().operationGate
            gate.awaitQuiescence()
            gate.resumeAfterAbortedQuiescence()
            withContext(Dispatchers.Main.immediate) {
                sessionPresentationLifecycleHost.resumeAfterAbortedQuiescence()
            }
        } finally {
            databaseSessionTransitionMutex.unlock()
        }
    }
}
