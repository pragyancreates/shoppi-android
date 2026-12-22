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
            val start = (params.key ?: 0).coerceIn(0, all.size)
            val end = start + minOf(params.loadSize, all.size - start)
            LoadResult.Page(
                data = all.subList(start, end).toList(),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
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

    override fun getRefreshKey(state: PagingState<Int, T>): Int? = state.anchorPosition
}
