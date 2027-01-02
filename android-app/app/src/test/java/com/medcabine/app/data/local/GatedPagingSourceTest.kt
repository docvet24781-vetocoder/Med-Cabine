package com.medcabine.app.data.local

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GatedPagingSourceTest {
    @Test
    fun everyLoadHoldsSessionLeaseUntilDatabaseQueryCompletes() = runBlocking {
        val gate = DatabaseOperationGate(7L)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                started.complete(Unit)
                release.await()
                return LoadResult.Page(data = listOf("row"), prevKey = null, nextKey = null)
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)
        val loading = async {
            source.load(PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false))
        }

        started.await()
        assertEquals(1, gate.snapshot().activeOperations)
        val quiescence = async { gate.awaitQuiescence() }
        yield()
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        assertTrue(!quiescence.isCompleted)
        release.complete(Unit)
        assertTrue(loading.await() is PagingSource.LoadResult.Page)
        quiescence.await()
        assertEquals(0, gate.snapshot().activeLeases)

        val rejected = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
        )
        assertTrue(rejected is PagingSource.LoadResult.Error)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun wrapperPreservesUpstreamJumpAndKeyReuseCapabilities() {
        val upstream = object : PagingSource<Int, String>() {
            override val jumpingSupported: Boolean = true
            override val keyReuseSupported: Boolean = true

            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
                LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }

        val wrapped = GatedPagingSource(upstream, DatabaseOperationGate(8L))

        assertTrue("jumping support must be preserved", wrapped.jumpingSupported)
        assertTrue("key reuse support must be preserved", wrapped.keyReuseSupported)
    }

    @Test
    fun upstreamInvalidationInvalidatesWrapper() {
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
                LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val wrapped = GatedPagingSource(upstream, DatabaseOperationGate(9L))

        upstream.invalidate()

        assertTrue("upstream invalidation must invalidate the wrapper", wrapped.invalid)
    }

    @Test
    fun wrapperInvalidationInvalidatesUpstream() {
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
                LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val wrapped = GatedPagingSource(upstream, DatabaseOperationGate(10L))

        wrapped.invalidate()

        assertTrue("wrapper invalidation must invalidate the upstream source", upstream.invalid)
    }

    @Test
    fun upstreamLoadFailureReleasesSessionLease() = runBlocking {
        val gate = DatabaseOperationGate(11L)
        val expected = IllegalStateException("upstream load failed")
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                throw expected
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)

        val result = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
        )

        assertTrue(result is PagingSource.LoadResult.Error)
        assertTrue((result as PagingSource.LoadResult.Error).throwable === expected)
        assertEquals(0, gate.snapshot().activeOperations)
        withTimeout(1_000L) { gate.awaitQuiescence() }
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun upstreamCancellationIsPropagatedAndReleasesSessionLease() = runBlocking {
        val gate = DatabaseOperationGate(17L)
        val expected = kotlinx.coroutines.CancellationException("upstream cancelled")
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                throw expected
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)

        val actual = runCatching {
            source.load(
                PagingSource.LoadParams.Refresh<Int>(
                    key = null,
                    loadSize = 1,
                    placeholdersEnabled = false
                )
            )
        }.exceptionOrNull()

        assertTrue("upstream cancellation must propagate unchanged", actual === expected)
        assertEquals(0, gate.snapshot().activeOperations)
        withTimeout(1_000L) { gate.awaitQuiescence() }
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun upstreamFatalErrorPropagatesAndReleasesSessionLease() = runBlocking {
        val gate = DatabaseOperationGate(18L)
        val expected = AssertionError("upstream fatal error")
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                throw expected
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)

        val actual = runCatching {
            source.load(
                PagingSource.LoadParams.Refresh<Int>(
                    key = null,
                    loadSize = 1,
                    placeholdersEnabled = false
                )
            )
        }.exceptionOrNull()

        assertTrue("fatal errors must propagate unchanged", actual === expected)
        assertEquals(0, gate.snapshot().activeOperations)
        withTimeout(1_000L) { gate.awaitQuiescence() }
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun cancellingLoadReleasesSessionLease() = runBlocking {
        val gate = DatabaseOperationGate(12L)
        val started = CompletableDeferred<Unit>()
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                started.complete(Unit)
                awaitCancellation()
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)
        val loading = launch {
            source.load(
                PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
            )
        }

        started.await()
        assertEquals(1, gate.snapshot().activeOperations)

        loading.cancelAndJoin()

        assertEquals(0, gate.snapshot().activeOperations)
        withTimeout(1_000L) { gate.awaitQuiescence() }
        assertEquals(0, gate.snapshot().activeLeases)
    }


    @Test
    fun upstreamAlreadyInvalidatedBeforeWrappingImmediatelyInvalidatesWrapper() {
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
                LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        upstream.invalidate()

        val wrapped = GatedPagingSource(upstream, DatabaseOperationGate(13L))

        assertTrue(
            "wrapping an already-invalidated source must not expose a valid wrapper",
            wrapped.invalid
        )
    }

    @Test
    fun wrapperDelegatesRefreshKeyWithTheExactPagingState() {
        var receivedState: PagingState<Int, String>? = null
        val expectedKey = 42
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
                LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)

            override fun getRefreshKey(state: PagingState<Int, String>): Int? {
                receivedState = state
                return expectedKey
            }
        }
        val wrapped = GatedPagingSource(upstream, DatabaseOperationGate(14L))
        val state = PagingState<Int, String>(
            pages = emptyList(),
            anchorPosition = null,
            config = androidx.paging.PagingConfig(pageSize = 10),
            leadingPlaceholderCount = 0
        )

        assertEquals(expectedKey, wrapped.getRefreshKey(state))
        assertTrue("refresh state must be forwarded unchanged", receivedState === state)
    }


    @Test
    fun concurrentLoadsHoldIndependentLeasesUntilEachLoadCompletes() = runBlocking {
        val gate = DatabaseOperationGate(15L)
        val bothStarted = CompletableDeferred<Unit>()
        val releases = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val nextLoad = java.util.concurrent.atomic.AtomicInteger(0)
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                val index = nextLoad.getAndIncrement()
                if (index == 1) bothStarted.complete(Unit)
                releases[index].await()
                return LoadResult.Page(data = listOf("row-$index"), prevKey = null, nextKey = null)
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)
        val params = PagingSource.LoadParams.Refresh<Int>(
            key = null,
            loadSize = 1,
            placeholdersEnabled = false
        )
        val first = async { source.load(params) }
        val second = async { source.load(params) }

        withTimeout(1_000L) { bothStarted.await() }
        assertEquals(2, gate.snapshot().activeOperations)

        val quiescence = async { gate.awaitQuiescence() }
        yield()
        assertTrue("quiescence must wait for both concurrent loads", !quiescence.isCompleted)

        releases[0].complete(Unit)
        assertTrue(first.await() is PagingSource.LoadResult.Page)
        assertEquals(1, gate.snapshot().activeOperations)
        assertTrue("one remaining load must keep the drain barrier pending", !quiescence.isCompleted)

        releases[1].complete(Unit)
        assertTrue(second.await() is PagingSource.LoadResult.Page)
        withTimeout(1_000L) { quiescence.await() }
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun upstreamInvalidationDuringLoadDoesNotReleaseItsSessionLeaseEarly() = runBlocking {
        val gate = DatabaseOperationGate(16L)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                started.complete(Unit)
                release.await()
                return LoadResult.Page(data = listOf("row"), prevKey = null, nextKey = null)
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)
        val loading = async {
            source.load(
                PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
            )
        }

        withTimeout(1_000L) { started.await() }
        assertEquals(1, gate.snapshot().activeOperations)
        upstream.invalidate()
        assertTrue("upstream invalidation must propagate to the wrapper", source.invalid)
        assertEquals(
            "invalidating a paging source must not release an in-flight database lease",
            1,
            gate.snapshot().activeOperations
        )

        val quiescence = async { gate.awaitQuiescence() }
        yield()
        assertTrue("quiescence must still wait for the active database read", !quiescence.isCompleted)
        release.complete(Unit)
        assertTrue(loading.await() is PagingSource.LoadResult.Page)
        withTimeout(1_000L) { quiescence.await() }
        assertEquals(0, gate.snapshot().activeLeases)
    }


    @Test
    fun upstreamLoadErrorResultIsPreservedAndReleasesSessionLease() = runBlocking {
        val gate = DatabaseOperationGate(19L)
        val expected = IllegalArgumentException("upstream returned an error result")
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
                LoadResult.Error(expected)

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)

        val result = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
        )

        assertTrue(result is PagingSource.LoadResult.Error)
        assertTrue(
            "an upstream LoadResult.Error must be preserved without wrapping its cause",
            (result as PagingSource.LoadResult.Error).throwable === expected
        )
        assertEquals(0, gate.snapshot().activeOperations)
        withTimeout(1_000L) { gate.awaitQuiescence() }
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun closedGateRejectsPagingLoadBeforeUpstreamStartsAndReturnsError() = runBlocking {
        val gate = DatabaseOperationGate(20L)
        gate.awaitQuiescence()
        gate.markClosed()
        var upstreamStarts = 0
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                upstreamStarts++
                return LoadResult.Page(data = listOf("must-not-load"), prevKey = null, nextKey = null)
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)

        val result = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
        )

        assertTrue(result is PagingSource.LoadResult.Error)
        val failure = (result as PagingSource.LoadResult.Error).throwable
        assertTrue(failure is IllegalStateException)
        assertEquals(
            "Database session is not accepting new consumers (CLOSED).",
            failure.message
        )
        assertEquals(0, upstreamStarts)
        assertEquals(DatabaseOperationGate.State.CLOSED, gate.snapshot().state)
        assertEquals(0, gate.snapshot().activeLeases)
        withTimeout(1_000L) { gate.awaitQuiescence() }
        assertEquals(DatabaseOperationGate.State.CLOSED, gate.snapshot().state)
    }

    @Test
    fun cancellingPagingLoadDuringQuiescenceReleasesLeaseAndUnblocksDrain() = runBlocking {
        val gate = DatabaseOperationGate(21L)
        val started = CompletableDeferred<Unit>()
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                started.complete(Unit)
                awaitCancellation()
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)
        val loading = launch {
            source.load(
                PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
            )
        }

        withTimeout(1_000L) { started.await() }
        assertEquals(1, gate.snapshot().activeOperations)
        val quiescence = async { gate.awaitQuiescence() }
        withTimeout(1_000L) {
            while (gate.snapshot().state != DatabaseOperationGate.State.QUIESCING) yield()
        }
        assertTrue("quiescence must wait for the active paging load", !quiescence.isCompleted)

        loading.cancelAndJoin()
        withTimeout(1_000L) { quiescence.await() }
        assertEquals(0, gate.snapshot().activeOperations)
        assertEquals(0, gate.snapshot().activeLeases)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun quiescingGateRejectsPagingLoadBeforeUpstreamStartsWithoutLeakingLease() = runBlocking {
        val gate = DatabaseOperationGate(22L)
        gate.awaitQuiescence()
        var upstreamStarts = 0
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                upstreamStarts++
                return LoadResult.Page(data = listOf("must-not-load"), prevKey = null, nextKey = null)
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)

        val result = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
        )

        assertTrue(result is PagingSource.LoadResult.Error)
        val failure = (result as PagingSource.LoadResult.Error).throwable
        assertTrue(failure is IllegalStateException)
        assertEquals(
            "Database session is not accepting new consumers (QUIESCING).",
            failure.message
        )
        assertEquals(0, upstreamStarts)
        assertEquals(0, gate.snapshot().activeOperations)
        assertEquals(0, gate.snapshot().activeLeases)
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)

        gate.resumeAfterAbortedQuiescence()
        val retried = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 1, placeholdersEnabled = false)
        )
        assertTrue(retried is PagingSource.LoadResult.Page)
        assertEquals(1, upstreamStarts)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun successfulLoadForwardsExactParamsAndReturnsExactUpstreamResult() = runBlocking {
        val gate = DatabaseOperationGate(23L)
        lateinit var receivedParams: PagingSource.LoadParams<Int>
        val expectedResult = PagingSource.LoadResult.Page<Int, String>(
            data = listOf("unchanged"),
            prevKey = null,
            nextKey = null
        )
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                receivedParams = params
                return expectedResult
            }

            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)
        val params = PagingSource.LoadParams.Refresh<Int>(
            key = 7,
            loadSize = 13,
            placeholdersEnabled = true
        )

        val actual = source.load(params)

        assertTrue("the exact LoadParams instance must reach upstream", receivedParams === params)
        assertTrue("a successful upstream result must be returned unchanged", actual === expectedResult)
        assertEquals(0, gate.snapshot().activeOperations)
        assertEquals(0, gate.snapshot().activeLeases)
        withTimeout(1_000L) { gate.awaitQuiescence() }
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
    }


    @Test
    fun upstreamInvalidResultIsReturnedUnchangedAndReleasesSessionLease() = runBlocking {
        val gate = DatabaseOperationGate(71L)
        val expected = PagingSource.LoadResult.Invalid<Int, String>()
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> = expected
            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)

        val actual = source.load(
            PagingSource.LoadParams.Refresh<Int>(key = null, loadSize = 1, placeholdersEnabled = false)
        )

        assertTrue("Invalid must be forwarded unchanged for Paging to invalidate and retry", actual === expected)
        assertEquals(0, gate.snapshot().activeOperations)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun wrapperInvalidationDuringLoadDoesNotReleaseLeaseBeforeUpstreamCompletes() = runBlocking {
        val gate = DatabaseOperationGate(72L)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
                started.complete(Unit)
                release.await()
                return LoadResult.Page(data = listOf("row"), prevKey = null, nextKey = null)
            }
            override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
        }
        val source = GatedPagingSource(upstream, gate)
        val loading = async {
            source.load(
                PagingSource.LoadParams.Refresh<Int>(key = null, loadSize = 1, placeholdersEnabled = false)
            )
        }

        started.await()
        assertEquals(1, gate.snapshot().activeOperations)
        source.invalidate()
        assertTrue("wrapper invalidation must propagate to upstream", upstream.invalid)
        assertEquals("invalidation must not release an in-flight database lease", 1, gate.snapshot().activeOperations)

        release.complete(Unit)
        assertTrue(loading.await() is PagingSource.LoadResult.Page)
        assertEquals(0, gate.snapshot().activeOperations)
        assertEquals(0, gate.snapshot().activeLeases)
    }

    @Test
    fun refreshKeyFailurePropagatesUnchangedFromUpstream() {
        val expected = IllegalStateException("refresh key failed")
        val upstream = object : PagingSource<Int, String>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
                LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)
            override fun getRefreshKey(state: PagingState<Int, String>): Int? = throw expected
        }
        val source = GatedPagingSource(upstream, DatabaseOperationGate(73L))
        val state = PagingState<Int, String>(
            pages = emptyList(),
            anchorPosition = null,
            config = androidx.paging.PagingConfig(pageSize = 10),
            leadingPlaceholderCount = 0
        )

        val actual = runCatching { source.getRefreshKey(state) }.exceptionOrNull()

        assertTrue("refresh-key failures must not be swallowed or replaced", actual === expected)
    }

}
