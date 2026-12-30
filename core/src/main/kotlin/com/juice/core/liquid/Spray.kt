package com.juice.core.liquid

import kotlin.math.min
import kotlin.random.Random

/**
 * The juice that has left the glass: what an eruption throws out of the top. Every particle of juice that leaves
 * ([launch]) flies on from where it was, at the speed it had, and sheds foam and droplets on the way, so
 * the spray is one stream with the juice below it.
 *
 * Positions are in dp from the glass's top-left corner, y down, so above the glass y is negative; it has no walls.
 * Call [step] once per 60 Hz frame.
 */
class Spray(private val random: Random = Random.Default) {
    var count = 0; private set
    val x = FloatArray(CAPACITY); val y = FloatArray(CAPACITY)
    val vx = FloatArray(CAPACITY); val vy = FloatArray(CAPACITY)
    /** 0 is juice, 1 is foam. Foam is light: the air stops it and it drifts down. */
    val foam = FloatArray(CAPACITY)
    private val r = FloatArray(CAPACITY)
    private val fizz = FloatArray(CAPACITY)
    private val age = IntArray(CAPACITY); private val life = IntArray(CAPACITY)

    /** The radius to draw drop [i] with: it swells as it leaves the glass and shrinks away at the end of its life. */
    fun size(i: Int): Float =
        r[i] * min(1f, 0.6f + age[i] * 0.03f) * min(1f, (life[i] - age[i]) / (life[i] * FADE))

    fun clear() { count = 0 }

    /** A particle of juice, [foamy] 0 to 1, leaves the glass at ([px], [py]) moving at ([pvx], [pvy]) dp per frame. */
    fun launch(px: Float, py: Float, pvx: Float, pvy: Float, foamy: Float) {
        val turnsToFoam = random.nextFloat() < FOAMING
        add(px, py, pvx + around(0.9f), pvy * (0.92f + random.nextFloat() * 0.16f),
            10f + random.nextFloat() * 4f, foamy, if (turnsToFoam) 0.02f + random.nextFloat() * 0.05f else 0f)
        // Room is kept for the juice itself, so none of it vanishes at the rim.
        if (count > CAPACITY - RESERVE) return
        if (random.nextFloat() < 0.85f) {
            add(px + around(8f), py, pvx + around(3.6f), pvy * (0.45f + random.nextFloat() * 0.7f),
                5f + random.nextFloat() * random.nextFloat() * 12f, 0.15f, 0.05f + random.nextFloat() * 0.07f)
        }
        if (random.nextFloat() < 0.4f) {
            add(px + around(6f), py, pvx + around(3f), pvy * (0.9f + random.nextFloat() * 0.45f),
                2.5f + random.nextFloat() * 4f, 0f, 0f)
        }
    }

    /** Within [spread] either side of 0, mostly near it. */
    private fun around(spread: Float) = (random.nextFloat() + random.nextFloat() - 1f) * spread

    private fun add(px: Float, py: Float, pvx: Float, pvy: Float, radius: Float, foamy: Float, foaming: Float) {
        if (count >= CAPACITY) return
        val i = count++
        x[i] = px; y[i] = py; vx[i] = pvx; vy[i] = pvy
        r[i] = radius; foam[i] = foamy; fizz[i] = foaming
        age[i] = 0; life[i] = 80 + random.nextInt(70)
    }

    fun step() {
        var i = 0
        while (i < count) {
            if (++age[i] >= life[i]) { remove(i); continue }
            foam[i] = min(1f, foam[i] + fizz[i])
            val f = foam[i]
            val keep = JUICE_DRAG + (FOAM_DRAG - JUICE_DRAG) * f
            vx[i] *= keep; vy[i] = vy[i] * keep + GRAVITY + (FOAM_GRAVITY - GRAVITY) * f
            x[i] += vx[i]; y[i] += vy[i]
            i++
        }
    }

    private fun remove(i: Int) {
        val l = --count
        x[i] = x[l]; y[i] = y[l]; vx[i] = vx[l]; vy[i] = vy[l]
        r[i] = r[l]; foam[i] = foam[l]; fizz[i] = fizz[l]; age[i] = age[l]; life[i] = life[l]
    }

    companion object {
        const val CAPACITY = 2400
        const val RESERVE = 500
        /** The share of the juice that froths up in the air; the rest stays juice. */
        const val FOAMING = 0.55f
        /** dp per frame squared. */
        const val GRAVITY = 0.3f
        const val FOAM_GRAVITY = 0.13f
        /** Speed kept per frame. */
        const val JUICE_DRAG = 0.995f
        const val FOAM_DRAG = 0.96f
        /** The share of a drop's life spent shrinking away. */
        const val FADE = 0.35f
    }
}
