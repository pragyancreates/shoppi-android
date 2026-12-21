package com.shoppi.designsystem.theme

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.unit.IntOffset

/** The four callbacks accepted by a Compose NavHost. */
class ShoppiNavTransitions<S> internal constructor(
    val enterTransition: AnimatedContentTransitionScope<S>.() -> EnterTransition,
    val exitTransition: AnimatedContentTransitionScope<S>.() -> ExitTransition,
    val popEnterTransition: AnimatedContentTransitionScope<S>.() -> EnterTransition,
    val popExitTransition: AnimatedContentTransitionScope<S>.() -> ExitTransition,
)

/**
 * Call `rememberShoppiNavTransitions<NavBackStackEntry>()` beside the host, then
 * pass its four callbacks to NavHost. Forward and back mirror each other and
 * follow layout direction. The callbacks stay stable while reading the latest
 * specs and reduced-motion setting, without recreating the navigation graph.
 */
@Composable
fun <S> rememberShoppiNavTransitions(): ShoppiNavTransitions<S> {
    val motion = rememberUpdatedState(
        NavMotion(
            reduced = LocalShoppiReducedMotion.current,
            effects = ShoppiMotion.defaultEffects(),
            spatial = ShoppiMotion.defaultSpatial(),
        ),
    )
    return remember {
        ShoppiNavTransitions(
            enterTransition = { motion.value.enter(this, SlideDirection.Start) },
            exitTransition = { motion.value.exit(this, SlideDirection.Start) },
            popEnterTransition = { motion.value.enter(this, SlideDirection.End) },
            popExitTransition = { motion.value.exit(this, SlideDirection.End) },
        )
    }
}

internal data class NavMotion(
    val reduced: Boolean,
    val effects: FiniteAnimationSpec<Float>,
    val spatial: FiniteAnimationSpec<IntOffset>,
) {
    fun enter(scope: AnimatedContentTransitionScope<*>, direction: SlideDirection): EnterTransition =
        if (reduced) EnterTransition.None else {
            fadeIn(animationSpec = effects) + scope.slideIntoContainer(direction, spatial)
        }

    fun exit(scope: AnimatedContentTransitionScope<*>, direction: SlideDirection): ExitTransition =
        if (reduced) ExitTransition.None else {
            fadeOut(animationSpec = effects) + scope.slideOutOfContainer(direction, spatial)
        }
}
