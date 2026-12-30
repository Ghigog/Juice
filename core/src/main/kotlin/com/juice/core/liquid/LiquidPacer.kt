package com.juice.core.liquid

import kotlin.math.min

/**
 * Decides how many 60 Hz steps the juice takes each time its loop runs, from how much time has passed and how long
 * steps have been taking. Steps missed in a hiccup are caught up only when they fit in a frame. On a phone too slow
 * for that, the juice slows down a little instead of holding several steps back for one picture.
 */
class LiquidPacer {
    private var last = 0L
    private var owedMs = 0f
    private var stepCostMs = 0f

    /** Whether the last run took longer than a frame, so the next should start at once rather than wait for a vsync. */
    var behind = false; private set

    /** Forgets the time owed, for a loop that is starting or stopping. The cost of a step is remembered. */
    fun reset() { last = 0L; owedMs = 0f; behind = false }

    /** How many steps to take now, at [nowNanos]. The first call after a [reset] only starts the clock. */
    fun steps(nowNanos: Long): Int {
        if (last != 0L) owedMs += min(MAX_GAP_MS, (nowNanos - last) / 1e6f)
        last = nowNanos
        val affordable = if (stepCostMs <= 0f) MAX_STEPS else (STEP_MS / stepCostMs).toInt().coerceIn(1, MAX_STEPS)
        val steps = min((owedMs / STEP_MS).toInt(), affordable)
        // What cannot be caught up is let go, but for one step, so a late frame does not cost the juice speed.
        owedMs = min(owedMs - steps * STEP_MS, STEP_MS)
        return steps
    }

    /** Reports that the [steps] just taken took [nanos] in all. */
    fun took(steps: Int, nanos: Long) {
        val ms = nanos / 1e6f
        behind = ms >= STEP_MS
        if (steps == 0) return
        val each = ms / steps
        stepCostMs = if (stepCostMs == 0f) each else stepCostMs + (each - stepCostMs) * COST_SMOOTHING
    }

    companion object {
        const val STEP_MS = 1000f / 60f
        /** Steps one run may take to catch up. */
        const val MAX_STEPS = 3
        private const val MAX_GAP_MS = 100f
        private const val COST_SMOOTHING = 0.2f
    }
}
