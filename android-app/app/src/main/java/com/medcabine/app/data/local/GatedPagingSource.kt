package com.medcabine.app.data.local

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.CancellationException

/**
 * Protects each actual Room PagingSource load with a database-session lease.
 * Pager emits PagingData before later append/refresh queries necessarily execute,
 * so gating only collection of Pager.flow would not protect those database reads.
 */
internal class GatedPagingSource<Key : Any, Value : Any>(
    private val upstream: PagingSource<Key, Value>,
    private val gate: DatabaseOperationGate
) : PagingSource<Key, Value>() {
    init {
        upstream.registerInvalidatedCallback { invalidate() }
        registerInvalidatedCallback { upstream.invalidate() }
    }

    // A wrapper must preserve the source's paging contract, not just its load results.
    override val jumpingSupported: Boolean
        get() = upstream.jumpingSupported

    override val keyReuseSupported: Boolean
        get() = upstream.keyReuseSupported

    override suspend fun load(params: LoadParams<Key>): LoadResult<Key, Value> =
        try {
            gate.withOperation { upstream.load(params) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            LoadResult.Error(failure)
        }

    override fun getRefreshKey(state: PagingState<Key, Value>): Key? =
        upstream.getRefreshKey(state)
}
