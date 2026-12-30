package com.juice.core.liquid

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The reward for a full meter: shake the phone to build pressure in the juice, and at full pressure all of
 * it explodes out of the top of the card, foam and juice, for about three seconds. The host empties the meter
 * when [step] reports the burst, which disarms the geyser; the explosion runs to its end all the same.
 *
 * Call [step] once per 60 Hz frame with the shake reading ([Froth.shake], 0 to 3). Drops are in dp from
 * the card's top-left corner, y down; negative y is above the card. Pure Kotlin so it can be unit tested.
 */
class Geyser(private val random: Random = Random.Default) {

    enum class Phase { IDLE, BUILDING, SPURTING, SETTLING }

    /** A blob of [foam], or else a drop of juice. */
    class Drop(var x: Float, var y: Float, var vx: Float, var vy: Float, val r: Float, val life: Int, val foam: Boolean) {
        var age = 0

        /** Opaque for most of its life, then fades out. */
        val alpha: Float get() = min(1f, (1f - age.toFloat() / life) / FADE)

        /** The radius to draw: a blob swells as it leaves the card and shrinks as it fades. */
        val size: Float get() = r * min(1f, 0.4f + age * 0.08f) * (0.4f + 0.6f * alpha)
    }

    val drops = ArrayList<Drop>()

    /** 0 to 1. Rises while shaken, leaks away when still, vents through the spurt. */
    var pressure = 0f; private set
    var phase = Phase.IDLE; private set
    private var cooldown = 0
    private var spurtFrames = 0

    /** True only while the meter is full. Turning it off lets the pressure out quietly, but never cuts an explosion short. */
    var armed = false
        set(value) {
            field = value
            if (!value && phase == Phase.BUILDING) { pressure = 0f; phase = Phase.IDLE }
        }

    /** Whether to show the big SHAKE prompt: armed and not being shaken. It is back once the pressure has leaked away. */
    val prompting: Boolean get() = armed && phase == Phase.IDLE

    /** Whether [step] still has anything to do. */
    val busy: Boolean get() = armed || phase != Phase.IDLE || drops.isNotEmpty()

    /** How hard the phone should buzz, 0 to 1: from the first shake until the last of the foam is gone. */
    val rumble: Float get() = when {
        phase == Phase.BUILDING -> 0.25f + 0.45f * pressure
        phase == Phase.SPURTING -> 0.4f + 0.6f * pressure
        drops.isNotEmpty() -> 0.25f
        else -> 0f
    }

    /** Advances one frame on a card [widthDp] wide. Returns true on the frame the juice bursts. */
    fun step(shake: Float, widthDp: Float): Boolean {
        var burst = false
        when (phase) {
            Phase.IDLE, Phase.BUILDING -> if (armed) {
                val push = max(0f, shake - SHAKE_MIN)
                pressure = if (push > 0f) min(1f, pressure + push * BUILD) else max(0f, pressure - LEAK)
                phase = if (pressure > 0f) Phase.BUILDING else Phase.IDLE
                if (pressure >= 1f) {
                    phase = Phase.SPURTING; burst = true; spurtFrames = 0
                    spray(widthDp, BLAST_DROPS)
                }
            }
            Phase.SPURTING -> {
                // It comes in gushes, weaker as the pressure drops.
                val gush = 0.75f + 0.25f * sin(spurtFrames++ * GUSH_RATE)
                spray(widthDp, (pressure * gush * DROPS_PER_FRAME + random.nextFloat()).toInt())
                pressure -= VENT
                if (pressure <= 0f) { pressure = 0f; phase = Phase.SETTLING; cooldown = COOLDOWN_FRAMES }
            }
            Phase.SETTLING -> if (cooldown > 0) cooldown-- else if (drops.isEmpty()) phase = Phase.IDLE
        }
        moveDrops()
        return burst
    }

    private fun spray(widthDp: Float, count: Int) {
        repeat(min(count, MAX_DROPS - drops.size)) {
            val spread = random.nextFloat() + random.nextFloat() - 1f // -1..1, peaked at the middle
            val power = 0.45f + 0.55f * pressure
            val kind = random.nextFloat()
            drops.add(when {
                // Juice: small, heavy, thrown right off the top of the screen, and it comes back down as rain.
                kind < JUICE_SHARE -> Drop(
                    x = widthDp * (0.5f + spread * 0.35f), y = 0f,
                    vx = spread * 5f + (random.nextFloat() - 0.5f) * 3f, vy = -power * (9f + random.nextFloat() * 15f),
                    r = 2.5f + random.nextFloat() * random.nextFloat() * 12f, life = 90 + random.nextInt(60), foam = false,
                )
                // Foam that wells over the edge and slides down the front of the card.
                kind < JUICE_SHARE + OOZE_SHARE -> Drop(
                    x = widthDp * random.nextFloat(), y = 4f,
                    vx = (random.nextFloat() - 0.5f) * 4f, vy = -power * (1f + random.nextFloat() * 5f),
                    r = 8f + random.nextFloat() * 14f, life = 70 + random.nextInt(70), foam = true,
                )
                // The foam jet: thrown up hard, stopped by the air, then drifting down.
                else -> Drop(
                    x = widthDp * (0.5f + spread * 0.4f), y = 0f,
                    vx = spread * 9f + (random.nextFloat() - 0.5f) * 4f, vy = -power * (6f + random.nextFloat() * 20f),
                    r = 5f + random.nextFloat() * random.nextFloat() * 17f, life = 70 + random.nextInt(60), foam = true,
                )
            })
        }
    }

    private fun moveDrops() {
        for (d in drops) {
            d.age++
            val drag = if (d.foam) FOAM_DRAG else JUICE_DRAG
            d.vx *= drag; d.vy = d.vy * drag + if (d.foam) FOAM_GRAVITY else GRAVITY
            d.x += d.vx; d.y += d.vy
        }
        drops.removeAll { it.age >= it.life }
    }

    companion object {
        /** Shake readings below this do not build pressure; it filters out a hand's tremble. */
        const val SHAKE_MIN = 0.5f
        /** Pressure per frame per unit of shake above [SHAKE_MIN]: about a second of hard shaking fills it. */
        const val BUILD = 0.007f
        /** Pressure lost per still frame: the prompt is back within a second and a half. */
        const val LEAK = 0.012f
        /** Pressure lost per frame while spurting: about three seconds of explosion. */
        const val VENT = 0.0056f
        const val COOLDOWN_FRAMES = 90
        /** Thrown at once on the frame it bursts. */
        const val BLAST_DROPS = 220
        const val DROPS_PER_FRAME = 20f
        const val MAX_DROPS = 1500
        /** Radians per frame: a gush about every half second. */
        const val GUSH_RATE = 0.21f
        const val JUICE_SHARE = 0.35f
        const val OOZE_SHARE = 0.2f
        /** dp per frame squared. */
        const val GRAVITY = 0.3f
        const val FOAM_GRAVITY = 0.13f
        /** Speed kept per frame. Foam is light, so the air stops it. */
        const val JUICE_DRAG = 0.995f
        const val FOAM_DRAG = 0.965f
        /** The share of a drop's life spent fading out. */
        const val FADE = 0.3f
    }
}
