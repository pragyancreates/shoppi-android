package com.shoppi.data.auth

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SessionManagerTest {

    private class FakeClock(var now: Long = 0L) : Clock {
        override fun nowMillis(): Long = now
        fun advance(deltaMillis: Long) {
            now += deltaMillis
        }
    }

    private val clock = FakeClock()
    private val manager = SessionManager(clock)

    @Test
    fun `account updates revoke open routes on demotion or deactivation`() = runTest {
        val role = MutableStateFlow<String?>("admin")
        backgroundScope.launch { manager.monitorAccount { role } }
        for (change in listOf("inventor", null)) {
            role.value = "admin"
            manager.unlock("actor")
            testScheduler.runCurrent()
            assertThat(manager.isLocked).isFalse()
            role.value = change
            testScheduler.runCurrent()
            assertThat(manager.isLocked).isTrue()
        }
    }

    @Test
    fun `delayed unlock waits for return and respects first stop across recreation`() {
        for (elapsed in listOf(299_999L, 300_000L, 300_001L, -1L)) {
            val session = SessionManager(clock)
            clock.now = 1000L
            session.onBackgrounded()
            clock.advance(120_000L)
            session.onBackgrounded()
            session.unlock("alice")
            assertThat(session.isLocked).isTrue()
            clock.now = 1000L + elapsed
            session.onForegrounded()
            session.onForegrounded()
            assertThat(session.isLocked).isEqualTo(elapsed != 299_999L)
        }
    }

    @Test
    fun `starts locked`() {
        assertThat(manager.state.value).isEqualTo(SessionState.Locked)
        assertThat(manager.isLocked).isTrue()
    }

    @Test
    fun `unlock sets user and lock clears it`() {
        manager.unlock("user-1")

        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        assertThat(manager.isLocked).isFalse()

        manager.lock()

        assertThat(manager.state.value).isEqualTo(SessionState.Locked)
        assertThat(manager.isLocked).isTrue()
    }

    @Test
    fun `background does not lock immediately`() {
        manager.unlock("user-1")
        manager.onBackgrounded()

        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        assertThat(manager.isLocked).isFalse()
    }

    @Test
    fun `background for 4 minutes 59 seconds stays unlocked on foreground`() {
        manager.unlock("user-1")
        manager.onBackgrounded()
        clock.advance(4 * 60_000L + 59_000L)
        manager.onForegrounded()

        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        assertThat(manager.isLocked).isFalse()
    }

    @Test
    fun `background for exactly 5 minutes locks on foreground`() {
        manager.unlock("user-1")
        manager.onBackgrounded()
        clock.advance(5 * 60_000L)
        manager.onForegrounded()

        assertThat(manager.state.value).isEqualTo(SessionState.Locked)
        assertThat(manager.isLocked).isTrue()
    }

    @Test
    fun `foreground after short background keeps same user`() {
        manager.unlock("user-42")
        manager.onBackgrounded()
        clock.advance(1_000L)
        manager.onForegrounded()

        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user-42"))
    }

    @Test
    fun `process death locks`() {
        manager.unlock("user-1")
        manager.onProcessDeath()

        assertThat(manager.state.value).isEqualTo(SessionState.Locked)
        assertThat(manager.isLocked).isTrue()
    }

    @Test
    fun `foreground with no recorded background does not lock`() {
        manager.unlock("user-1")
        clock.advance(10 * 60_000L)
        manager.onForegrounded()

        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        assertThat(manager.isLocked).isFalse()
    }

    @Test
    fun `background timestamp is cleared after foreground`() {
        manager.unlock("user-1")
        manager.onBackgrounded()
        clock.advance(4 * 60_000L)
        manager.onForegrounded()
        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user-1"))

        // Discriminating check: foreground again with NO new background.
        // If the first timestamp were not cleared, elapsed would now be
        // 8 minutes (>= 5-minute timeout) and this would incorrectly lock.
        clock.advance(4 * 60_000L)
        manager.onForegrounded()

        assertThat(manager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        assertThat(manager.isLocked).isFalse()
    }

    @Test
    fun `foreground when already locked stays locked`() {
        manager.onBackgrounded()
        clock.advance(10 * 60_000L)
        manager.onForegrounded()

        assertThat(manager.state.value).isEqualTo(SessionState.Locked)
        assertThat(manager.isLocked).isTrue()
    }
}
