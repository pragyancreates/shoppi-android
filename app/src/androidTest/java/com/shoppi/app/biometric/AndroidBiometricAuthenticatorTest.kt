package com.shoppi.app.biometric

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.MainActivity
import com.shoppi.app.di.AppGraph
import com.shoppi.data.auth.BiometricAuthenticator
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class AndroidBiometricAuthenticatorTest {

    @Test
    fun nullProviderIsUnavailableAndAuthenticateReturnsFalsePromptly() {
        val authenticator = AndroidBiometricAuthenticator { null }

        assertThat(authenticator.isAvailable()).isFalse()
        val result = runBlocking {
            withTimeout(AUTHENTICATE_TIMEOUT_MILLIS) { authenticator.authenticate() }
        }
        assertThat(result).isFalse()
    }

    @Test
    fun graphAuthenticatorDelegatesToCurrentActivityAcrossRecreateAndClearsOnDestroy() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var closed = false
        try {
            val (graph, firstActivity) = awaitCurrentActivity(scenario)
            val authenticator = graph.biometricAuthenticator

            assertThat(graph.currentBiometricActivity).isSameInstanceAs(firstActivity)
            // Availability evaluated against the live activity, no throw.
            val availableBefore = authenticator.isAvailable()
            if (!availableBefore) {
                assertThat(authenticatePromptly(authenticator)).isFalse()
            }

            scenario.recreate()

            val (graphAfter, secondActivity) = awaitCurrentActivity(scenario)
            assertThat(secondActivity).isNotSameInstanceAs(firstActivity)
            assertThat(firstActivity.isDestroyed).isTrue()
            // Same retained graph and same single authenticator instance:
            // the retained LoginViewModel keeps this instance, which now
            // resolves the NEW activity instead of the destroyed one.
            assertThat(graphAfter).isSameInstanceAs(graph)
            assertThat(graphAfter.biometricAuthenticator).isSameInstanceAs(authenticator)
            assertThat(graphAfter.currentBiometricActivity)
                .isSameInstanceAs(secondActivity)
            val availableAfter = authenticator.isAvailable()
            if (!availableAfter) {
                assertThat(authenticatePromptly(authenticator)).isFalse()
            }
            // When available, authenticate() is intentionally not called:
            // never hang a real prompt in CI/device runs.

            scenario.close()
            closed = true

            // onDestroy cleared the registration (only-if-itself), so the
            // same authenticator now reports unavailable without an activity.
            awaitCleared(graph)
            assertThat(graph.currentBiometricActivity).isNull()
            assertThat(authenticator.isAvailable()).isFalse()
            assertThat(authenticatePromptly(authenticator)).isFalse()
        } finally {
            if (!closed) scenario.close()
        }
    }

    private fun authenticatePromptly(
        authenticator: BiometricAuthenticator,
    ): Boolean = runBlocking {
        withTimeout(AUTHENTICATE_TIMEOUT_MILLIS) { authenticator.authenticate() }
    }

    private fun awaitCurrentActivity(
        scenario: ActivityScenario<MainActivity>,
    ): Pair<AppGraph, MainActivity> {
        val graphRef = AtomicReference<AppGraph?>()
        val activityRef = AtomicReference<MainActivity?>()
        val deadlineNanos = System.nanoTime() + ROUTING_TIMEOUT_NANOS
        while (System.nanoTime() < deadlineNanos) {
            scenario.onActivity { activity ->
                activityRef.set(activity)
                graphRef.set(activity.appGraph)
            }
            val graph = graphRef.get()
            val activity = activityRef.get()
            if (graph != null && activity != null &&
                graph.currentBiometricActivity === activity
            ) {
                return Pair(graph, activity)
            }
            Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError(
            "Graph current biometric activity did not become the live activity"
        )
    }

    private fun awaitCleared(graph: AppGraph) {
        val deadlineNanos = System.nanoTime() + ROUTING_TIMEOUT_NANOS
        while (System.nanoTime() < deadlineNanos) {
            if (graph.currentBiometricActivity == null) return
            Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError("Current biometric activity was not cleared on destroy")
    }

    private companion object {
        const val POLL_INTERVAL_MILLIS = 100L
        const val AUTHENTICATE_TIMEOUT_MILLIS = 5_000L
        val ROUTING_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(15)
    }
}
