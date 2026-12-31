package com.juice.core.liquid

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ties the sim, froth, input and sleeping together. Call [tick] at 60 Hz.
 * Everything is in dp. Pure Kotlin, no Android dependencies.
 *
 * The Thirst Meter sets how much juice there is through [fill] and [fillTo]; a full meter fills the glass.
 * New particles stream in from the side opposite gravity, a few a frame; drained ones leave from the surface.
 *
 * Shallow juice comes to rest and sleeps on its own, only once it is level. Deep juice can keep stirring faintly inside,
 * so after [IDLE_FRAMES] with no tilt, touch, kick or pour the
 * engine sleeps anyway and the juice holds still until something moves it.
 */
class LiquidEngine(widthDp: Float, heightDp: Float, private val random: Random = Random.Default) {
    val sim = LiquidSim(widthDp, heightDp, random)
    val froth = Froth(sim, random)

    /** The juice an eruption has thrown out of the top, still in the air. */
    val spray = Spray(random)

    /** Gravity in g, screen axes (x right, y down). z is into the screen. Set from the accelerometer. */
    var gx = 0f; private set
    var gy = 1f; private set
    var gz = 0f; private set
    private var rawGx = 0f; private var rawGy = 1f; private var rawGz = 0f

    /** Reduce motion turns this off: gravity stays straight down and touches, kicks and shakes do nothing. */
    var motion = true
        set(value) { if (value == field) return; field = value; applyGravity(); if (!value) fingerDown = false; wake() }

    /** Foam, bubbles and pops. Off clears them at once. */
    var frothEnabled = true
        set(value) { if (value == field) return; field = value; if (!value) froth.reset() }

    var sleeping = false; private set
    private var calmFrames = 0
    private var idleFrames = 0
    private var inputGx = 0f; private var inputGy = 1f
    private var sleepGx = 0f; private var sleepGy = 1f

    private var fingerDown = false
    private var fx = 0f; private var fy = 0f; private var ftx = 0f; private var fty = 0f
    var fingerRadius = 32f

    /** Particles still to stream in. */
    var pending = 0; private set

    /** Frames left of an eruption, a few more if there is still juice to come: until then the juice blows out of the top, down to [ventTo] particles. */
    private var ventFrames = 0
    private var ventTo = 0
    /** Juice in the glass when the eruption began. */
    private var ventFrom = 0
    private var overtime = 0

    /** True until an eruption is over and the last of its spray is gone. */
    val erupting: Boolean get() = ventFrames > 0 || spray.count > 0

    /** How far an eruption has let the juice loose, 0 to 1: rises over its first moments, back to 0 once it is over. */
    val loose: Float get() = if (erupting) min(1f, (VENT_FRAMES - ventFrames) / LOOSEN_FRAMES) else 0f

    /** Where the light playing in the juice has got to: it moves on with the juice, so it comes to rest with it. */
    var shimmer = 0f; private set

    fun setGravity(x: Float, y: Float, z: Float) { rawGx = x; rawGy = y; rawGz = z; applyGravity() }

    private fun applyGravity() {
        if (motion) { gx = rawGx; gy = rawGy; gz = rawGz } else { gx = 0f; gy = 1f; gz = 0f }
    }

    /** True if the current gravity would wake a sleeping sim. Use it to restart your frame loop. */
    fun wantsToWake() = sleeping && hypot(gx - sleepGx, gy - sleepGy) > 0.04f

    /** Fills the glass with [particles] at once, already resting (a slab on the low side, or a disc when lying flat). */
    fun pour(particles: Int) {
        val flat = hypot(gx, gy) < 0.12f
        sim.fill(particles, centre = flat); froth.reset(); pending = 0; ventFrames = 0; sim.openTop = false; wake()
    }

    /** Fills the glass to [fill] (0 to 1) at once. */
    fun fill(fill: Float) = pour(particlesFor(fill, sim.width, sim.height, sim.p.h))

    /** Heads for [fill] (0 to 1): juice streams in or drains from the surface. */
    fun fillTo(fill: Float) = pourTo(particlesFor(fill, sim.width, sim.height, sim.p.h))

    /** Switches to [quality]'s particle size and refills the glass to [fill] at once, already resting. */
    fun setQuality(quality: LiquidQuality, fill: Float) {
        if (quality.h == sim.p.h) return
        sim.setRadius(quality.h)
        fill(fill)
    }

    /** Streams juice in, or drains it from the surface, until there are [particles]; during an eruption, once that is over. */
    fun pourTo(particles: Int) {
        val target = particles.coerceIn(0, LiquidSim.CAPACITY)
        if (ventFrames > 0) { ventTo = target; return }
        if (target < sim.count) {
            val (nx, ny) = down()
            sim.removeTop(sim.count - target, nx, ny)
            pending = 0
        } else pending = target - sim.count
        wake()
    }

    /** The juice it is heading for: what is in the glass plus what is still streaming in. */
    val target: Int get() = sim.count + pending

    /**
     * Fits the glass to a new size. With [fill] (0 to 1) the juice is refilled to that level of the new glass at once,
     * already resting: a wider glass (the centre card when its category has no items) needs more juice to show the same level.
     */
    fun resize(wDp: Float, hDp: Float, fill: Float? = null) {
        val changed = wDp != sim.width || hDp != sim.height
        sim.resize(wDp, hDp)
        if (changed && fill != null) fill(fill) else wake()
    }

    fun touchDown(x: Float, y: Float) {
        if (!motion) return
        fingerDown = true; fx = x; fy = y; ftx = x; fty = y; wake()
    }
    fun touchMove(x: Float, y: Float) { ftx = x; fty = y }
    fun touchUp() { fingerDown = false }

    /** Sloshes the juice sideways (across gravity) by [velocity]; positive is to the right when upright. */
    fun kick(velocity: Float) {
        if (!motion || velocity == 0f) return
        val (nx, ny) = down()
        sim.impulse(ny * velocity * KICK_SCALE, -nx * velocity * KICK_SCALE)
        if (frothEnabled) froth.agitate(abs(velocity) * KICK_FROTH)
        wake()
    }

    /** Stirs up a burst of foam and bubbles, e.g. on reaching Satiated. */
    fun splash(amount: Float) {
        if (!frothEnabled) return
        froth.agitate(amount); wake()
    }

    /**
     * The geyser's burst: heaves the juice up against gravity, froths it hard and blows all of it out of the top
     * over [VENT_FRAMES], into [spray]. Nothing under reduce motion.
     */
    fun erupt(strength: Float) {
        if (!motion) return
        val (nx, ny) = down()
        sim.impulse(-nx * strength, -ny * strength)
        if (frothEnabled) froth.agitate(3f)
        pending = 0; ventTo = 0; ventFrom = sim.count; ventFrames = VENT_FRAMES; sim.openTop = true
        wake()
    }

    /**
     * One frame of an eruption, before the sim steps: a jet drives the juice in the middle of the glass up through
     * the open top in a column, faster and frothier the higher it gets, while the rest sinks and is drawn in at its
     * foot. It comes in gushes and weakens as the glass empties.
     */
    private fun jet() {
        if (ventFrames == 0) return
        val t = 1f - ventFrames.toFloat() / VENT_FRAMES
        // Behind on emptying the glass, the jet reaches wider and lifts the juice at the bottom harder, so none is left over.
        val left = (sim.count - ventTo).toFloat() / max(1, ventFrom)
        val late = ((left - (1f - t / 0.9f).coerceIn(0f, 1f)) * CATCH_UP).coerceIn(0f, 1f)
        val cx = sim.width / 2
        val opening = max(0f, 1f - t / 0.2f); val closing = max(0f, (t - 0.8f) / 0.2f)
        val half = sim.width * (JET_HALF_WIDTH + 0.12f * opening + 0.35f * max(closing, late * t))
        val gush = 1f + 0.18f * sin(ventFrames * GUSH_RATE)
        val speed = JET_SPEED * (1f - 0.4f * t) * gush
        // The column snakes a little, so it does not look like a pipe.
        val sway = sim.width * 0.02f
        for (i in 0 until sim.count) {
            val dx = (sim.x[i] - cx - sway * sin(sim.y[i] * 0.02f + ventFrames * 0.23f)) / half
            if (abs(dx) < 1f) {
                val up = (1f - sim.y[i] / sim.height).coerceIn(0f, 1f)
                sim.vy[i] += (-speed * (0.3f + 0.7f * max(late, min(1f, up * 2f))) * (1f - 0.45f * dx * dx) - sim.vy[i]) * JET_GRIP
                sim.vx[i] -= dx * JET_PULL
                if (frothEnabled && random.nextFloat() < up * up * JET_FROTH) sim.foam[i] = min(1f, sim.foam[i] + 0.3f)
            } else sim.vx[i] -= (if (dx > 0f) 1f else -1f) * INFLOW * (1f + 2f * late)
        }
        if (frothEnabled) froth.agitate(VENT_FROTH)
    }

    /** After the sim has stepped: what passed the mouth of the glass becomes [spray]. */
    private fun vent() {
        spray.step()
        if (ventFrames == 0) return
        var i = 0; var left = 0
        while (i < sim.count) {
            if (sim.y[i] < MOUTH && sim.count > ventTo && left < VENT_PER_FRAME) {
                left++
                spray.launch(sim.x[i], sim.y[i], sim.vx[i], min(sim.vy[i], -1f), sim.foam[i])
                sim.remove(i)
            } else i++
        }
        // The last of the juice is let out before the lid goes back on, rather than vanishing.
        overtime = if (ventFrames == 1 && sim.count > ventTo) overtime + 1 else 0
        if (overtime in 1..MAX_OVERTIME) return
        if (--ventFrames == 0) { sim.openTop = false; pourTo(ventTo) }
    }

    fun wake() { sleeping = false; calmFrames = 0; idleFrames = 0 }

    /** Advances one 60 Hz frame. Returns false while asleep (nothing to draw). */
    fun tick(): Boolean {
        froth.sense(gx, gy)
        if (sleeping) {
            if (wantsToWake() || fingerDown || froth.agitation > 0.02f || pending > 0) wake() else return false
        }
        if (hypot(gx - inputGx, gy - inputGy) > 0.04f || fingerDown || pending > 0 || erupting) {
            inputGx = gx; inputGy = gy; idleFrames = 0
        } else idleFrames++
        jet()
        stream()
        var fdx = 0f; var fdy = 0f; var fr = 0f
        if (fingerDown) {
            fdx = ftx - fx; fdy = fty - fy; fr = fingerRadius
            if (frothEnabled) froth.fingerSpeed(hypot(fdx, fdy))
            fx = ftx; fy = fty
        }
        // The juice blowing out falls as slowly as the spray it turns into.
        val pull = if (ventFrames > 0) Spray.GRAVITY / sim.p.gScale else 1f
        sim.step(gx * pull, gy * pull, gz, fx, fy, fdx, fdy, fr, if (frothEnabled) froth.jitter else 0f)
        vent()
        if (frothEnabled) froth.afterStep(gx, gy)

        var sum = 0f
        for (i in 0 until sim.count) sum += abs(sim.vx[i]) + abs(sim.vy[i])
        val mean = if (sim.count > 0) sum / sim.count else 0f
        shimmer += min(SHIMMER_MAX, mean * SHIMMER_RATE)
        val frothing = frothEnabled && froth.busy
        if (mean < 0.12f && !fingerDown && !frothing && pending == 0 && !erupting) calmFrames++ else calmFrames = 0
        // Shallow juice must level out before it sleeps, or a tilt leaves a wedge frozen mid-flow; a long backstop still sleeps it.
        val deep = froth.sparkle > 0f || sim.count * (sim.p.h / REFERENCE_H) * (sim.p.h / REFERENCE_H) > DEEP_PARTICLES
        val idle = idleFrames > (if (deep) IDLE_FRAMES else SHALLOW_IDLE_FRAMES) && froth.agitation < 0.02f
        if (calmFrames > 60 || idle) { sleeping = true; sleepGx = gx; sleepGy = gy }
        return true
    }

    /** Pours up to [POUR_PER_FRAME] particles in from the side opposite gravity, falling along it. */
    private fun stream() {
        if (pending == 0) return
        val (nx, ny) = down()
        val inset = sim.p.inset + sim.p.h * 0.5f
        val halfW = sim.width / 2 - inset; val halfH = sim.height / 2 - inset
        if (halfW <= 0f || halfH <= 0f) { pending = 0; return }
        // From the centre, back along gravity to just inside the glass.
        val reach = min(if (abs(nx) > 1e-3f) halfW / abs(nx) else Float.MAX_VALUE, if (abs(ny) > 1e-3f) halfH / abs(ny) else Float.MAX_VALUE)
        val sx = sim.width / 2 - nx * reach * 0.9f; val sy = sim.height / 2 - ny * reach * 0.9f
        repeat(min(pending, POUR_PER_FRAME)) {
            val across = (random.nextFloat() - 0.5f) * POUR_WIDTH
            if (!sim.add(sx + ny * across, sy - nx * across, nx * POUR_SPEED, ny * POUR_SPEED)) { pending = 0; return }
            pending--
        }
    }

    /** Unit vector along gravity; straight down when the phone lies flat. */
    internal fun down(): Pair<Float, Float> {
        val m = hypot(gx, gy)
        return if (m < 0.12f) 0f to 1f else gx / m to gy / m
    }

    val fingerX get() = fx
    val fingerY get() = fy
    val isTouching get() = fingerDown

    companion object {
        /** Particles that fill a 340 x 440 dp card at [REFERENCE_H]; scale by area, and by size for other radii. */
        const val FULL_PARTICLES = 1620
        const val REFERENCE_H = 30f
        /** Three seconds with nothing moving the juice, then it holds still even if it has not settled. */
        const val IDLE_FRAMES = 180
        /** Shallow juice always settles on its own; this is only a backstop so it cannot churn forever. */
        const val SHALLOW_IDLE_FRAMES = 1800
        /** Particles (at the reference size) above which juice counts as deep and may sleep on the idle timer. */
        const val DEEP_PARTICLES = 400
        const val REFERENCE_AREA = 340f * 440f
        const val POUR_PER_FRAME = 3
        const val POUR_WIDTH = 22f
        const val POUR_SPEED = 2.5f
        /** Two and a half seconds for an eruption to empty the glass. */
        const val VENT_FRAMES = 150
        /** dp per frame the jet leaves the glass at, before it weakens: enough to clear the top of the screen. */
        const val JET_SPEED = 15f
        /** Half the column's width, as a share of the glass's. */
        const val JET_HALF_WIDTH = 0.15f
        /** How fast juice in the jet takes on its speed, per frame. */
        const val JET_GRIP = 0.3f
        /** dp per frame squared holding the column together, and drawing the rest of the juice to its foot. */
        const val JET_PULL = 0.9f
        const val INFLOW = 0.22f
        /** Chance per frame that juice in the jet froths up, once at the rim. */
        const val JET_FROTH = 0.12f
        const val GUSH_RATE = 0.3f
        /** Juice above this has left the glass; a little below the rim, so the spray overlaps the column it comes from. */
        const val MOUTH = 14f
        /** A full glass has a whole layer of juice at the rim; this lets it go over a few frames, not all at once. */
        const val VENT_PER_FRAME = 45
        const val CATCH_UP = 4f
        /** Frames an eruption may run over to let the last of the juice out. */
        const val MAX_OVERTIME = 90
        const val LOOSEN_FRAMES = 24f
        const val VENT_FROTH = 0.1f
        const val KICK_SCALE = 0.5f
        const val KICK_FROTH = 0.04f
        const val SHIMMER_RATE = 0.017f
        const val SHIMMER_MAX = 0.1f

        /** How many particles of interaction radius [radius] hold [fill] (0 to 1) of a [widthDp] x [heightDp] glass. */
        fun particlesFor(fill: Float, widthDp: Float, heightDp: Float, radius: Float = REFERENCE_H): Int {
            val size = REFERENCE_H / radius
            val full = FULL_PARTICLES * (widthDp * heightDp) / REFERENCE_AREA * size * size
            return (full * fill.coerceIn(0f, 1f)).roundToInt().coerceIn(0, LiquidSim.CAPACITY)
        }
    }
}
