package com.brawlssr.builder

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Press feedback with a little depth: the element scales down and tips back in 3D (a slight
 * rotation around the X axis with camera distance), springs back on release, and ticks.
 */
@Composable
internal fun Modifier.pressable(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val view = LocalView.current
    val density = LocalDensity.current.density
    val scale by animateFloatAsState(if (pressed) 0.965f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "pressScale")
    val tilt by animateFloatAsState(if (pressed) 5f else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "pressTilt")
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            rotationX = tilt
            cameraDistance = 14f * density
        }
        .clickable(interactionSource = source, indication = null) {
            UiFeel.tick(view)
            onClick()
        }
}

/** Fades and floats an element in once, when it first appears. */
@Composable
internal fun Modifier.appear(delayMillis: Int = 0): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(durationMillis = 360, delayMillis = delayMillis, easing = FastOutSlowInEasing))
    }
    val density = LocalDensity.current.density
    return this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 14f * density
    }
}

/** Soft elevation with a lit top edge so cards read as layers floating above the background. */
internal fun Modifier.floatingCard(radius: Int = 14): Modifier =
    this.shadow(10.dp, RoundedCornerShape(radius.dp), ambientColor = Color(0x66000000), spotColor = Color(0xAA000000))

/** Slowly orbiting colored glows behind a header: a calm, spatial background. */
@Composable
internal fun Modifier.aurora(): Modifier {
    val transition = rememberInfiniteTransition(label = "aurora")
    val phase by transition.animateFloat(0f, 6.2831855f, infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Restart), label = "auroraPhase")
    return this.drawBehind {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.radialGradient(
                listOf(Color(0x55B8F36B), Color.Transparent),
                center = Offset(w * (0.25f + 0.12f * cos(phase)), h * (0.35f + 0.2f * sin(phase))),
                radius = w * 0.55f
            )
        )
        drawRect(
            Brush.radialGradient(
                listOf(Color(0x442F81F7), Color.Transparent),
                center = Offset(w * (0.8f - 0.12f * sin(phase)), h * (0.6f + 0.2f * cos(phase))),
                radius = w * 0.5f
            )
        )
    }
}

/** Pulsing alpha for "something is happening" indicators. */
@Composable
internal fun Modifier.pulse(active: Boolean): Modifier {
    if (!active) return this
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(0.45f, 1f, infiniteRepeatable(tween(850, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulseAlpha")
    return this.graphicsLayer { this.alpha = alpha }
}

/** Shimmering placeholder card shown while a list loads. */
@Composable
internal fun SkeletonCard(lines: Int = 2) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "skeletonAlpha")
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).graphicsLayer { this.alpha = alpha }.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(0.55f).height(13.dp).background(Line, RoundedCornerShape(6.dp)))
        repeat(lines) { i ->
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(if (i == lines - 1) 0.35f else 0.8f).height(10.dp).background(Line.copy(alpha = 0.7f), RoundedCornerShape(5.dp)))
        }
    }
}
