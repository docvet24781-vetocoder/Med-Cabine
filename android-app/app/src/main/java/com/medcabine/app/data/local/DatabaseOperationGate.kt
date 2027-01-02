package com.medcabine.app.data.local

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * Admission and drain barrier for one immutable Room session generation.
 *
 * The gate deliberately does not cancel coroutine Jobs. The application session host
 * must stop UI-owned Flow collectors explicitly before awaiting quiescence.
 */
class DatabaseOperationGate(val generation: Long) {
    init {
        require(generation > 0L) { "Database session generation must be positive." }
    }

    enum class State { OPEN, QUIESCING, CLOSED }

    data class Snapshot(
        val generation: Long,
        val state: State,
        val activeOperations: Int,
        val activeObservations: Int
    ) {
        val activeLeases: Int
            get() = activeOperations + activeObservations
    }

    private enum class LeaseKind { OPERATION, OBSERVATION }

    private val lock = Any()
    private var state = State.OPEN
    private var activeOperations = 0
    private var activeObservations = 0
    private var drained = CompletableDeferred(Unit)

    fun acquireOperation(expectedGeneration: Long = generation): Lease =
        acquire(expectedGeneration, LeaseKind.OPERATION)

    fun acquireObservation(expectedGeneration: Long = generation): Lease =
        acquire(expectedGeneration, LeaseKind.OBSERVATION)

    /**
     * Acquires an operation lease for the entire suspend block. Cancellation and
     * exceptions release the lease before control returns to the caller.
     */
    suspend fun <T> withOperation(
        expectedGeneration: Long = generation,
        block: suspend () -> T
    ): T {
        val lease = acquireOperation(expectedGeneration)
        try {
            return block()
        } finally {
            lease.close()
        }
    }

    /**
     * Acquires an observation lease per collection, not when the Flow is created.
     * The lease is retained until collection completes or is cancelled.
     */
    fun <T> observe(
        upstream: Flow<T>,
        expectedGeneration: Long = generation
    ): Flow<T> = flow {
        val lease = acquireObservation(expectedGeneration)
        try {
            emitAll(upstream)
        } finally {
            lease.close()
        }
    }

    /**
     * Stops new admissions and suspends until every operation and observation lease
     * has been released. It never cancels collectors or finite operations itself.
     */
    suspend fun awaitQuiescence() {
        val pending = synchronized(lock) {
            if (state == State.CLOSED) return
            if (state == State.OPEN) state = State.QUIESCING
            if (activeOperations == 0 && activeObservations == 0) null else drained
        }
        pending?.await()
    }

    /**
     * Reopens admission after an aborted quiescence, but only after all old leases
     * have drained. A timed-out caller must not resume while consumers remain active.
     */
    fun resumeAfterAbortedQuiescence() {
        synchronized(lock) {
            if (state == State.OPEN) return
            check(state == State.QUIESCING) { "Database session cannot resume from $state." }
            check(activeOperations == 0 && activeObservations == 0) {
                "Database consumers must drain before admission can resume."
            }
            state = State.OPEN
        }
    }

    /**
     * Marks the gate closed only after the caller has awaited complete quiescence
     * and has closed the Room instance. This method does not close Room itself.
     */
    fun markClosed() {
        synchronized(lock) {
            if (state == State.CLOSED) return
            check(state == State.QUIESCING) { "Database session must be quiescing before close." }
            check(activeOperations == 0 && activeObservations == 0) {
                "Database consumers are still active."
            }
            state = State.CLOSED
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(generation, state, activeOperations, activeObservations)
    }

    private fun acquire(expectedGeneration: Long, kind: LeaseKind): Lease {
        synchronized(lock) {
            check(expectedGeneration == generation) {
                "Stale database session generation: expected $generation, received $expectedGeneration."
            }
            check(state == State.OPEN) {
                "Database session is not accepting new consumers ($state)."
            }

            if (activeOperations == 0 && activeObservations == 0) {
                drained = CompletableDeferred()
            }

            when (kind) {
                LeaseKind.OPERATION -> activeOperations++
                LeaseKind.OBSERVATION -> activeObservations++
            }
        }

        return Lease { release(kind) }
    }

    private fun release(kind: LeaseKind) {
        val completedSignal = synchronized(lock) {
            when (kind) {
                LeaseKind.OPERATION -> {
                    check(activeOperations > 0) { "Operation lease underflow." }
                    activeOperations--
                }
                LeaseKind.OBSERVATION -> {
                    check(activeObservations > 0) { "Observation lease underflow." }
                    activeObservations--
                }
            }
            if (activeOperations == 0 && activeObservations == 0) drained else null
        }

        completedSignal?.complete(Unit)
    }

    class Lease internal constructor(
        private val release: () -> Unit
    ) : AutoCloseable {
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }
}
