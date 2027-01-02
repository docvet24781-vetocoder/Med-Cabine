package com.medcabine.app.data.local

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseOperationGateTest {
    @Test
    fun tracksOperationAndObservationLeasesAndClosesEachLeaseOnlyOnce() {
        val gate = DatabaseOperationGate(generation = 3L)
        val operation = gate.acquireOperation()
        val observation = gate.acquireObservation()

        assertEquals(1, gate.snapshot().activeOperations)
        assertEquals(1, gate.snapshot().activeObservations)
        assertEquals(2, gate.snapshot().activeLeases)

        operation.close()
        operation.close()
        observation.close()
        observation.close()

        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun quiescenceStopsAdmissionAndWaitsForExistingLeases(): Unit = runBlocking {
        val gate = DatabaseOperationGate(generation = 4L)
        val lease = gate.acquireOperation()
        val quiesced = async { gate.awaitQuiescence() }

        yield()
        assertFalse(quiesced.isCompleted)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        assertThrows(IllegalStateException::class.java) { gate.acquireOperation() }
        assertThrows(IllegalStateException::class.java) { gate.acquireObservation() }

        lease.close()
        withTimeout(1_000) { quiesced.await() }
        assertEquals(0, gate.snapshot().activeLeases)
        gate.markClosed()
        assertEquals(DatabaseOperationGate.State.CLOSED, gate.snapshot().state)
        assertThrows(IllegalStateException::class.java) { gate.acquireOperation() }
        Unit
    }

    @Test
    fun operationLeaseIsReleasedWhenBlockThrows() = runBlocking {
        val gate = DatabaseOperationGate(generation = 5L)

        val result = runCatching {
            gate.withOperation {
                assertEquals(1, gate.snapshot().activeOperations)
                error("simulated repository failure")
            }
        }

        assertTrue(result.isFailure)
        assertEquals(0, gate.snapshot().activeOperations)
        gate.awaitQuiescence()
    }

    @Test
    fun operationLeaseIsReleasedWhenCallerIsCancelled() = runBlocking {
        val gate = DatabaseOperationGate(generation = 6L)
        val entered = CompletableDeferred<Unit>()
        val operation = launch {
            gate.withOperation {
                entered.complete(Unit)
                awaitCancellation()
            }
        }

        withTimeout(1_000) { entered.await() }
        assertEquals(1, gate.snapshot().activeOperations)

        operation.cancelAndJoin()
        assertEquals(0, gate.snapshot().activeOperations)
        withTimeout(1_000) { gate.awaitQuiescence() }
    }

    @Test
    fun observationLeaseStartsOnCollectionAndEndsOnCancellation() = runBlocking {
        val gate = DatabaseOperationGate(generation = 7L)
        val source = flow<Int> {
            emit(1)
            awaitCancellation()
        }
        val guarded = gate.observe(source)

        assertEquals(0, gate.snapshot().activeObservations)
        val collector = launch { guarded.collect() }
        withTimeout(1_000) {
            while (gate.snapshot().activeObservations != 1) yield()
        }

        val quiesced = async { gate.awaitQuiescence() }
        yield()
        assertFalse(quiesced.isCompleted)
        assertEquals(1, gate.snapshot().activeObservations)

        collector.cancelAndJoin()
        withTimeout(1_000) { quiesced.await() }
        assertEquals(0, gate.snapshot().activeObservations)
    }

    @Test
    fun abortedQuiescenceCanResumeOnlyAfterAllLeasesDrainAndRejectsStaleGeneration() {
        val gate = DatabaseOperationGate(generation = 8L)
        assertThrows(IllegalStateException::class.java) {
            gate.acquireOperation(expectedGeneration = 9L)
        }

        val lease = gate.acquireOperation()
        runBlocking {
            val waiting = async { gate.awaitQuiescence() }
            yield()
            assertFalse(waiting.isCompleted)
            assertThrows(IllegalStateException::class.java) {
                gate.resumeAfterAbortedQuiescence()
            }
            lease.close()
            withTimeout(1_000) { waiting.await() }
        }

        gate.resumeAfterAbortedQuiescence()
        gate.resumeAfterAbortedQuiescence()
        assertEquals(DatabaseOperationGate.State.OPEN, gate.snapshot().state)
        gate.acquireOperation().close()
    }

    @Test
    fun completedQuiescenceAndCloseTransitionsAreIdempotent() = runBlocking {
        val gate = DatabaseOperationGate(generation = 9L)

        gate.awaitQuiescence()
        gate.awaitQuiescence()
        gate.markClosed()
        gate.markClosed()
        gate.awaitQuiescence()

        assertEquals(DatabaseOperationGate.State.CLOSED, gate.snapshot().state)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun quiescenceTimeoutKeepsGateClosedToAdmissionUntilConsumersDrain() = runBlocking {
        val gate = DatabaseOperationGate(generation = 10L)
        val lease = gate.acquireOperation()

        val completed = withTimeoutOrNull(25) {
            gate.awaitQuiescence()
            true
        } ?: false

        assertFalse(completed)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        assertEquals(1, gate.snapshot().activeOperations)
        assertThrows(IllegalStateException::class.java) { gate.acquireOperation() }
        assertThrows(IllegalStateException::class.java) { gate.markClosed() }

        lease.close()
        withTimeout(1_000) { gate.awaitQuiescence() }
        gate.resumeAfterAbortedQuiescence()
        assertEquals(DatabaseOperationGate.State.OPEN, gate.snapshot().state)
        gate.acquireOperation().close()
    }

    @Test
    fun cancellingQuiescenceWaiterDoesNotResumeAdmissionOrReleaseActiveLease() = runBlocking {
        val gate = DatabaseOperationGate(generation = 11L)
        val lease = gate.acquireObservation()
        val waiter = launch { gate.awaitQuiescence() }

        withTimeout(1_000) {
            while (gate.snapshot().state != DatabaseOperationGate.State.QUIESCING) yield()
        }
        waiter.cancelAndJoin()

        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        assertEquals(1, gate.snapshot().activeObservations)
        assertThrows(IllegalStateException::class.java) { gate.acquireOperation() }

        lease.close()
        withTimeout(1_000) { gate.awaitQuiescence() }
        gate.resumeAfterAbortedQuiescence()
        assertEquals(DatabaseOperationGate.State.OPEN, gate.snapshot().state)
    }

    @Test
    fun quiescenceWaitsForBothOperationAndObservationLeases() = runBlocking {
        val gate = DatabaseOperationGate(generation = 12L)
        val operationEntered = CompletableDeferred<Unit>()
        val operation = launch {
            gate.withOperation {
                operationEntered.complete(Unit)
                awaitCancellation()
            }
        }
        val collector = launch {
            gate.observe(flow<Int> { awaitCancellation() }).collect()
        }

        withTimeout(1_000) { operationEntered.await() }
        withTimeout(1_000) {
            while (gate.snapshot().activeObservations != 1) yield()
        }
        assertEquals(1, gate.snapshot().activeOperations)
        assertEquals(1, gate.snapshot().activeObservations)

        val quiescence = async { gate.awaitQuiescence() }
        yield()
        assertFalse(quiescence.isCompleted)

        operation.cancelAndJoin()
        collector.cancelAndJoin()
        withTimeout(1_000) { quiescence.await() }
        assertEquals(0, gate.snapshot().activeOperations)
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }

    @Test
    fun observationLeaseIsReleasedAfterNormalUpstreamCompletion() = runBlocking {
        val gate = DatabaseOperationGate(generation = 13L)
        val observed = mutableListOf<Int>()
        val guarded = gate.observe(flow {
            emit(1)
            emit(2)
        })

        assertEquals(0, gate.snapshot().activeObservations)
        guarded.collect { observed += it }

        assertEquals(listOf(1, 2), observed)
        assertEquals(0, gate.snapshot().activeObservations)
        withTimeout(1_000) { gate.awaitQuiescence() }
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }

    @Test
    fun observationLeaseIsReleasedWhenUpstreamCollectionThrows() = runBlocking {
        val gate = DatabaseOperationGate(generation = 14L)
        val expected = IllegalStateException("observation failed")
        val guarded = gate.observe(flow<Int> {
            emit(1)
            throw expected
        })

        val actual = runCatching { guarded.collect() }.exceptionOrNull()

        assertTrue("upstream exception must propagate unchanged", actual === expected)
        assertEquals(0, gate.snapshot().activeObservations)
        withTimeout(1_000) { gate.awaitQuiescence() }
        assertEquals(0, gate.snapshot().activeLeases)
    }


    @Test
    fun cancellingOneQuiescenceWaiterDoesNotCancelOtherWaiters() = runBlocking {
        val gate = DatabaseOperationGate(generation = 15L)
        val lease = gate.acquireOperation()
        val firstWaiter = launch { gate.awaitQuiescence() }
        val secondWaiter = async { gate.awaitQuiescence() }

        withTimeout(1_000) {
            while (gate.snapshot().state != DatabaseOperationGate.State.QUIESCING) yield()
        }
        firstWaiter.cancelAndJoin()

        assertTrue("the remaining waiter must still be blocked by the active lease", !secondWaiter.isCompleted)
        assertEquals(1, gate.snapshot().activeOperations)

        lease.close()
        withTimeout(1_000) { secondWaiter.await() }

        assertEquals(0, gate.snapshot().activeLeases)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun concurrentAdmissionAndQuiescenceHaveSingleAtomicBoundary() = runBlocking {
        val gate = DatabaseOperationGate(generation = 16L)
        val start = CompletableDeferred<Unit>()
        val acceptedLeases = java.util.concurrent.ConcurrentLinkedQueue<DatabaseOperationGate.Lease>()
        val accepted = java.util.concurrent.atomic.AtomicInteger()
        val rejected = java.util.concurrent.atomic.AtomicInteger()

        val admissions = (0 until 64).map {
            async(Dispatchers.Default) {
                start.await()
                try {
                    val lease = gate.acquireOperation()
                    acceptedLeases.add(lease)
                    accepted.incrementAndGet()
                } catch (_: IllegalStateException) {
                    rejected.incrementAndGet()
                }
            }
        }
        val quiescence = async(Dispatchers.Default) {
            start.await()
            gate.awaitQuiescence()
        }

        start.complete(Unit)
        withTimeout(2_000) { admissions.awaitAll() }

        assertEquals(64, accepted.get() + rejected.get())
        assertEquals(accepted.get(), acceptedLeases.size)
        assertEquals(accepted.get(), gate.snapshot().activeOperations)
        withTimeout(2_000) {
            while (gate.snapshot().state != DatabaseOperationGate.State.QUIESCING) yield()
        }
        // The quiescence coroutine is dispatched independently; wait for its
        // state transition instead of racing the scheduler with an immediate read.
        withTimeout(2_000) {
            while (gate.snapshot().state != DatabaseOperationGate.State.QUIESCING) yield()
        }
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)

        acceptedLeases.forEach { it.close() }
        withTimeout(2_000) { quiescence.await() }

        assertEquals(0, gate.snapshot().activeLeases)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun concurrentCloseCallsReleaseOneLeaseExactlyOnceWhileQuiescenceWaits() = runBlocking {
        repeat(32) { iteration ->
            val gate = DatabaseOperationGate(generation = 64L + iteration)
            val lease = gate.acquireOperation()
            val start = CompletableDeferred<Unit>()

            val closers = (0 until 64).map {
                async(Dispatchers.Default) {
                    start.await()
                    repeat(32) { lease.close() }
                }
            }
            val quiescence = async(Dispatchers.Default) {
                start.await()
                gate.awaitQuiescence()
            }

            start.complete(Unit)
            withTimeout(2_000) { closers.awaitAll() }
            withTimeout(2_000) { quiescence.await() }

            assertEquals("one lease must be released exactly once (iteration $iteration)", 0, gate.snapshot().activeLeases)
            assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        }
    }

    @Test
    fun concurrentResumeAndCloseAllowExactlyOneTerminalTransition() = runBlocking {
        repeat(32) { iteration ->
            val gate = DatabaseOperationGate(generation = 17L + iteration)
            gate.awaitQuiescence()

            val start = CompletableDeferred<Unit>()
            val resume = async(Dispatchers.Default) {
                start.await()
                runCatching { gate.resumeAfterAbortedQuiescence() }
            }
            val close = async(Dispatchers.Default) {
                start.await()
                runCatching { gate.markClosed() }
            }

            start.complete(Unit)
            val outcomes = withTimeout(2_000) { listOf(resume.await(), close.await()) }
            val resumeResult = outcomes[0]
            val closeResult = outcomes[1]

            assertEquals(
                "exactly one terminal transition must win (iteration $iteration)",
                1,
                outcomes.count { it.isSuccess }
            )
            val expectedState = if (resumeResult.isSuccess) {
                assertTrue(
                    "close may lose only because resume already reopened the gate",
                    closeResult.exceptionOrNull() is IllegalStateException &&
                        closeResult.exceptionOrNull()?.message ==
                        "Database session must be quiescing before close."
                )
                DatabaseOperationGate.State.OPEN
            } else {
                assertTrue(
                    "resume may lose only because close already closed the gate",
                    resumeResult.exceptionOrNull() is IllegalStateException &&
                        resumeResult.exceptionOrNull()?.message ==
                        "Database session cannot resume from CLOSED."
                )
                DatabaseOperationGate.State.CLOSED
            }
            assertEquals(expectedState, gate.snapshot().state)
            assertEquals(0, gate.snapshot().activeLeases)
        }
    }


    @Test
    fun downstreamCollectorFailureReleasesObservationLeaseAndPropagatesUnchanged() = runBlocking {
        val gate = DatabaseOperationGate(generation = 65L)
        val expected = IllegalStateException("downstream collector failed")
        val guarded = gate.observe(flow {
            emit(1)
            emit(2)
        })

        val actual = runCatching {
            guarded.collect {
                assertEquals(1, gate.snapshot().activeObservations)
                throw expected
            }
        }.exceptionOrNull()

        assertTrue("downstream exception must propagate unchanged", actual === expected)
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
        withTimeout(1_000) { gate.awaitQuiescence() }
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun concurrentFlowCollectorsHoldIndependentObservationLeases() = runBlocking {
        val gate = DatabaseOperationGate(generation = 66L)
        val collectorStarted = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val nextCollector = java.util.concurrent.atomic.AtomicInteger(0)
        val guarded = gate.observe(flow<Unit> {
            val index = nextCollector.getAndIncrement()
            collectorStarted[index].complete(Unit)
            awaitCancellation()
        })

        val first = launch { guarded.collect() }
        val second = launch { guarded.collect() }
        withTimeout(1_000) {
            collectorStarted.forEach { it.await() }
        }

        assertEquals(2, gate.snapshot().activeObservations)
        val quiescence = async { gate.awaitQuiescence() }
        yield()
        assertFalse("quiescence must wait for both independent collectors", quiescence.isCompleted)

        first.cancelAndJoin()
        assertEquals(
            "cancelling one collector must release only its own lease",
            1,
            gate.snapshot().activeObservations
        )
        assertFalse("the remaining collector must keep quiescence pending", quiescence.isCompleted)

        second.cancelAndJoin()
        withTimeout(1_000) { quiescence.await() }
        assertEquals(0, gate.snapshot().activeLeases)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun observationCollectionRejectsStaleGenerationAndQuiescingAdmissionBeforeUpstreamStarts() = runBlocking {
        val gate = DatabaseOperationGate(generation = 67L)
        val upstreamStarts = java.util.concurrent.atomic.AtomicInteger(0)
        val source = flow {
            upstreamStarts.incrementAndGet()
            emit(1)
        }
        val staleGenerationFlow = gate.observe(source, expectedGeneration = 68L)

        val staleResult = runCatching { staleGenerationFlow.collect() }
        assertTrue("stale observation generation must be rejected", staleResult.isFailure)
        assertEquals(
            "Stale database session generation: expected 67, received 68.",
            staleResult.exceptionOrNull()?.message
        )
        assertEquals("stale collection must not start upstream", 0, upstreamStarts.get())
        assertEquals(0, gate.snapshot().activeLeases)

        gate.awaitQuiescence()
        val admissionClosedFlow = gate.observe(source)
        val closedAdmissionResult = runCatching { admissionClosedFlow.collect() }

        assertTrue("quiescing gate must reject new observation collection", closedAdmissionResult.isFailure)
        assertEquals(
            "Database session is not accepting new consumers (QUIESCING).",
            closedAdmissionResult.exceptionOrNull()?.message
        )
        assertEquals("rejected collection must not start upstream", 0, upstreamStarts.get())
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun upstreamCancellationExceptionReleasesObservationLeaseAndPropagatesUnchanged() = runBlocking {
        val gate = DatabaseOperationGate(generation = 68L)
        val expected = kotlinx.coroutines.CancellationException("upstream collection cancelled")
        val guarded = gate.observe(flow<Int> {
            emit(1)
            throw expected
        })
        val observed = mutableListOf<Int>()

        val actual = runCatching {
            guarded.collect { value ->
                observed += value
                assertEquals(1, gate.snapshot().activeObservations)
            }
        }.exceptionOrNull()

        assertEquals(listOf(1), observed)
        assertTrue("upstream cancellation must propagate unchanged", actual === expected)
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
        withTimeout(1_000) { gate.awaitQuiescence() }
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun cancellingObservationDuringQuiescenceDrainsLeaseAndAllowsSafeResume() = runBlocking {
        val gate = DatabaseOperationGate(generation = 69L)
        val collector = launch {
            gate.observe(flow<Int> {
                emit(1)
                awaitCancellation()
            }).collect()
        }

        withTimeout(1_000) {
            while (gate.snapshot().activeObservations != 1) yield()
        }
        val quiescence = async { gate.awaitQuiescence() }
        withTimeout(1_000) {
            while (gate.snapshot().state != DatabaseOperationGate.State.QUIESCING) yield()
        }

        assertFalse(quiescence.isCompleted)
        assertEquals(1, gate.snapshot().activeObservations)
        collector.cancelAndJoin()
        withTimeout(1_000) { quiescence.await() }

        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
        gate.resumeAfterAbortedQuiescence()
        assertEquals(DatabaseOperationGate.State.OPEN, gate.snapshot().state)
        gate.acquireObservation().close()
    }

    @Test
    fun closedGateRejectsObservationBeforeUpstreamStartsAndRemainsClosed() = runBlocking {
        val gate = DatabaseOperationGate(generation = 70L)
        gate.awaitQuiescence()
        gate.markClosed()
        var upstreamStarts = 0
        val guarded = gate.observe(flow<Int> {
            upstreamStarts++
            emit(1)
        })

        val failure = runCatching { guarded.collect() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(
            "Database session is not accepting new consumers (CLOSED).",
            failure?.message
        )
        assertEquals(0, upstreamStarts)
        assertEquals(DatabaseOperationGate.State.CLOSED, gate.snapshot().state)
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(0, gate.snapshot().activeLeases)
        withTimeout(1_000) { gate.awaitQuiescence() }
        assertEquals(DatabaseOperationGate.State.CLOSED, gate.snapshot().state)
    }


    @Test
    fun mixedOperationAndObservationAdmissionsShareOneAtomicQuiescenceBoundary() = runBlocking {
        val gate = DatabaseOperationGate(generation = 71L)
        val start = CompletableDeferred<Unit>()
        val acceptedLeases = java.util.concurrent.ConcurrentLinkedQueue<DatabaseOperationGate.Lease>()
        val acceptedOperations = java.util.concurrent.atomic.AtomicInteger()
        val acceptedObservations = java.util.concurrent.atomic.AtomicInteger()
        val rejected = java.util.concurrent.atomic.AtomicInteger()

        val admissions = (0 until 64).map { index ->
            async(Dispatchers.Default) {
                start.await()
                try {
                    val isOperation = index % 2 == 0
                    val lease = if (isOperation) gate.acquireOperation() else gate.acquireObservation()
                    acceptedLeases.add(lease)
                    if (isOperation) acceptedOperations.incrementAndGet()
                    else acceptedObservations.incrementAndGet()
                } catch (_: IllegalStateException) {
                    rejected.incrementAndGet()
                }
            }
        }
        val quiescence = async(Dispatchers.Default) {
            start.await()
            gate.awaitQuiescence()
        }

        start.complete(Unit)
        withTimeout(2_000) { admissions.awaitAll() }
        withTimeout(2_000) {
            while (gate.snapshot().state != DatabaseOperationGate.State.QUIESCING) yield()
        }

        val accepted = acceptedOperations.get() + acceptedObservations.get()
        assertEquals(64, accepted + rejected.get())
        assertEquals(accepted, acceptedLeases.size)
        assertEquals(acceptedOperations.get(), gate.snapshot().activeOperations)
        assertEquals(acceptedObservations.get(), gate.snapshot().activeObservations)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)

        acceptedLeases.forEach { it.close() }
        withTimeout(2_000) { quiescence.await() }
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun invalidGenerationAndPrematureCloseAreRejectedWithoutChangingGateState() {
        assertThrows(IllegalArgumentException::class.java) { DatabaseOperationGate(0L) }
        assertThrows(IllegalArgumentException::class.java) { DatabaseOperationGate(-1L) }

        val gate = DatabaseOperationGate(generation = 72L)
        assertThrows(IllegalStateException::class.java) { gate.markClosed() }
        assertEquals(DatabaseOperationGate.State.OPEN, gate.snapshot().state)
        assertEquals(0, gate.snapshot().activeLeases)

        gate.acquireOperation().close()
        assertEquals(DatabaseOperationGate.State.OPEN, gate.snapshot().state)
        assertEquals(0, gate.snapshot().activeLeases)
    }

}
