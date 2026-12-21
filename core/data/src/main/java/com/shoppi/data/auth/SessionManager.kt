package com.shoppi.data.auth

import com.shoppi.data.clock.Clock
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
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
 * Clock: a backwards reading fails closed. Production uses elapsed time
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
    private var pendingUnlock: SessionState.Unlocked? = null
    private var generation = 0L

    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Bind delayed work to this unlock, even across sign-out and re-entry as the same user. */
    fun adminCheck(loadActiveRole: suspend (String) -> Role?): suspend () -> Unit {
        val actor = state.value as? SessionState.Unlocked
        return {
            check(actor != null && state.value === actor)
            val role = checkNotNull(loadActiveRole(actor.userId))
            check(state.value === actor)
            RolePermissions.require(role, Permission.MANAGE_SETTINGS)
        }
    }

    /** A changed role requires a fresh unlock so all role-bound routes are disposed. */
    suspend fun monitorAccount(observe: (String) -> Flow<String?>) {
        state.collectLatest { actor ->
            if (actor !is SessionState.Unlocked) return@collectLatest
            var initial: Role? = null
            try {
                observe(actor.userId).collect { stored ->
                    val role = stored?.let { Role.fromStorage(it) }
                    if (role == null || (initial != null && role != initial)) {
                        lockIfCurrent(actor)
                    }
                    initial = role
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                lockIfCurrent(actor)
            }
        }
    }

    private fun lockIfCurrent(actor: SessionState.Unlocked) = synchronized(lockMonitor) {
        if (state.value === actor) lock()
    }

    val isLocked: Boolean
        get() = _state.value is SessionState.Locked

    /** Capture before launching authentication. A lock invalidates outstanding results. */
    fun beginUnlock(): (String) -> Boolean {
        val started = synchronized(lockMonitor) { generation }
        return { userId ->
            synchronized(lockMonitor) {
                if (generation != started) false else {
                    unlock(userId)
                    true
                }
            }
        }
    }

    fun unlock(userId: String) {
        synchronized(lockMonitor) {
            generation++
            val user = SessionState.Unlocked(userId)
            if (backgroundedAtMillis == null) _state.value = user else pendingUnlock = user
        }
    }

    fun lock() {
        synchronized(lockMonitor) {
            generation++
            pendingUnlock = null
            _state.value = SessionState.Locked
        }
    }

    fun onBackgrounded() {
        synchronized(lockMonitor) {
            if (backgroundedAtMillis == null) backgroundedAtMillis = clock.nowMillis()
        }
    }

    fun onForegrounded() {
        synchronized(lockMonitor) {
            val backgroundedAt = backgroundedAtMillis ?: return
            backgroundedAtMillis = null
            val elapsed = clock.nowMillis() - backgroundedAt
            if (elapsed < 0 || elapsed >= timeoutMillis) {
                lock()
            } else {
                val user = pendingUnlock
                pendingUnlock = null
                if (user != null) _state.value = user
            }
        }
    }

    fun onProcessDeath() {
        synchronized(lockMonitor) {
            backgroundedAtMillis = null
            lock()
        }
    }
}
