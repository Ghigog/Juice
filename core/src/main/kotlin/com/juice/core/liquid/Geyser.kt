package com.juice.core.liquid

import kotlin.math.max
import kotlin.math.min

/**
 * The reward for a full meter: shake the phone to build pressure in the juice, and at full pressure it bursts.
 * This keeps the pressure, the prompt and the buzz; the eruption itself is [LiquidEngine.erupt]. The host empties
 * the meter when [step] reports the burst, which disarms the geyser; the eruption runs to its end all the same.
 *
 * Call [step] once per 60 Hz frame with the shake reading ([Froth.shake], 0 to 3).
 */
class Geyser {

    enum class Phase { IDLE, BUILDING, SPURTING, SETTLING }

    /** 0 to 1. Rises while shaken, leaks away when still, vents through the spurt. */
    var pressure = 0f; private set
    var phase = Phase.IDLE; private set
    private var cooldown = 0

    /** True only while the meter is full. Turning it off lets the pressure out quietly, but never cuts an eruption short. */
    var armed = false
        set(value) {
            field = value
            if (!value && phase == Phase.BUILDING) { pressure = 0f; phase = Phase.IDLE }
        }

    /** Whether to show the big SHAKE prompt: armed and not being shaken. It is back once the pressure has leaked away. */
    val prompting: Boolean get() = armed && phase == Phase.IDLE

    /** Whether [step] still has anything to do. */
    val busy: Boolean get() = armed || phase != Phase.IDLE

    /** Whether there is an eruption to draw. */
    val erupting: Boolean get() = phase == Phase.SPURTING || phase == Phase.SETTLING

    /** How hard the phone should buzz, 0 to 1: from the first shake until the last of the foam is gone. */
    val rumble: Float get() = when (phase) {
        Phase.IDLE -> 0f
        Phase.BUILDING -> 0.25f + 0.45f * pressure
        Phase.SPURTING -> 0.4f + 0.6f * pressure
        Phase.SETTLING -> 0.25f
    }

    /** Advances one frame; [spraying] is whether juice is still in the air. Returns true on the frame the juice bursts. */
    fun step(shake: Float, spraying: Boolean): Boolean {
        when (phase) {
            Phase.IDLE, Phase.BUILDING -> if (armed) {
                val push = max(0f, shake - SHAKE_MIN)
                pressure = if (push > 0f) min(1f, pressure + push * BUILD) else max(0f, pressure - LEAK)
                phase = if (pressure > 0f) Phase.BUILDING else Phase.IDLE
                if (pressure >= 1f) { phase = Phase.SPURTING; return true }
            }
            Phase.SPURTING -> {
                pressure -= 1f / LiquidEngine.VENT_FRAMES
                if (pressure <= 0f) { pressure = 0f; phase = Phase.SETTLING; cooldown = SETTLE_FRAMES }
            }
            Phase.SETTLING -> if (!spraying || --cooldown <= 0) phase = Phase.IDLE
        }
        return false
    }

    companion object {
        /** Shake readings below this do not build pressure; it filters out a hand's tremble. */
        const val SHAKE_MIN = 0.5f
        /** Pressure per frame per unit of shake above [SHAKE_MIN]: about a second of hard shaking fills it. */
        const val BUILD = 0.007f
        /** Pressure lost per still frame: the prompt is back within a second and a half. */
        const val LEAK = 0.012f
        /** The eruption's overtime and the longest-lived spray together end sooner than this after the spurt. */
        const val SETTLE_FRAMES = LiquidEngine.MAX_OVERTIME + 180
    }
}
