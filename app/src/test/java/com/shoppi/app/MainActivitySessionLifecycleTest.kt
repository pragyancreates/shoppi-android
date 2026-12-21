package com.shoppi.app

import com.shoppi.app.di.AppStartState

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.auth.SessionState
import com.shoppi.data.clock.Clock
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * S7: enforce auto-lock after the Activity is recreated while backgrounded.
 *
 * [syncSessionForeground] is the foreground side of the lifecycle sync.
 * It must consult the Activity's started flag so a recreated instance whose
 * session manager arrives asynchronously still enforces the background
 * timeout on its first real foregrounding (and does not skip it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainActivitySessionLifecycleTest {

    private class FakeClock(var now: Long = 0L) : Clock {
        override fun nowMillis(): Long = now

        fun advance(deltaMillis: Long) {
            now += deltaMillis
        }
    }

    @Test
    fun recreatedActivityRejectsCachedHomeAtOriginalDeadline() {
        val clock = FakeClock()
        val manager = SessionManager(clock)
        manager.unlock("user")
        val cached = AppStartState.Home("user")
        manager.onBackgrounded()
        clock.advance(299_999L)
        manager.onBackgrounded()
        syncSessionForeground(manager, isStarted = false)
        clock.advance(1L)
        syncSessionForeground(manager, isStarted = true)
        assertThat(cached.checkedSession(manager)).isEqualTo(AppStartState.Login)
    }

    @Test
    fun foregroundAfterBackgroundTimeoutLocks() {
        val clock = FakeClock()
        val manager = SessionManager(clock)
        manager.unlock("user")
        manager.onBackgrounded()
        clock.advance(5 * 60_000L + 1_000L)

        syncSessionForeground(manager, isStarted = true)

        assertThat(manager.state.value).isEqualTo(SessionState.Locked)
        assertThat(manager.isLocked).isTrue()
    }

    @Test
    fun notStartedKeepsUnlockedUntilNextForeground() {
        val clock = FakeClock()
        val manager = SessionManager(clock)
        manager.unlock("user")
        manager.onBackgrounded()
        clock.advance(5 * 60_000L + 1_000L)

        // Recreated while backgrounded: the session manager is now ready
        // but the Activity has not started, so no foreground check happens.
        syncSessionForeground(manager, isStarted = false)
        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user"))
        assertThat(manager.isLocked).isFalse()

        // The first real foregrounding still enforces the timeout.
        syncSessionForeground(manager, isStarted = true)
        assertThat(manager.state.value).isEqualTo(SessionState.Locked)
        assertThat(manager.isLocked).isTrue()
    }

    @Test
    fun foregroundBeforeTimeoutKeepsUnlocked() {
        val clock = FakeClock()
        val manager = SessionManager(clock)
        manager.unlock("user")
        manager.onBackgrounded()
        clock.advance(4 * 60_000L)

        syncSessionForeground(manager, isStarted = true)

        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user"))
        assertThat(manager.isLocked).isFalse()
    }
}
