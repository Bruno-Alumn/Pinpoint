package io.github.brunoalumn.pinpoint.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Shared motion specs for Pinpoint: critically-damped springs for spatial changes and crisp
 * emphasized fades for mode/tab switches so controls glide without bounce or sluggishness.
 */
internal object PinpointMotion {

    val dockSizeSpec = spring<IntSize>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    val slideSpring = spring<IntOffset>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    val expandEnter: EnterTransition = fadeIn(tween(180, easing = LinearOutSlowInEasing)) +
        expandVertically(animationSpec = dockSizeSpec, expandFrom = Alignment.Top)

    val expandExit: ExitTransition = fadeOut(tween(130, easing = FastOutLinearInEasing)) +
        shrinkVertically(animationSpec = dockSizeSpec, shrinkTowards = Alignment.Top)

    val pillEnter: EnterTransition = fadeIn(tween(180, easing = LinearOutSlowInEasing)) +
        scaleIn(initialScale = 0.92f, animationSpec = tween(200, easing = FastOutSlowInEasing)) +
        slideInVertically(animationSpec = slideSpring) { -it / 3 }

    val pillExit: ExitTransition = fadeOut(tween(140, easing = FastOutLinearInEasing)) +
        scaleOut(targetScale = 0.94f, animationSpec = tween(140, easing = FastOutLinearInEasing)) +
        slideOutVertically(animationSpec = tween(140, easing = FastOutLinearInEasing)) { -it / 3 }

    fun screenEnter(wide: Boolean, rtl: Boolean = false): EnterTransition = if (wide) {
        fadeIn(tween(200, easing = LinearOutSlowInEasing)) +
            slideInHorizontally(animationSpec = slideSpring) { if (rtl) it / 4 else -it / 4 }
    } else {
        fadeIn(tween(190, easing = LinearOutSlowInEasing)) +
            slideInVertically(animationSpec = slideSpring) { it / 20 }
    }

    fun screenExit(wide: Boolean, rtl: Boolean = false): ExitTransition = if (wide) {
        fadeOut(tween(150, easing = FastOutLinearInEasing)) +
            slideOutHorizontally(animationSpec = tween(170, easing = FastOutLinearInEasing)) { if (rtl) it / 4 else -it / 4 }
    } else {
        fadeOut(tween(140, easing = FastOutLinearInEasing)) +
            slideOutVertically(animationSpec = tween(160, easing = FastOutLinearInEasing)) { it / 24 }
    }

    fun modeCrossfade(): ContentTransform =
        (fadeIn(tween(180, delayMillis = 40, easing = LinearOutSlowInEasing)))
            .togetherWith(fadeOut(tween(120, easing = FastOutLinearInEasing)))

    fun barSwap(enteringDirections: Boolean): ContentTransform {
        val dir = if (enteringDirections) -1 else 1
        return (fadeIn(tween(190, easing = LinearOutSlowInEasing)) +
            slideInVertically(tween(210, easing = FastOutSlowInEasing)) { dir * it / 8 })
            .togetherWith(
                fadeOut(tween(130, easing = FastOutLinearInEasing)) +
                    slideOutVertically(tween(140, easing = FastOutLinearInEasing)) { -dir * it / 10 },
            )
    }
}
