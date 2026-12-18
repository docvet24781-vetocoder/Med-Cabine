package com.medcabine.app

import android.app.Application
import com.medcabine.app.data.local.DatabaseSessionController
import com.medcabine.app.data.backup.RestoreWorkflow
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
    val restoreWorkflow: RestoreWorkflow by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        RestoreWorkflow.from(applicationContext, this)
    }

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
    /**
     * Runs the durable file transaction between Room close and validated Room reopen.
     * The file callback must be cancellation-safe and return only after a durable install
     * or a durable rollback. An uncertain callback outcome deliberately leaves the app
     * paused and the session controller fail-closed.
     */
    suspend fun replaceDatabaseSession(
        replaceFiles: suspend () -> com.medcabine.app.data.local.DatabaseReplacementOutcome,
        beforePublish: suspend (com.medcabine.app.data.local.DatabaseReplacementResult) -> Unit = {}
    ): com.medcabine.app.data.local.DatabaseReplacementResult {
        databaseSessionTransitionMutex.lock()
        try {
            beginDatabaseQuiescence()
            val result = databaseSessionController.replaceAfterQuiescence(
                replaceFiles = replaceFiles,
                beforePublish = beforePublish
            )
            // Both the installed database and a confirmed rollback get a fresh Room
            // generation. Rebind Compose/ViewModels only after validation succeeds.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                sessionPresentationLifecycleHost.recreateForDatabaseSessionReplacement()
            }
            return result
        } finally {
            databaseSessionTransitionMutex.unlock()
        }
    }

    /** Existing same-file handoff retained for callers that do not replace files. */
    suspend fun reopenDatabaseSession(): MedCabineDatabaseSession =
        replaceDatabaseSession(
            replaceFiles = {
                com.medcabine.app.data.local.DatabaseReplacementOutcome.Installed
            }
        ).session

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
