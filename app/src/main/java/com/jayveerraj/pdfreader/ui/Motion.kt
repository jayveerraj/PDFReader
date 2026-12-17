package com.jayveerraj.pdfreader.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

private const val SCREEN_MS = 250
private const val INTRO_ITEM_MS = 300
private const val INTRO_STAGGER_MS = 40
private const val INTRO_MAX_STAGGERED = 6
private const val INTRO_TOTAL_MS = INTRO_ITEM_MS + INTRO_STAGGER_MS * INTRO_MAX_STAGGERED

/** Opening a screen (non-null target) grows it in from slightly smaller; closing does the reverse. */
fun <S> AnimatedContentTransitionScope<S?>.screenTransition(): ContentTransform {
    val fade = tween<Float>(SCREEN_MS)
    val slide = tween<IntOffset>(SCREEN_MS)
    return if (targetState != null) {
        fadeIn(fade) + scaleIn(fade, initialScale = 0.96f) + slideInVertically(slide) { it / 32 } togetherWith
            fadeOut(tween(SCREEN_MS / 2))
    } else {
        fadeIn(fade) togetherWith
            fadeOut(fade) + scaleOut(fade, targetScale = 0.96f) + slideOutVertically(slide) { it / 32 }
    }
}

/** Runs once per composition of the list; items read it in their draw layer, so nothing recomposes. */
@Composable
fun rememberIntroProgress(): State<Float> {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, tween(INTRO_TOTAL_MS, easing = LinearEasing)) }
    return progress.asState()
}

/** Fades and slides the item at [index] in, a little after the one before it. */
fun Modifier.introItem(progress: State<Float>, index: Int): Modifier = graphicsLayer {
    val start = index.coerceAtMost(INTRO_MAX_STAGGERED) * INTRO_STAGGER_MS
    val t = ((progress.value * INTRO_TOTAL_MS - start) / INTRO_ITEM_MS).coerceIn(0f, 1f)
    val eased = FastOutSlowInEasing.transform(t)
    alpha = eased
    translationY = (1f - eased) * 16.dp.toPx()
}

@Composable
fun Modifier.pressScale(interactionSource: InteractionSource): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.98f else 1f, label = "pressScale")
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
