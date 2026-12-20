package com.shoppi.designsystem.theme

import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

object ShoppiMotion {
    val fastMillis = 150
    val mediumMillis = 300
    val emphasizedEasing = FastOutSlowInEasing

    /**
     * Effective duration for [base] under the reduced-motion setting:
     * when the system animator duration scale is off, movement
     * collapses to 0ms (instant / crossfade-only at call sites).
     */
    fun durationMillis(base: Int, reducedMotion: Boolean): Int =
        if (reducedMotion) 0 else base
}

/**
 * Reduced-motion flag provided by [ShoppiTheme] from the system
 * animator duration scale (M8 Task 7, spec motion paragraph):
 * animations collapse to instant/crossfade-only when the user has
 * disabled animations. Defaults to false where no theme provider
 * encloses the reader (previews, isolated component tests).
 */
val LocalShoppiReducedMotion = compositionLocalOf { false }

/** Reads the system animator duration scale once per [LocalContext]. */
@Composable
fun rememberShoppiReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        } catch (e: Settings.SettingNotFoundException) {
            false
        }
    }
}
