package com.shoppi.app

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * System sign-out sequencing (Plan 06 Task 7, audit D9): forget the
 * remembered user first, then lock — and lock even when forgetting
 * fails, so the user always lands on Login.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SignOutWiringTest {

    @Test
    fun forgetRunsBeforeLockAndReportsSuccess() = runBlocking {
        val calls = mutableListOf<String>()

        val forgotten = signOutByForgettingLastUser(
            forgetLastUserId = { calls += "forget" },
            lock = { calls += "lock" },
        )

        assertThat(forgotten).isTrue()
        assertThat(calls).containsExactly("forget", "lock").inOrder()
    }

    @Test
    fun lockStillRunsWhenForgetFails() = runBlocking {
        var locked = false

        val forgotten = signOutByForgettingLastUser(
            forgetLastUserId = { throw IllegalStateException("storage down") },
            lock = { locked = true },
        )

        assertThat(forgotten).isFalse()
        assertThat(locked).isTrue()
    }
}
