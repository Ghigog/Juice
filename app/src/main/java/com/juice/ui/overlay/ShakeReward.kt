package com.juice.ui.overlay

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as NativeCanvas
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.juice.R
import com.juice.core.liquid.Geyser
import com.juice.feedback.FeedbackEvent
import com.juice.ui.face.FaceColors
import com.juice.ui.liquid.QuadBatch
import com.juice.ui.liquid.foamCellBitmap
import com.juice.ui.liquid.juiceDropBitmap
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

const val TAG_SHAKE_PROMPT = "shake_prompt"

private const val STEP_MS = 1000f / 60f

/** True while the meter reads 100%, rounded the way the hydration label rounds it; 99% is not full. */
internal fun shakeArmed(fill: Float): Boolean = Math.round(fill * 100) >= 100

/** The geyser's drops are drawn from bitmaps this wide. */
private const val SPRITE_PX = 96

/** Steps between two buzzes: 200 ms, well inside [com.juice.feedback.RUMBLE_MILLIS], so they run together into one. */
private const val RUMBLE_STEPS = 12

/**
 * The full meter's reward, over the centre card: a big SHAKE prompt that goes as soon as the phone is shaken,
 * and a [Geyser] that builds pressure from [OverlayActions.shake] and, once full, explodes foam and juice out of
 * the top of the card, buzzing throughout. [OverlayActions.onErupt] empties the meter. The spray flies all over the
 * screen, so nothing here clips. Off under reduce motion, since shaking does nothing then.
 */
@Composable
internal fun ShakeReward(hud: Hud, reduceMotion: Boolean, actions: OverlayActions, modifier: Modifier = Modifier, random: Random = Random.Default) {
    val armed = shakeArmed(hud.fill) && !reduceMotion
    val geyser = remember { Geyser(random) }
    var prompting by remember { mutableStateOf(false) }
    var frame by remember { mutableIntStateOf(0) }
    BoxWithConstraints(modifier) {
        val width by rememberUpdatedState(maxWidth.value)
        val current by rememberUpdatedState(actions)
        val spray = remember(hud.accent, hud.deep) { lazy(LazyThreadSafetyMode.NONE) { SprayPainter(hud.accent, hud.deep) } }
        LaunchedEffect(armed) {
            if (armed) spray.value // painted ahead of the burst, and never for a meter that is not full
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
                    if (geyser.step(current.shake(), width)) {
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
                if (geyser.drops.isNotEmpty()) frame++
            }
            prompting = geyser.prompting
            frame++
        }
        Canvas(Modifier.fillMaxSize()) {
            frame // redraw as the drops move
            if (geyser.drops.isNotEmpty()) drawIntoCanvas { spray.value.draw(it.nativeCanvas, geyser.drops, density) }
        }
        if (prompting) ShakePrompt(hud.accent, Modifier.align(Alignment.Center))
    }
}

/** Bubbles drawn for each blob of foam: a big one with smaller ones clustered on it, so the spray reads as froth. */
private const val CELLS = 4
private val CELL_X = floatArrayOf(0f, 0.75f, -0.7f, 0.1f)
private val CELL_Y = floatArrayOf(0f, -0.35f, -0.25f, 0.8f)
private val CELL_R = floatArrayOf(0.85f, 0.5f, 0.42f, 0.55f)

/** Draws the geyser's drops in two calls, the foam and then the juice over it, however many there are. */
private class SprayPainter(accent: Color, deep: Color) {
    private val foam = spritePaint(foamCellBitmap(SPRITE_PX, FaceColors.Cream.toArgb(), accent.toArgb(), accent.toArgb(), body = 0.85f))
    private val juice = spritePaint(juiceDropBitmap(SPRITE_PX, FaceColors.Cream.toArgb(), accent.toArgb(), deep.toArgb()))
    private val batch = QuadBatch(Geyser.MAX_DROPS * CELLS, SPRITE_PX.toFloat())

    private fun spritePaint(bitmap: Bitmap) = Paint().apply {
        isFilterBitmap = true
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    fun draw(canvas: NativeCanvas, drops: List<Geyser.Drop>, density: Float) {
        batch.clear()
        for (d in drops) if (d.foam) {
            val r = d.size * density
            // Each cluster starts at an angle of its own, taken from its size, and tumbles slowly.
            val turn = d.r * 97f + d.age * 0.03f
            val ux = cos(turn) * r; val uy = sin(turn) * r
            for (c in 0 until CELLS) {
                val x = CELL_X[c] * ux - CELL_Y[c] * uy; val y = CELL_X[c] * uy + CELL_Y[c] * ux
                batch.add(d.x * density + x, d.y * density + y, CELL_R[c] * r, tint(d))
            }
        }
        batch.draw(canvas, foam)
        batch.clear()
        for (d in drops) if (!d.foam) batch.add(d.x * density, d.y * density, d.size * density, tint(d))
        batch.draw(canvas, juice)
    }

    private fun tint(d: Geyser.Drop): Int = Color.White.copy(alpha = d.alpha).toArgb()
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
