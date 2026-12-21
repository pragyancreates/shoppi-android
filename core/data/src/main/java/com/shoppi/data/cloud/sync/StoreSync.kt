package com.shoppi.data.cloud.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Android has one live store per process. Workers and activity graphs can
// construct different engines over it. Ordinary Room edits never take this lock.
internal object StoreSync {
    private val lane = Mutex()
    private val transitions = Mutex()
    private val monitor = Any()
    private var active: Job? = null
    private var epoch = 0L
    private var changing = false
    @Volatile var databaseGeneration = 0L
        private set

    // A refused checkpoint or a busy worker must leave the current engine usable.
    // The transition holds the lane until publication finishes, even after close.
    suspend fun <T> restoreStore(action: suspend (closed: () -> Unit) -> T): T =
        changeLink { action { databaseGeneration++ } }

    suspend fun <T> run(database: Long, action: suspend () -> T): T {
        val ticket = synchronized(monitor) {
            if (changing) throw CancellationException("Link changing")
            epoch
        }
        return lane.withLock {
            coroutineScope {
                synchronized(monitor) {
                    if (ticket != epoch || database != databaseGeneration) {
                        throw CancellationException("Obsolete sync request")
                    }
                    active = coroutineContext.job
                }
                try {
                    action()
                } finally {
                    synchronized(monitor) { active = null }
                }
            }
        }
    }

    // Cancel the child scope only; drain it before replacing credentials or
    // closing Room. Queued actions must not follow a same-company relink.
    suspend fun <T> changeLink(restore: Boolean = false, action: suspend () -> T): T =
        transitions.withLock {
            val running = synchronized(monitor) {
                changing = true
                epoch++
                active
            }
            try {
                running?.cancel()
                lane.withLock {
                    if (restore) databaseGeneration++
                    action()
                }
            } finally {
                synchronized(monitor) { changing = false }
            }
        }
}
