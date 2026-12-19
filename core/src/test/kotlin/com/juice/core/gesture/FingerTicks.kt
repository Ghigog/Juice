package com.juice.core.gesture

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ticks as a finger draws them on a phone: densely sampled, a little jittery, sometimes with a slightly rounded bottom, a
 * bowed or steep upstroke, and a small flick where the finger lands or lifts. Seeded, so the set never changes.
 */
internal object FingerTicks {
    /** Ticks whose upstroke is [upRatio] times the downstroke and whose bottom is rounded by up to [round] of it. */
    fun generate(
        count: Int,
        seed: Int,
        upRatio: ClosedFloatingPointRange<Double> = 1.0..3.0,
        round: ClosedFloatingPointRange<Double> = 0.0..0.2,
    ): List<List<GesturePoint>> {
        val random = Random(seed)
        return List(count) { tick(random, upRatio, round) }
    }

    /** Wonky Us: near-vertical sides, either leaning right, joined by a round bottom, the right side often longer. */
    fun us(count: Int, seed: Int): List<List<GesturePoint>> {
        val random = Random(seed)
        return List(count) { u(random) }
    }

    private fun u(random: Random): List<GesturePoint> = with(random) {
        val radius = between(15.0, 50.0)
        val left = radius * between(0.8, 3.0)
        val right = left * between(0.9, 2.0)
        val leanLeft = between(-0.1, 0.35)
        val leanRight = between(0.0, 0.45)
        val jitter = between(0.3, 1.5)
        val ox = between(50.0, 600.0)
        val oy = between(200.0, 1200.0)
        val ideal = mutableListOf<GesturePoint>()
        val bottomLeft = GesturePoint(ox + left * leanLeft, oy + left)
        line(GesturePoint(ox, oy), bottomLeft, 0.0, 1.0, 3.0, ideal)
        val centre = GesturePoint(bottomLeft.x + radius, bottomLeft.y)
        val arcSteps = (PI * radius / 3.0).toInt().coerceAtLeast(4)
        for (i in 1..arcSteps) {
            val angle = PI - PI * i / arcSteps
            ideal.add(GesturePoint(centre.x + radius * cos(angle), centre.y + radius * sin(angle)))
        }
        val bottomRight = ideal.last()
        line(bottomRight, GesturePoint(bottomRight.x + right * leanRight, bottomRight.y - right), 0.0, 1.0, 3.0, ideal)
        ideal.map { GesturePoint(it.x + between(-jitter, jitter), it.y + between(-jitter, jitter)) }
    }

    private fun Random.between(from: Double, to: Double) = from + nextDouble() * (to - from)

    private fun tick(
        random: Random,
        upRatio: ClosedFloatingPointRange<Double>,
        roundShare: ClosedFloatingPointRange<Double>,
    ): List<GesturePoint> = with(random) {
        val downAngle = between(30.0, 85.0) * PI / 180
        val upAngle = between(30.0, 80.0) * PI / 180
        val downLength = between(40.0, 150.0)
        val upLength = downLength * between(upRatio.start, upRatio.endInclusive)
        val round = between(roundShare.start, roundShare.endInclusive) * downLength
        val bow = between(-0.08, 0.08) * upLength
        val jitter = between(0.3, 1.8)
        val step = between(1.5, 6.0)
        val ox = between(50.0, 600.0)
        val oy = between(200.0, 1200.0)

        val corner = GesturePoint(ox + downLength * cos(downAngle), oy + downLength * sin(downAngle))
        val end = GesturePoint(corner.x + upLength * cos(upAngle), corner.y - upLength * sin(upAngle))
        val ideal = mutableListOf<GesturePoint>()
        // Downstroke up to where the rounding starts.
        val downStop = 1 - round / downLength
        line(GesturePoint(ox, oy), corner, 0.0, downStop, step, ideal)
        // Rounded bottom: a quadratic curve through the corner region.
        val a = ideal.last()
        val b = GesturePoint(corner.x + round * cos(upAngle), corner.y - round * sin(upAngle))
        val curveSteps = (round / step).toInt().coerceAtLeast(1) * 2
        for (i in 1..curveSteps) {
            val t = i.toDouble() / curveSteps
            val x = (1 - t) * (1 - t) * a.x + 2 * (1 - t) * t * corner.x + t * t * b.x
            val y = (1 - t) * (1 - t) * a.y + 2 * (1 - t) * t * corner.y + t * t * b.y
            ideal.add(GesturePoint(x, y))
        }
        // Upstroke, bowed sideways by a sine.
        val upFrom = ideal.last()
        val length = hypot(end.x - upFrom.x, end.y - upFrom.y)
        val nx = -(end.y - upFrom.y) / length
        val ny = (end.x - upFrom.x) / length
        val n = (length / step).toInt().coerceAtLeast(2)
        for (i in 1..n) {
            val t = i.toDouble() / n
            val off = bow * sin(PI * t)
            ideal.add(GesturePoint(upFrom.x + (end.x - upFrom.x) * t + nx * off, upFrom.y + (end.y - upFrom.y) * t + ny * off))
        }
        // A small flick as the finger lands.
        if (nextBoolean()) {
            val flick = between(3.0, 8.0)
            val dir = between(-PI, PI)
            ideal.add(0, GesturePoint(ox + flick * cos(dir), oy + flick * sin(dir)))
        }
        // A small flick as the finger lifts.
        if (nextBoolean()) {
            val flick = between(3.0, 10.0)
            val dir = between(-PI, PI)
            ideal.add(GesturePoint(end.x + flick * cos(dir), end.y + flick * sin(dir)))
        }
        ideal.map { GesturePoint(it.x + between(-jitter, jitter), it.y + between(-jitter, jitter)) }
    }

    private fun line(from: GesturePoint, to: GesturePoint, t0: Double, t1: Double, step: Double, out: MutableList<GesturePoint>) {
        val n = ((t1 - t0) * hypot(to.x - from.x, to.y - from.y) / step).toInt().coerceAtLeast(1)
        for (i in 0..n) {
            val t = t0 + (t1 - t0) * i / n
            out.add(GesturePoint(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t))
        }
    }
}
