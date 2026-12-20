package com.shoppi.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.di.AppGraph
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
    fun bootstrapWithFailingInitReturnsFalseAndLeavesLoadingState() = runBlocking {
        val onboardingCompleted = MutableStateFlow<Boolean?>(null)
        var readyCalls = 0

        val result = bootstrapAppStart(
            init = { throw IOException("simulated init failure") },
            onboardingCompleted = onboardingCompleted,
            onSessionManagerReady = { readyCalls += 1 },
        )

        assertThat(result).isFalse()
        assertThat(onboardingCompleted.value).isNull()
        assertThat(readyCalls).isEqualTo(0)
    }

    @Test
    fun bootstrapWithUnreadableByGraphReturnsFalseWithoutEscaping() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = AppGraph(context)
        val onboardingCompleted = MutableStateFlow<Boolean?>(null)

        val result = bootstrapAppStart(
            init = { graph },
            onboardingCompleted = onboardingCompleted,
            onSessionManagerReady = {},
        )

        assertThat(result).isFalse()
        assertThat(onboardingCompleted.value).isNull()
    }

    @Test
    fun bootstrapWithFailingBackfillReturnsFalseAndLeavesLoading() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = AppGraph(context)
        val onboardingCompleted = MutableStateFlow<Boolean?>(null)
        var readyCalls = 0
        val order = mutableListOf<String>()

        val result = bootstrapAppStart(
            init = {
                order += "init"
                graph
            },
            onboardingCompleted = onboardingCompleted,
            onSessionManagerReady = { readyCalls += 1 },
            backfill = {
                order += "backfill"
                throw IOException("simulated backfill failure")
            },
        )

        assertThat(result).isFalse()
        assertThat(onboardingCompleted.value).isNull()
        // Backfill runs after init but before the session-ready callback
        // and the onboarding read, so neither fires on its failure.
        assertThat(order).containsExactly("init", "backfill").inOrder()
        assertThat(readyCalls).isEqualTo(0)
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