package com.shoppi.app

import com.google.common.truth.Truth.assertThat
import com.shoppi.app.di.AppStartState
import com.shoppi.app.di.appStartState
import com.shoppi.data.auth.SessionState
import org.junit.Test

class AppStartStateTest {

    @Test
    fun `incomplete onboarding and locked session shows onboarding`() {
        assertThat(
            appStartState(
                onboardingCompleted = false,
                session = SessionState.Locked,
                hasLiveCompany = true,
                cloudConfigured = false,
            ),
        ).isEqualTo(AppStartState.Onboarding)
    }

    @Test
    fun `incomplete onboarding and unlocked session shows onboarding`() {
        assertThat(
            appStartState(
                onboardingCompleted = false,
                session = SessionState.Unlocked("user-1"),
                hasLiveCompany = true,
                cloudConfigured = false,
            ),
        ).isEqualTo(AppStartState.Onboarding)
    }

    @Test
    fun `completed onboarding and locked session shows login`() {
        assertThat(
            appStartState(
                onboardingCompleted = true,
                session = SessionState.Locked,
                hasLiveCompany = true,
                cloudConfigured = false,
            ),
        ).isEqualTo(AppStartState.Login)
    }

    @Test
    fun `completed onboarding and unlocked session shows home`() {
        assertThat(
            appStartState(
                onboardingCompleted = true,
                session = SessionState.Unlocked("user-1"),
                hasLiveCompany = true,
                cloudConfigured = false,
            ),
        ).isEqualTo(AppStartState.Home(userId = "user-1"))
    }

    // ---- M22 Task 6: mode-choice routing (no company + incomplete onboarding) ----

    @Test
    fun `no live company incomplete onboarding and cloud configured shows mode choice`() {
        assertThat(
            appStartState(
                onboardingCompleted = false,
                session = SessionState.Locked,
                hasLiveCompany = false,
                cloudConfigured = true,
            ),
        ).isEqualTo(AppStartState.ModeChoice)
    }

    @Test
    fun `no live company incomplete onboarding and cloud unconfigured skips to onboarding`() {
        assertThat(
            appStartState(
                onboardingCompleted = false,
                session = SessionState.Locked,
                hasLiveCompany = false,
                cloudConfigured = false,
            ),
        ).isEqualTo(AppStartState.Onboarding)
    }

    @Test
    fun `live but incomplete company never shows mode choice even when cloud configured`() {
        assertThat(
            appStartState(
                onboardingCompleted = false,
                session = SessionState.Locked,
                hasLiveCompany = true,
                cloudConfigured = true,
            ),
        ).isEqualTo(AppStartState.Onboarding)
    }

    @Test
    fun `completed onboarding routes to login or home even when cloud configured`() {
        assertThat(
            appStartState(
                onboardingCompleted = true,
                session = SessionState.Locked,
                hasLiveCompany = true,
                cloudConfigured = true,
            ),
        ).isEqualTo(AppStartState.Login)
        assertThat(
            appStartState(
                onboardingCompleted = true,
                session = SessionState.Unlocked("user-1"),
                hasLiveCompany = true,
                cloudConfigured = true,
            ),
        ).isEqualTo(AppStartState.Home(userId = "user-1"))
    }
}
