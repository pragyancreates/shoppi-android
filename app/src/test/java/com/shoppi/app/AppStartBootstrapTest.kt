package com.shoppi.app

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppStartBootstrapTest {

    @Test
    fun failuresBlockWorkersAndRoutesAndStaleTapsCannotRetryLaterFailures() = runTest {
        var attempts = 0
        var workers = 0
        var routes = 0
        var retry: (() -> Unit)? = null
        val startup = launch {
            val company = awaitStartup(
                attempt = {
                    attempts++
                    validateStartup(
                        build = { if (attempts == 1) throw IOException() },
                        repair = { if (attempts == 2) throw IOException() },
                        readCompany = {
                            if (attempts == 3) throw IOException()
                            StartupCompany(true, true)
                        },
                        publish = { workers++ },
                    )
                },
                showRetry = { retry = it },
            )
            assertThat(company.completed).isTrue()
            routes++
        }
        yield()
        val stale = checkNotNull(retry)
        repeat(3) { index ->
            stale()
            assertThat(attempts).isEqualTo(index + 1)
            assertThat(workers + routes).isEqualTo(0)
            val tap = checkNotNull(retry)
            repeat(100) { tap() }
            yield()
        }
        startup.join()
        stale()
        assertThat(retry).isNull()
        assertThat(attempts).isEqualTo(4)
        assertThat(workers).isEqualTo(1)
        assertThat(routes).isEqualTo(1)
    }

    @Test
    fun cancelledFinalReadCannotPublishEvenWhenItReturnsNormally() = runTest {
        val job = launch {
            awaitStartup({
                validateStartup({}, {}, {
                    cancel()
                    StartupCompany(true, true)
                }, { error("published worker") })
            }, { throw AssertionError("unexpected retry") })
            error("published route")
        }
        job.join()
        assertThat(job.isCancelled).isTrue()
    }

    @Test
    fun recreationCancelsQueuedRetryAndReadsPersistedOnboardingAgain() = runTest {
        var retry: (() -> Unit)? = null
        var calls = 0
        val old = launch {
            awaitStartup({ calls++; throw IOException() }, { retry = it })
        }
        yield()
        val tap = checkNotNull(retry)
        tap()
        old.cancel()
        old.join()
        tap()
        assertThat(calls).isEqualTo(1)
        assertThat(retry).isNull()
        for (completed in listOf(false, true)) {
            val result = awaitStartup({
                validateStartup({}, {}, { StartupCompany(completed, true) }, {})
            }, { error("unexpected retry") })
            assertThat(result.completed).isEqualTo(completed)
        }
    }

    @Test
    fun refreshWithFailingReadKeepsPreviousCompletionValue() = runBlocking {
        val onboardingCompleted = MutableStateFlow<Boolean?>(false)

        val result = refreshOnboardingCompletedState(
            readCompleted = { throw IOException("simulated read failure") },
            onboardingCompleted = onboardingCompleted,
        )

        assertThat(result).isFalse()
        assertThat(onboardingCompleted.value).isFalse()
    }

    @Test
    fun rememberFinishedUserStoresIdForBiometricProviderAndRefreshes() = runBlocking {
        // Mirrors the AppGraph remember/last pair behind LoginViewModel's
        // storedUserIdProvider: after Done (no password login) the
        // provider must already return the finished onboarding id.
        var storedUserId: String? = null
        var refreshed = false

        val result = rememberFinishedUserAndRefresh(
            userId = "user-1",
            rememberUserId = { storedUserId = it },
            refreshCompleted = { refreshed = true },
        )

        assertThat(result).isTrue()
        assertThat(storedUserId).isEqualTo("user-1")
        assertThat(refreshed).isTrue()
    }

    @Test
    fun rememberFinishedUserFailureStillRefreshesRouting() = runBlocking {
        var refreshed = false

        val result = rememberFinishedUserAndRefresh(
            userId = "user-1",
            rememberUserId = { throw IOException("simulated remember failure") },
            refreshCompleted = { refreshed = true },
        )

        assertThat(result).isFalse()
        assertThat(refreshed).isTrue()
    }
}
