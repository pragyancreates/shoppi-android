package com.shoppi.designsystem.theme

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * D3 motion foundation pins. Composable token functions delegate to the
 * pure helpers below, so the reduced-motion truth table and the
 * collapse-to-snap behaviour are tested without a UI/Robolectric fixture.
 */
class MotionTokensTest {

    @Test
    fun reducedMotionFromScale_zero_meansReduced() {
        assertThat(reducedMotionFromScale(0f)).isTrue()
    }

    @Test
    fun reducedMotionFromScale_nonZero_meansFullMotion() {
        assertThat(reducedMotionFromScale(0.5f)).isFalse()
        assertThat(reducedMotionFromScale(1f)).isFalse()
        assertThat(reducedMotionFromScale(2f)).isFalse()
    }

    @Test
    fun motionSpecOrSnap_whenReduced_snaps() {
        val spec = motionSpecOrSnap(reducedMotion = true) { tween<Float>(durationMillis = 300) }

        assertThat(spec).isInstanceOf(SnapSpec::class.java)
    }

    @Test
    fun motionSpecOrSnap_whenNotReduced_usesMotionSchemeSpec() {
        val spec = motionSpecOrSnap(reducedMotion = false) { tween<Float>(durationMillis = 300) }

        assertThat(spec).isInstanceOf(TweenSpec::class.java)
    }
}
