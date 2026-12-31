package com.juice.core.liquid

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Juice liquid simulation.
 *
 * A position based fluid ("Position Based Fluids", Macklin and Müller, 2013), one step per 60 Hz frame, so
 * velocities are in units per frame. Particles are moved apart until none is packed tighter than the rest
 * density, a few passes a step: that keeps the juice's volume steady, where a springy fluid wobbles like jelly.
 *
 * All positions are in dp, not pixels. The tuning below was done on a ~360 dp wide card,
 * so keep the sim in dp and scale to pixels only when drawing.
 *
 * Each particle also carries a froth amount (0 = juice, 1 = foam). Foam is lighter,
 * takes up about twice the space, moves in clumps and clings to the glass.
 */
class LiquidSim(width: Float, height: Float, private val random: Random = Random.Default) {

    class Params {
        var inset = 6f          // gap between glass and liquid
        var corner = 24f        // inner corner radius of the glass
        var h = 30f             // interaction radius (the lab's 26, a little bigger so a full card stays affordable)
        var rho0 = 3.5f         // rest density
        var relax = 0.3f        // share of each correction applied a pass; too much makes the juice boil
        var soft = 3f           // steadies the corrections of particles with few neighbours
        var cohesion = 0.05f    // how hard thin juice pulls together; lower gives more splash and droplets
        var spread = 0.02f      // a push between close particles, so they do not clump
        var xsph = 0.02f        // velocity smoothing (viscosity); higher feels thicker
        var damp = 0.003f       // global drag
        var restV = 0.5f        // below this speed, extra damping kills shimmer
        var restDamp = 0.3f
        var floorDrag = 0.04f   // friction against the glass when the phone lies flat
        var gScale = 0.9f       // 1 g in dp per frame squared
        var foamRho = 0.5f      // foam rest density as a fraction of juice
        var foamMass = 0.18f
        var foamDrag = 0.05f
        var foamXsph = 0.4f
        var foamStick = 0.985f
        var foamWall = 15f      // how close to the glass foam starts clinging
    }

    val p = Params()
    var width = width; private set
    var height = height; private set
    var count = 0; private set

    val x = FloatArray(CAPACITY); val y = FloatArray(CAPACITY)
    val vx = FloatArray(CAPACITY); val vy = FloatArray(CAPACITY)
    val foam = FloatArray(CAPACITY)
    val rho = FloatArray(CAPACITY)      // density from the last step; low means surface
    val wall = FloatArray(CAPACITY)     // distance to the glass from the last step

    private val px = FloatArray(CAPACITY); private val py = FloatArray(CAPACITY)
    private val nvx = FloatArray(CAPACITY); private val nvy = FloatArray(CAPACITY)
    private val mass = FloatArray(CAPACITY)
    private val sorted = IntArray(CAPACITY); private val cellOf = IntArray(CAPACITY)
    // Every two particles within reach of each other, found once a step: which they are, and how close (1 touching, 0 at the edge).
    private var pairs = 0
    private var pairI = IntArray(PAIRS); private var pairJ = IntArray(PAIRS); private var pairQ = FloatArray(PAIRS)
    // How the pair's packing falls off along each axis as they part, in units of the interaction radius.
    private var slopeX = FloatArray(PAIRS); private var slopeY = FloatArray(PAIRS)
    // Sums over a particle's neighbours, and the move they add up to.
    private val sumX = FloatArray(CAPACITY); private val sumY = FloatArray(CAPACITY); private val sum2 = FloatArray(CAPACITY)
    private val push = FloatArray(CAPACITY); private val moveX = FloatArray(CAPACITY); private val moveY = FloatArray(CAPACITY)
    private var cols = 0; private var rows = 0
    private var cellCount = IntArray(0); private var cellStart = IntArray(0); private var fillPos = IntArray(0)
    private var wnx = 0f; private var wny = 0f

    /** Takes the lid off: juice can leave through the top of the glass, between its straight sides. */
    var openTop = false

    init { resizeGrid() }

    private fun resizeGrid() {
        cols = kotlin.math.ceil(width / p.h).toInt() + 1
        rows = kotlin.math.ceil(height / p.h).toInt() + 1
        cellCount = IntArray(cols * rows); cellStart = IntArray(cols * rows + 1); fillPos = IntArray(cols * rows)
    }

    /** Changes the interaction radius (particle size), keeping the particles where they are. */
    fun setRadius(radius: Float) { p.h = radius; resizeGrid() }

    fun resize(w: Float, h: Float) {
        val sx = w / width; val sy = h / height
        for (i in 0 until count) { x[i] *= sx; y[i] *= sy; px[i] *= sx; py[i] *= sy }
        width = w; height = h; resizeGrid()
    }

    /** Pours [n] particles in, as a slab at the bottom or a disc in the centre. */
    fun fill(n: Int, centre: Boolean) {
        count = min(n, CAPACITY)
        val sp = p.h * REST_SPACING
        var i = 0
        if (centre) {
            val cx = width / 2; val cy = height / 2
            var ring = 0
            while (i < count) {
                val r = ring * sp
                val m = if (ring == 0) 1 else (2 * Math.PI * r / sp).toInt()
                var k = 0
                while (k < m && i < count) {
                    val a = k.toDouble() / m * Math.PI * 2
                    x[i] = cx + (kotlin.math.cos(a) * r).toFloat(); y[i] = cy + (kotlin.math.sin(a) * r).toFloat()
                    k++; i++
                }
                ring++
            }
        } else {
            val perRow = max(1, ((width - 2 * p.inset - 4) / sp).toInt())
            val bottom = height - p.inset - 2
            while (i < count) {
                val row = i / perRow
                x[i] = p.inset + 2 + (i % perRow + 0.5f * (row % 2)) * sp
                y[i] = bottom - row * sp * ROW_HEIGHT
                i++
            }
        }
        for (j in 0 until count) { foam[j] = 0f; rho[j] = 0f; px[j] = x[j]; py[j] = y[j]; vx[j] = 0f; vy[j] = 0f; bounds(j) }
    }

    /**
     * Density passes a step. Each one carries the weight of the juice about [LAYERS_PER_PASS] particles further down,
     * so deep juice needs more of them: with too few, the bottom is crushed and boils.
     */
    internal val passes: Int get() {
        val layers = count * p.h * REST_SPACING / width
        return kotlin.math.ceil(layers / LAYERS_PER_PASS).toInt().coerceIn(3, 7)
    }

    private fun buildGrid() {
        cellCount.fill(0)
        for (i in 0 until count) {
            val cx = (x[i] / p.h).toInt().coerceIn(0, cols - 1)
            val cy = (y[i] / p.h).toInt().coerceIn(0, rows - 1)
            val c = cy * cols + cx
            cellOf[i] = c; cellCount[c]++
        }
        cellStart[0] = 0
        for (c in 0 until cols * rows) cellStart[c + 1] = cellStart[c] + cellCount[c]
        System.arraycopy(cellStart, 0, fillPos, 0, cols * rows)
        for (i in 0 until count) sorted[fillPos[cellOf[i]]++] = i
    }

    /** Keeps particle [i] inside the rounded glass. Returns its distance to the glass. */
    private fun bounds(i: Int): Float {
        val l = p.inset; val t = p.inset; val r = width - p.inset; val b = height - p.inset; val cr = p.corner
        val cx = min(max(x[i], l + cr), r - cr); val cy = min(if (openTop) y[i] else max(y[i], t + cr), b - cr)
        val dx = x[i] - cx; val dy = y[i] - cy; val d = sqrt(dx * dx + dy * dy)
        if (d > 1e-6f) { wnx = dx / d; wny = dy / d } else { wnx = 0f; wny = 0f }
        if (d > cr) { x[i] = cx + dx / d * cr; y[i] = cy + dy / d * cr; return 0f }
        return cr - d
    }

    /** [bounds] for every particle near enough to the glass to have crossed it. */
    private fun confine() {
        val edge = p.inset + p.corner; val right = width - edge; val bottom = height - edge
        for (i in 0 until count) if (x[i] < edge || x[i] > right || y[i] < edge || y[i] > bottom) bounds(i)
    }

    /**
     * Advances one 60 Hz frame.
     * gx, gy: gravity in the screen plane, in g (screen axes, y down). gz: gravity into the screen, in g.
     * Finger: position and movement this frame, all in dp. Pass fr = 0 for no finger.
     * jitter: random fizz agitation.
     */
    fun step(gx: Float, gy: Float, gz: Float, fx: Float, fy: Float, fdx: Float, fdy: Float, fr: Float, jitter: Float) {
        val ax0 = gx * p.gScale; val ay0 = gy * p.gScale
        val baseDrag = p.damp + p.floorDrag * kotlin.math.abs(gz)
        for (i in 0 until count) {
            mass[i] = 1 - (1 - p.foamMass) * foam[i]
            val drag = 1 - baseDrag - p.foamDrag * foam[i]
            // submerged foam floats up hard; foam already on top just gets lighter
            val gm = 1 - foam[i] * (if (rho[i] > p.rho0 * 0.78f) 2.2f else 0.5f)
            vx[i] = vx[i] * drag + ax0 * gm; vy[i] = vy[i] * drag + ay0 * gm
            if (jitter > 0f) { vx[i] += (random.nextFloat() - 0.5f) * jitter; vy[i] += (random.nextFloat() - 0.5f) * jitter }
            px[i] = x[i]; py[i] = y[i]
            x[i] += vx[i]; y[i] += vy[i]
        }
        if (fr > 0f) {
            val r2f = fr * fr
            for (i in 0 until count) {
                val dx = x[i] - fx; val dy = y[i] - fy; val d2 = dx * dx + dy * dy
                if (d2 < r2f) {
                    val d = max(sqrt(d2), 0.001f); val w = 1 - d / fr
                    x[i] += fdx * w * 0.9f; y[i] += fdy * w * 0.9f
                    val push = (fr - d) * 0.35f
                    x[i] += dx / d * push; y[i] += dy / d * push
                }
            }
        }
        buildGrid()

        findPairs()
        val passes = passes
        repeat(passes) { pass ->
            relax()
            if (pass < passes - 1) confine()
        }

        // glass, foam cling, and velocity from movement
        for (i in 0 until count) {
            val wd = bounds(i); wall[i] = wd
            if (foam[i] > 0.15f && wd < p.foamWall) {
                // damp only motion along the glass, so foam can still float off the floor
                val st = p.foamStick * min(1f, foam[i] * 1.4f) * sqrt(1 - wd / p.foamWall)
                val mx = x[i] - px[i]; val my = y[i] - py[i]; val mn = mx * wnx + my * wny
                val tx = mx - mn * wnx; val ty = my - mn * wny
                x[i] -= tx * st; y[i] -= ty * st
            }
            vx[i] = x[i] - px[i]; vy[i] = y[i] - py[i]
        }

        smooth()
        val rv2 = p.restV * p.restV
        for (i in 0 until count) {
            vx[i] = nvx[i]; vy[i] = nvy[i]
            val s2 = vx[i] * vx[i] + vy[i] * vy[i]
            if (s2 < rv2) { val f = 1 - p.restDamp * (1 - sqrt(s2) / p.restV); vx[i] *= f; vy[i] *= f }
        }
    }

    /** Lists every pair of particles within reach, once each: a cell against itself, the next one and the three below. */
    private fun findPairs() {
        val x = x; val y = y; val sorted = sorted; val cellStart = cellStart; val cols = cols
        // A little further than the reach, for particles the passes move closer.
        val reach = p.h * PAIR_MARGIN; val reach2 = reach * reach
        pairs = 0
        for (row in 0 until rows) for (col in 0 until cols) {
            val cell = row * cols + col
            val right = min(col + 1, cols - 1)
            // Cells next to each other in a row are next to each other in [sorted], so each row's are one run.
            val rowEnd = cellStart[row * cols + right + 1]
            val belowStart = if (row + 1 < rows) cellStart[(row + 1) * cols + max(col - 1, 0)] else 0
            val belowEnd = if (row + 1 < rows) cellStart[(row + 1) * cols + right + 1] else 0
            for (s in cellStart[cell] until cellStart[cell + 1]) {
                val i = sorted[s]; val xi = x[i]; val yi = y[i]
                val room = pairs + (rowEnd - s) + (belowEnd - belowStart)
                if (room > pairI.size) growPairs(room)
                val pairI = pairI; val pairJ = pairJ
                var n = pairs
                for (t in s + 1 until rowEnd) {
                    val j = sorted[t]; val dx = x[j] - xi; val dy = y[j] - yi
                    if (dx * dx + dy * dy < reach2) { pairI[n] = i; pairJ[n] = j; n++ }
                }
                for (t in belowStart until belowEnd) {
                    val j = sorted[t]; val dx = x[j] - xi; val dy = y[j] - yi
                    if (dx * dx + dy * dy < reach2) { pairI[n] = i; pairJ[n] = j; n++ }
                }
                pairs = n
            }
        }
    }

    private fun growPairs(room: Int) {
        val size = max(room, pairI.size * 2)
        pairI = pairI.copyOf(size); pairJ = pairJ.copyOf(size); pairQ = pairQ.copyOf(size)
        slopeX = slopeX.copyOf(size); slopeY = slopeY.copyOf(size)
    }

    /** One density pass: measures how tightly every particle is packed, then moves each pair apart, or gently together, towards rest density. */
    private fun relax() {
        // Locals, because this is the app's hottest loop.
        val x = x; val y = y; val rho = rho; val mass = mass; val foam = foam
        val pairs = pairs; val pairI = pairI; val pairJ = pairJ; val pairQ = pairQ; val slopeX = slopeX; val slopeY = slopeY
        val sumX = sumX; val sumY = sumY; val sum2 = sum2; val push = push; val moveX = moveX; val moveY = moveY
        val h = p.h; val inv = 1 / h
        rho.fill(0f, 0, count); sumX.fill(0f, 0, count); sumY.fill(0f, 0, count); sum2.fill(0f, 0, count)
        moveX.fill(0f, 0, count); moveY.fill(0f, 0, count)
        for (n in 0 until pairs) {
            val i = pairI[n]; val j = pairJ[n]
            val dx = x[j] - x[i]; val dy = y[j] - y[i]; val r = sqrt(dx * dx + dy * dy); val q = 1 - r * inv
            if (q <= 0f) { pairQ[n] = 0f; continue }
            pairQ[n] = q
            val q2 = q * q
            rho[i] += q2; rho[j] += q2
            val slope = 2 * q / max(r, TOUCHING); val sx = dx * slope; val sy = dy * slope
            slopeX[n] = sx; slopeY[n] = sy
            sumX[i] += sx; sumY[i] += sy; sumX[j] -= sx; sumY[j] -= sy
            sum2[i] += 4 * q2; sum2[j] += 4 * q2
        }
        for (i in 0 until count) {
            val rest = p.rho0 * (1 - (1 - p.foamRho) * foam[i])
            val over = max(rho[i] - rest, -p.cohesion * (1 + 2 * foam[i]) * rest)
            push[i] = p.relax * over / (sumX[i] * sumX[i] + sumY[i] * sumY[i] + sum2[i] + p.soft)
        }
        val spread = p.spread
        for (n in 0 until pairs) {
            val q = pairQ[n]
            if (q <= 0f) continue
            val i = pairI[n]; val j = pairJ[n]; val q2 = q * q
            val d = (push[i] + push[j] + spread * q2 * q2) * h
            val ux = slopeX[n] * d; val uy = slopeY[n] * d
            val mi = mass[i]; val mj = mass[j]
            if (mi == mj) { moveX[i] -= ux; moveY[i] -= uy; moveX[j] += ux; moveY[j] += uy; continue }
            // the lighter of the two moves further
            val share = 2 / (mi + mj); val wi = mj * share; val wj = mi * share
            moveX[i] -= ux * wi; moveY[i] -= uy * wi; moveX[j] += ux * wj; moveY[j] += uy * wj
        }
        for (i in 0 until count) { x[i] += moveX[i]; y[i] += moveY[i] }
    }

    /** XSPH smoothing (cheap viscosity), stronger for foam: each particle takes on some of its neighbours' velocity. */
    private fun smooth() {
        val vx = vx; val vy = vy; val pairI = pairI; val pairJ = pairJ; val pairQ = pairQ
        val sumX = sumX; val sumY = sumY; val sum2 = sum2
        sumX.fill(0f, 0, count); sumY.fill(0f, 0, count); sum2.fill(0f, 0, count)
        for (n in 0 until pairs) {
            val q = pairQ[n]
            if (q <= 0f) continue
            val i = pairI[n]; val j = pairJ[n]
            val dx = (vx[j] - vx[i]) * q; val dy = (vy[j] - vy[i]) * q
            sumX[i] += dx; sumY[i] += dy; sumX[j] -= dx; sumY[j] -= dy
            sum2[i] += q; sum2[j] += q
        }
        for (i in 0 until count) {
            val c = (p.xsph + p.foamXsph * foam[i]) / max(1f, sum2[i])
            nvx[i] = vx[i] + sumX[i] * c; nvy[i] = vy[i] + sumY[i] * c
        }
    }

    /** Adds one particle at ([px0], [py0]) moving at ([v0x], [v0y]) dp per frame. Returns false when full. */
    fun add(px0: Float, py0: Float, v0x: Float, v0y: Float): Boolean {
        if (count >= CAPACITY) return false
        val i = count++
        x[i] = px0; y[i] = py0; px[i] = px0; py[i] = py0; vx[i] = v0x; vy[i] = v0y
        foam[i] = 0f; rho[i] = 0f; wall[i] = 0f
        bounds(i)
        return true
    }

    /** Removes the [n] particles highest against gravity ([gx], [gy]): the liquid drains from its surface. */
    fun removeTop(n: Int, gx: Float, gy: Float) {
        repeat(min(n, count)) {
            var top = 0; var best = Float.MAX_VALUE
            for (i in 0 until count) { val d = x[i] * gx + y[i] * gy; if (d < best) { best = d; top = i } }
            remove(top)
        }
    }

    /** Removes particle [i]; the last one takes its place. */
    fun remove(i: Int) {
        val last = --count
        x[i] = x[last]; y[i] = y[last]; px[i] = px[last]; py[i] = py[last]
        vx[i] = vx[last]; vy[i] = vy[last]; foam[i] = foam[last]; rho[i] = rho[last]; wall[i] = wall[last]
    }

    /** Adds ([dvx], [dvy]) dp per frame to every particle, e.g. a slosh. */
    fun impulse(dvx: Float, dvy: Float) { for (i in 0 until count) { vx[i] += dvx; vy[i] += dvy } }

    /** Number of particles within [rad] of a point. Uses the grid from the last step. */
    fun near(qx: Float, qy: Float, rad: Float): Int = neighbours(qx, qy, rad, null)

    /** Collects particles within [rad] of a point into [out] (if given). Returns how many. */
    fun neighbours(qx: Float, qy: Float, rad: Float, out: IntArray?): Int {
        val cx = (qx / p.h).toInt(); val cy = (qy / p.h).toInt(); val r2 = rad * rad
        var n = 0
        for (oy in -1..1) { val yy = cy + oy; if (yy < 0 || yy >= rows) continue
            for (ox in -1..1) { val xx = cx + ox; if (xx < 0 || xx >= cols) continue
                val c = yy * cols + xx
                for (s in cellStart[c] until cellStart[c + 1]) {
                    val j = sorted[s]; val dx = x[j] - qx; val dy = y[j] - qy
                    if (dx * dx + dy * dy < r2) { if (out != null) out[n] = j; n++ }
                }
            }
        }
        return n
    }

    companion object {
        const val CAPACITY = 2600
        /** How far apart resting particles sit, as a share of the interaction radius, in rows [ROW_HEIGHT] of that apart. */
        const val REST_SPACING = 0.335f
        const val ROW_HEIGHT = 0.866f
        private const val LAYERS_PER_PASS = 9f
        /** Room for this many pairs to begin with; it grows when the juice is packed tighter. */
        private const val PAIRS = CAPACITY * 12
        private const val PAIR_MARGIN = 1.04f
        /** Particles closer than this (dp) count as this far apart, so there is always a distance to divide by. */
        private const val TOUCHING = 0.01f
    }
}
