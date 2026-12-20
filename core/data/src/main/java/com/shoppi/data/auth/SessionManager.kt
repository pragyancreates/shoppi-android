package com.shoppi.data.auth

import com.shoppi.data.clock.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface SessionState {
    data object Locked : SessionState

    data class Unlocked(val userId: String) : SessionState
}

/**
 * Tracks whether a user session is unlocked and auto-locks after the app
 * has been backgrounded for [timeoutMillis].
 *
 * Threading: all mutating functions are safe to call from any thread. State
 * and timestamp transitions are guarded by a single monitor so a concurrent
 * foreground/background pair cannot observe a partially updated session.
 * [state] is a [StateFlow] and can be collected from any dispatcher.
 *
 * Clock: [Clock] is treated as wall-clock time, so a backward clock jump can
 * defer locking. The production binding must use a monotonic elapsed source
 * (for example SystemClock.elapsedRealtime) or otherwise guarantee
 * monotonicity. [Clock.nowMillis] is called while holding the monitor, so
 * implementations must be trivial and non-blocking.
 */
class SessionManager(
    private val clock: Clock,
    private val timeoutMillis: Long = 5 * 60 * 1000,
) {

    private val lockMonitor = Any()
    private val _state = MutableStateFlow<SessionState>(SessionState.Locked)
    private var backgroundedAtMillis: Long? = null

    val state: StateFlow<SessionState> = _state.asStateFlow()

    val isLocked: Boolean
        get() = _state.value is SessionState.Locked

    fun unlock(userId: String) {
        synchronized(lockMonitor) {
            backgroundedAtMillis = null
            _state.value = SessionState.Unlocked(userId)
        }
    }

    fun lock() {
        synchronized(lockMonitor) {
            backgroundedAtMillis = null
            _state.value = SessionState.Locked
        }
    }

    fun onBackgrounded() {
        synchronized(lockMonitor) {
            backgroundedAtMillis = clock.nowMillis()
        }
    }

    fun onForegrounded() {
        synchronized(lockMonitor) {
            val backgroundedAt = backgroundedAtMillis
            backgroundedAtMillis = null
            if (backgroundedAt == null) return
            if (_state.value is SessionState.Locked) return
            if (clock.nowMillis() - backgroundedAt >= timeoutMillis) {
                _state.value = SessionState.Locked
            }
        }
    }

    fun onProcessDeath() {
        synchronized(lockMonitor) {
            backgroundedAtMillis = null
            _state.value = SessionState.Locked
        }
    }
}
