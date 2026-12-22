package com.shoppi.data.db

import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.InvalidationTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One company/query per source. Room must not keep abandoned Pagers alive. */
internal class PartyPagingSource<T : Any>(
    private val tracker: suspend () -> InvalidationTracker,
    private val build: suspend () -> List<T>,
) : PagingSource<Int, T>() {
    private val mutex = Mutex()
    private var registered = false
    private val observer = object : InvalidationTracker.Observer(
        "parties", "invoices", "receipts", "receipt_allocations",
    ) {
        override fun onInvalidated(tables: Set<String>) = invalidate()
    }

    @Volatile private var rows: List<T>? = null

    init {
        registerInvalidatedCallback { rows = null }
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> = try {
        val all = mutex.withLock {
            if (invalid) return@withLock null
            rows ?: withContext(Dispatchers.IO) {
                // Subscribe before reading, including on the first load after a write.
                if (!registered) {
                    tracker().addWeakObserver(observer)
                    registered = true
                }
                build()
            }.also { rows = it }
        }
        if (all == null || invalid) {
            rows = null
            LoadResult.Invalid()
        } else {
            val boundary = (params.key ?: 0).coerceIn(0, all.size)
            val start = when {
                params is LoadParams.Prepend -> maxOf(0, boundary - params.loadSize)
                params is LoadParams.Refresh && boundary == all.size ->
                    maxOf(0, all.size - params.loadSize)
                else -> boundary
            }
            val end = if (params is LoadParams.Prepend) boundary
                else start + minOf(params.loadSize, all.size - start)
            LoadResult.Page(
                data = all.subList(start, end).toList(),
                // A prepend ends here, regardless of the size Paging requests next.
                prevKey = start.takeIf { it > 0 },
                nextKey = if (end == all.size) null else end,
                itemsBefore = start,
                itemsAfter = all.size - end,
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LoadResult.Error(e)
    }

    override fun getRefreshKey(state: PagingState<Int, T>): Int? {
        val anchor = state.anchorPosition ?: return null
        val first = state.pages.firstOrNull { it.data.isNotEmpty() } ?: return null
        // Without placeholders the presented positions restart at zero after page drops.
        val absolute = if (state.config.enablePlaceholders) anchor else (first.prevKey ?: 0) + anchor
        val size = state.config.pageSize
        val pagesBefore = (state.config.initialLoadSize / size - 1).coerceAtLeast(0) / 2
        return (absolute / size - pagesBefore).coerceAtLeast(0) * size
    }
}
