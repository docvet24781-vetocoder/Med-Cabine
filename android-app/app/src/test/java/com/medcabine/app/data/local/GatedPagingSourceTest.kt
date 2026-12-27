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

}
