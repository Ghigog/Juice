package com.juice.ui.overlay

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.juice.R
import com.juice.core.liquid.Geyser
import com.juice.feedback.FeedbackEvent
import kotlin.math.min

const val TAG_SHAKE_PROMPT = "shake_prompt"

private const val STEP_MS = 1000f / 60f

/** True while the meter reads 100%, rounded the way the hydration label rounds it; 99% is not full. */
internal fun shakeArmed(fill: Float): Boolean = Math.round(fill * 100) >= 100

/** Steps between two buzzes: 200 ms, well inside [com.juice.feedback.RUMBLE_MILLIS], so they run together into one. */
private const val RUMBLE_STEPS = 12

/**
 * The full meter's reward, over the centre card: a big SHAKE prompt that goes as soon as the phone is shaken,
 * and a [Geyser] that builds pressure from [OverlayActions.shake], buzzing throughout. Once it is full,
 * [OverlayActions.onErupt] empties the meter and shoots the juice out of the top of the card. The juice in the air
 * ([OverlayActions.drawSpray]) flies all over the screen, so nothing here clips. Off under reduce motion, since shaking does nothing then.
 */
@Composable
internal fun ShakeReward(hud: Hud, reduceMotion: Boolean, actions: OverlayActions, modifier: Modifier = Modifier) {
    val armed = shakeArmed(hud.fill) && !reduceMotion
    val geyser = remember { Geyser() }
    var prompting by remember { mutableStateOf(false) }
    var frame by remember { mutableIntStateOf(0) }
    Box(modifier) {
        val current by rememberUpdatedState(actions)
        LaunchedEffect(armed) {
            geyser.armed = armed
            prompting = geyser.prompting
            var last = -1L
            var acc = 0f
            var untilRumble = 0
            while (geyser.busy) {
                val now = withInfiniteFrameNanos { it }
                if (last >= 0) acc += min(100f, (now - last) / 1e6f)
                last = now
                var steps = 0
                while (acc >= STEP_MS && steps < 3) {
                    if (geyser.step(current.shake(), current.spraying())) {
                        current.onErupt()
                        current.feedback(FeedbackEvent.SATIATED_PEAK)
                        untilRumble = 0
                    }
                    if (geyser.rumble == 0f) untilRumble = 0
                    else if (untilRumble-- == 0) { current.rumble(geyser.rumble); untilRumble = RUMBLE_STEPS - 1 }
                    acc -= STEP_MS; steps++
                }
                if (steps == 3) acc = 0f
                prompting = geyser.prompting
                if (geyser.erupting) frame++
            }
            prompting = geyser.prompting
            frame++
        }
        Canvas(Modifier.fillMaxSize()) {
            frame // redraw as the juice flies
            if (geyser.erupting) drawIntoCanvas { current.drawSpray(it.nativeCanvas) }
        }
        if (prompting) ShakePrompt(hud.accent, Modifier.align(Alignment.Center))
    }
}

/** Big wobbling letters. */
@Composable
private fun ShakePrompt(accent: Color, modifier: Modifier) {
    val wobble by rememberInfiniteTransition(label = "shake").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(140), RepeatMode.Reverse), label = "wobble",
    )
    Box(modifier) {
        Text(
            stringResource(R.string.overlay_shake),
            fontSize = JuiceType.Spurt,
            fontWeight = FontWeight.Black,
            letterSpacing = 4.sp,
            color = Color.White,
            style = LocalTextStyle.current.merge(TextStyle(shadow = Shadow(accent.copy(alpha = 0.9f), Offset(0f, 4f), 18f))),
            modifier = Modifier
                .graphicsLayer { rotationZ = wobble * 4f }
                .testTag(TAG_SHAKE_PROMPT),
        )
    }
}
