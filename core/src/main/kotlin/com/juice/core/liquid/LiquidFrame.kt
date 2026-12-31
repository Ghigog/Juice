package com.juice.core.liquid

import kotlin.math.hypot
import kotlin.math.min

/**
 * What one frame of juice looks like: a copy of the engine's particles, bubbles and pops, so the
 * engine can step on its own thread while the UI draws the last finished frame.
 */
class LiquidFrame {
    var count = 0; private set
    /** The sim's interaction radius, in dp; blob sizes scale with it. */
    var h = 0f; private set
    var froth = true; private set
    val x = FloatArray(LiquidSim.CAPACITY); val y = FloatArray(LiquidSim.CAPACITY)
    val speed = FloatArray(LiquidSim.CAPACITY); val foam = FloatArray(LiquidSim.CAPACITY)
    /** How tightly each particle is packed among others, 0 for a lone drop to 1 inside the juice. */
    val packed = FloatArray(LiquidSim.CAPACITY)

    /** Gravity's direction on the screen, a unit vector; straight down when the phone lies flat. */
    var downX = 0f; private set
    var downY = 1f; private set

    /** See [LiquidEngine.shimmer]. */
    var shimmer = 0f; private set

    var bubbles = 0; private set
    val bubbleX = FloatArray(MAX_BUBBLES); val bubbleY = FloatArray(MAX_BUBBLES); val bubbleR = FloatArray(MAX_BUBBLES)
    val bubbleAge = FloatArray(MAX_BUBBLES); val bubblePh = FloatArray(MAX_BUBBLES)
    val bubbleAng = FloatArray(MAX_BUBBLES); val bubbleStretch = FloatArray(MAX_BUBBLES)

    var pops = 0; private set
    val popX = FloatArray(MAX_POPS); val popY = FloatArray(MAX_POPS); val popR = FloatArray(MAX_POPS)
    val popT = FloatArray(MAX_POPS); val popDir = FloatArray(MAX_POPS)

    /** The juice in the air during an eruption; see [Spray]. */
    var drops = 0; private set
    val dropX = FloatArray(Spray.CAPACITY); val dropY = FloatArray(Spray.CAPACITY)
    val dropR = FloatArray(Spray.CAPACITY); val dropFoam = FloatArray(Spray.CAPACITY)

    /** See [LiquidEngine.loose]. */
    var loose = 0f; private set

    fun copyFrom(e: LiquidEngine) {
        val sim = e.sim
        loose = e.loose; shimmer = e.shimmer
        val (nx, ny) = e.down()
        downX = nx; downY = ny
        count = sim.count; h = sim.p.h; froth = e.frothEnabled
        System.arraycopy(sim.x, 0, x, 0, count); System.arraycopy(sim.y, 0, y, 0, count)
        System.arraycopy(sim.foam, 0, foam, 0, count)
        for (i in 0 until count) {
            speed[i] = hypot(sim.vx[i], sim.vy[i])
            // foam rests at a lower density than juice, so it counts as packed sooner
            packed[i] = ((sim.rho[i] * (1 + foam[i]) / sim.p.rho0 - LONE) / (TOGETHER - LONE)).coerceIn(0f, 1f)
        }
        val fr = e.froth
        bubbles = min(fr.bubbles.size, MAX_BUBBLES)
        for (k in 0 until bubbles) {
            val b = fr.bubbles[k]
            bubbleX[k] = fr.bubbleX(b); bubbleY[k] = fr.bubbleY(b); bubbleR[k] = b.r
            bubbleAge[k] = b.age.toFloat(); bubblePh[k] = b.ph; bubbleAng[k] = b.ang; bubbleStretch[k] = b.stretch
        }
        val sp = e.spray
        drops = sp.count
        System.arraycopy(sp.x, 0, dropX, 0, drops); System.arraycopy(sp.y, 0, dropY, 0, drops)
        System.arraycopy(sp.foam, 0, dropFoam, 0, drops)
        for (i in 0 until drops) dropR[i] = sp.size(i)
        pops = min(fr.pops.size, MAX_POPS)
        for (k in 0 until pops) {
            val p = fr.pops[k]
            popX[k] = p.x; popY[k] = p.y; popR[k] = p.r; popT[k] = p.t.toFloat(); popDir[k] = p.dir
        }
    }

    companion object {
        const val MAX_BUBBLES = 200
        const val MAX_POPS = 400
        /** Shares of the rest density at which a particle is a drop of its own, and part of the juice. */
        const val LONE = 0.2f
        const val TOGETHER = 0.48f
    }
}

/**
 * Three [LiquidFrame]s passed between the engine's thread and the UI's: the engine fills one and [publish]es it,
 * the UI takes the newest with [latest]. Neither ever waits on the other's work, only on a swap.
 */
class LiquidFrames {
    private var writing = LiquidFrame()
    private var ready = LiquidFrame()
    private var reading = LiquidFrame()
    private var fresh = false

    /** On the engine's thread: copies the engine's state and makes it the newest frame. */
    fun publish(e: LiquidEngine) {
        writing.copyFrom(e)
        synchronized(this) { val t = ready; ready = writing; writing = t; fresh = true }
    }

    /** On the UI thread: the newest published frame. It stays valid until the next call. */
    fun latest(): LiquidFrame = synchronized(this) {
        if (fresh) { val t = reading; reading = ready; ready = t; fresh = false }
        reading
    }
}
