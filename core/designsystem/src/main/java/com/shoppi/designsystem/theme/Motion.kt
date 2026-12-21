package com.shoppi.designsystem.theme

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * D3 motion tokens: every spec comes from [MaterialTheme.motionScheme], and
 * every spec collapses to [snap] when the system animator duration scale is
 * off ([LocalShoppiReducedMotion]). New callers use these scheme specs.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object ShoppiMotion {
    @Composable
    fun <T> fastSpatial(): FiniteAnimationSpec<T> {
        val scheme = MaterialTheme.motionScheme
        return motionSpecOrSnap(LocalShoppiReducedMotion.current) { scheme.fastSpatialSpec<T>() }
    }

    @Composable
    fun <T> defaultSpatial(): FiniteAnimationSpec<T> {
        val scheme = MaterialTheme.motionScheme
        return motionSpecOrSnap(LocalShoppiReducedMotion.current) { scheme.defaultSpatialSpec<T>() }
    }

    @Composable
    fun <T> slowSpatial(): FiniteAnimationSpec<T> {
        val scheme = MaterialTheme.motionScheme
        return motionSpecOrSnap(LocalShoppiReducedMotion.current) { scheme.slowSpatialSpec<T>() }
    }

    @Composable
    fun <T> fastEffects(): FiniteAnimationSpec<T> {
        val scheme = MaterialTheme.motionScheme
        return motionSpecOrSnap(LocalShoppiReducedMotion.current) { scheme.fastEffectsSpec<T>() }
    }

    @Composable
    fun <T> defaultEffects(): FiniteAnimationSpec<T> {
        val scheme = MaterialTheme.motionScheme
        return motionSpecOrSnap(LocalShoppiReducedMotion.current) { scheme.defaultEffectsSpec<T>() }
    }

    @Composable
    fun <T> slowEffects(): FiniteAnimationSpec<T> {
        val scheme = MaterialTheme.motionScheme
        return motionSpecOrSnap(LocalShoppiReducedMotion.current) { scheme.slowEffectsSpec<T>() }
    }

    /**
     * Looping shimmer spec for skeletons. `infiniteRepeatable` only accepts a
     * duration-based spec while M3's expressive effects spec is a spring, so the
     * duration is derived from the scheme when it is a tween and otherwise uses
     * the named expressive fallback here. All spec construction stays in this
     * object: components never hardcode a duration or easing.
     */
    @Composable
    fun shimmerEffectsSpec(): InfiniteRepeatableSpec<Float> {
        val spec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        val millis = (spec as? TweenSpec<*>)?.durationMillis
            ?: ExpressiveEffectsDurationMillis
        return infiniteRepeatable(
            animation = tween(durationMillis = millis),
            repeatMode = RepeatMode.Reverse,
        )
    }
}

/** Named fallback for expressive looping effects (springs have no duration). */
private const val ExpressiveEffectsDurationMillis = 900

/** Reduced motion collapses to an instant spec; otherwise use the M3 spec. */
internal fun <T> motionSpecOrSnap(
    reducedMotion: Boolean,
    spec: () -> FiniteAnimationSpec<T>,
): FiniteAnimationSpec<T> = if (reducedMotion) snap() else spec()

/** The system animator duration scale is "off" only at exactly zero. */
internal fun reducedMotionFromScale(scale: Float): Boolean = scale == 0f

/** Reads the live setting; a missing setting means full motion. */
internal fun readReducedMotion(resolver: ContentResolver): Boolean =
    try {
        reducedMotionFromScale(
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE),
        )
    } catch (e: Settings.SettingNotFoundException) {
        false
    }

/**
 * Reduced-motion flag provided by [ShoppiTheme]. A [ContentObserver] keeps
 * this live across changes to `animator_duration_scale` (e.g. developer
 * options or an accessibility service). Defaults to false where no theme
 * provider encloses the reader (previews, isolated component tests).
 */
val LocalShoppiReducedMotion = compositionLocalOf { false }

/** Observes the system animator duration scale for the lifetime of the effect. */
@Composable
fun rememberShoppiReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var reducedMotion by remember { mutableStateOf(readReducedMotion(resolver)) }

    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reducedMotion = readReducedMotion(resolver)
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        // The value may have changed between the first read and registration.
        reducedMotion = readReducedMotion(resolver)

        onDispose { resolver.unregisterContentObserver(observer) }
    }

    return reducedMotion
}
