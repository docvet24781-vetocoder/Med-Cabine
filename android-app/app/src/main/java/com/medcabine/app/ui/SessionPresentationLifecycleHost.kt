package com.medcabine.app.ui

import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * Application-session lifecycle presented to Compose collectors.
 *
 * It mirrors the currently attached Activity, but can be paused independently
 * before database quiescence. It never owns or cancels coroutine Jobs.
 */
class SessionPresentationLifecycleHost : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    private var activityOwner: LifecycleOwner? = null
    private var activityObserver: LifecycleEventObserver? = null
    private var pausedForQuiescence = false
    private var resumeOnNextAttach = false

    override val lifecycle: Lifecycle
        get() = registry

    @MainThread
    fun attach(owner: LifecycleOwner) {
        if (activityOwner === owner) {
            synchronize()
            return
        }
        detachCurrent()
        if (resumeOnNextAttach) {
            pausedForQuiescence = false
            resumeOnNextAttach = false
        }
        activityOwner = owner
        val observer = LifecycleEventObserver { _, _ -> synchronize() }
        activityObserver = observer
        owner.lifecycle.addObserver(observer)
        synchronize()
    }

    @MainThread
    fun detach(owner: LifecycleOwner) {
        if (activityOwner !== owner) return
        detachCurrent()
        // Keep the session host in CREATED across configuration changes.
        registry.currentState = Lifecycle.State.CREATED
    }

    /** Stop every Compose collectAsStateWithLifecycle collector using this owner. */
    @MainThread
    fun pauseForQuiescence() {
        pausedForQuiescence = true
        resumeOnNextAttach = false
        synchronize()
    }

    /** Resume presentation only after an aborted quiescence has safely drained. */
    @MainThread
    fun resumeAfterAbortedQuiescence() {
        pausedForQuiescence = false
        resumeOnNextAttach = false
        synchronize()
    }

    /**
     * Clear the old Activity ViewModelStore before recreation. ViewModel keys also
     * include the database generation, preventing accidental reuse of stale repos.
     */
    @MainThread
    fun recreateForDatabaseSessionReplacement() {
        resumeOnNextAttach = true
        val activity = activityOwner as? ComponentActivity ?: return
        activity.viewModelStore.clear()
        activity.recreate()
    }

    private fun synchronize() {
        val activityState = activityOwner?.lifecycle?.currentState ?: Lifecycle.State.CREATED
        // INITIALIZED and DESTROYED are not valid session-host endpoints: the host
        // survives Activity recreation and must never enter a terminal state.
        val stableActivityState = when (activityState) {
            Lifecycle.State.INITIALIZED, Lifecycle.State.DESTROYED -> Lifecycle.State.CREATED
            else -> activityState
        }
        val target = if (pausedForQuiescence && stableActivityState.isAtLeast(Lifecycle.State.STARTED)) {
            Lifecycle.State.CREATED
        } else {
            stableActivityState
        }
        registry.currentState = target
    }

    private fun detachCurrent() {
        val owner = activityOwner
        val observer = activityObserver
        if (owner != null && observer != null) owner.lifecycle.removeObserver(observer)
        activityOwner = null
        activityObserver = null
    }
}
