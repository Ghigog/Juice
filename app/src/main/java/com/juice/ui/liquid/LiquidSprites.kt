package com.juice.ui.liquid

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.ColorInt
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A soap-bubble cell [n] px wide: [cream] body of opacity [body], tinted rim, bright highlight. */
internal fun foamCellBitmap(n: Int, @ColorInt cream: Int, @ColorInt accent: Int, @ColorInt deep: Int, body: Float = 0.5f): Bitmap =
    disc(n) { u, v, d ->
        val edge = smooth(0.62f, 0.92f, d) * (1 - smooth(0.92f, 1f, d))
        val hi = 1 - smooth(0f, 0.38f, hypot(u + 0.34f, v + 0.36f))
        val lo = (1 - smooth(0f, 0.3f, hypot(u - 0.38f, v - 0.42f))) * 0.5f
        fun ch(c: Float, a: Float, dk: Float): Float {
            val rim = c + (dk - c) * 0.35f
            val tint = c + (a - c) * 0.4f
            return min(1f, c * 0.96f * (1 - edge) + rim * edge + hi * 0.5f + tint * lo * 0.3f)
        }
        argb(min(1f, body + edge * 0.45f + hi * 0.4f), cream, accent, deep, ::ch)
    }

/** A drop of juice [n] px wide: [accent] body going [deep] towards the lower rim, with a [cream] highlight. */
internal fun juiceDropBitmap(n: Int, @ColorInt cream: Int, @ColorInt accent: Int, @ColorInt deep: Int): Bitmap =
    disc(n) { u, v, d ->
        val shade = smooth(0.3f, 1f, hypot(u + 0.2f, v + 0.3f) / 1.3f) * 0.8f
        val hi = (1 - smooth(0.05f, 0.34f, hypot(u + 0.36f, v + 0.4f))) * 0.85f
        fun ch(c: Float, a: Float, dk: Float): Float { val base = a + (dk - a) * shade; return base + (c - base) * hi }
        argb(1 - smooth(0.88f, 1f, d), cream, accent, deep, ::ch)
    }

/** An [n] px bitmap whose unit disc is coloured by [colour] of (x, y, distance from the centre), clear outside it. */
private inline fun disc(n: Int, colour: (Float, Float, Float) -> Int): Bitmap {
    val px = IntArray(n * n)
    for (j in 0 until n) for (i in 0 until n) {
        val u = (i + 0.5f) / n * 2 - 1; val v = (j + 0.5f) / n * 2 - 1
        val d = sqrt(u * u + v * v)
        px[j * n + i] = if (d > 1f) 0 else colour(u, v, d)
    }
    return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
}

private fun byte(v: Float) = (v.coerceIn(0f, 1f) * 255).roundToInt()

/** Runs [channel] on each of red, green and blue of the three colours, 0..1. */
private inline fun argb(alpha: Float, cream: Int, accent: Int, deep: Int, channel: (Float, Float, Float) -> Float): Int {
    return Color.argb(
        byte(alpha),
        byte(channel(Color.red(cream) / 255f, Color.red(accent) / 255f, Color.red(deep) / 255f)),
        byte(channel(Color.green(cream) / 255f, Color.green(accent) / 255f, Color.green(deep) / 255f)),
        byte(channel(Color.blue(cream) / 255f, Color.blue(accent) / 255f, Color.blue(deep) / 255f)),
    )
}

internal fun smooth(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
