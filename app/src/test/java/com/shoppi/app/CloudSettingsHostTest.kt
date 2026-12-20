package com.shoppi.app

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M22 Task 7: post-replace Settings host disposition — remember the imported signer, then lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudSettingsHostTest {

    @Test
    fun rememberRunsBeforeLockAndKeepsTheSignerRemembered() = runBlocking {
        val calls = mutableListOf<String>()

        val remembered = rememberImportedUserAndLock(
            userId = "signer-1",
            rememberUserId = { calls += "remember:$it" },
            lock = { calls += "lock" },
        )

        assertThat(remembered).isTrue()
        assertThat(calls).containsExactly("remember:signer-1", "lock").inOrder()
    }

    @Test
    fun lockStillRunsWhenRememberingFails() = runBlocking {
        var locked = false

        val remembered = rememberImportedUserAndLock(
            userId = "signer-1",
            rememberUserId = { throw IllegalStateException("storage down") },
            lock = { locked = true },
        )

        assertThat(remembered).isFalse()
        assertThat(locked).isTrue()
    }
}
