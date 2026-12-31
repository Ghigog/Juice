package com.juice.core.liquid

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiquidEngineTest {
    private fun engine(seed: Int = 1, particles: Int = 200) =
        LiquidEngine(200f, 260f, Random(seed)).apply { pour(particles) }

    private fun LiquidEngine.run(frames: Int) = repeat(frames) { tick() }

    private fun LiquidEngine.meanX() = (0 until sim.count).map { sim.x[it] }.average().toFloat()
    private fun LiquidEngine.meanY() = (0 until sim.count).map { sim.y[it] }.average().toFloat()

    /** Shakes the phone side to side for [frames] frames. */
    private fun LiquidEngine.shake(frames: Int) = repeat(frames) {
        setGravity(if (it % 6 < 3) 1.6f else -1.6f, 1f, 0f); tick()
    }

    private fun LiquidEngine.allInsideTheGlass() = (0 until sim.count).all {
        sim.x[it] in 0f..sim.width && sim.y[it] in 0f..sim.height
    }

    @Test fun juiceRestsOnTheBottomAndStaysInTheGlass() {
        val e = engine()
        e.run(240)
        assertTrue(e.allInsideTheGlass())
        assertTrue(e.meanY() > e.sim.height * 0.6f)
    }

    @Test fun tiltingThePhoneRunsTheJuiceToTheLowSide() {
        val e = engine()
        e.setGravity(0.8f, 0.6f, 0f)
        e.run(240)
        assertTrue(e.meanX() > e.sim.width * 0.6f)
        assertTrue(e.allInsideTheGlass())
    }

    @Test fun settledJuiceSleepsAndATiltWakesIt() {
        val e = engine()
        e.run(600)
        assertTrue(e.sleeping)
        assertFalse(e.tick())
        e.setGravity(0.5f, 0.85f, 0f)
        assertTrue(e.wantsToWake())
        assertTrue(e.tick())
        assertFalse(e.sleeping)
    }

    @Test fun aFullMeterFillsTheGlass() {
        val e = LiquidEngine(340f, 440f, Random(2)).apply { fill(1f) }
        e.run(300)
        assertTrue(e.allInsideTheGlass())
        val top = (0 until e.sim.count).map { e.sim.y[it] }.sorted()[e.sim.count / 100]
        assertTrue(top < 440f * 0.08f, "surface at $top")
    }

    @Test fun juiceRestsAtTheLevelOfItsMeter() {
        for (quality in LiquidQuality.entries) for (fill in listOf(0.2f, 0.5f, 0.8f, 1f)) {
            val e = LiquidEngine(262f, 564f, Random(2)).apply { sim.setRadius(quality.h); fill(fill) }
            // Awake throughout, so this is where the juice settles and not where it was poured.
            repeat(300) { e.wake(); e.tick() }
            val surface = (0 until e.sim.count).map { e.sim.y[it] }.sorted()[e.sim.count / 25]
            assertEquals(fill, 1f - surface / 564f, 0.06f, "$quality at $fill")
            val speed = (0 until e.sim.count).map { kotlin.math.hypot(e.sim.vx[it], e.sim.vy[it]) }.average()
            assertTrue(speed < 1.0, "$quality at $fill boils at $speed")
        }
    }

    @Test fun sloshingJuiceKeepsItsVolume() {
        val e = LiquidEngine(262f, 564f, Random(3)).apply { sim.setRadius(34f); fill(0.55f) }
        // The room the juice takes up: 8 dp squares with a particle close by.
        fun room() = (0 until 70).sumOf { row -> (0 until 33).count { col ->
            (0 until e.sim.count).any { kotlin.math.abs(e.sim.x[it] - col * 8f - 4f) < 11f && kotlin.math.abs(e.sim.y[it] - row * 8f - 4f) < 11f }
        } }
        e.run(60)
        val still = room()
        repeat(240) {
            val tilt = 0.9f * kotlin.math.sin(it / 25f)
            e.setGravity(tilt, kotlin.math.sqrt(1f - tilt * tilt), 0f); e.tick()
            if (it % 10 == 0) assertEquals(1f, room() / still.toFloat(), 0.15f, "frame $it")
        }
    }

    @Test fun deepJuiceHoldsStillOnceNothingMovesIt() {
        // Juice, then Golden Honey's thicker tuning.
        for ((xsph, damp) in listOf(0.02f to 0.003f, 0.22f to 0.012f)) {
            val e = LiquidEngine(340f, 440f, Random(2))
            e.sim.p.xsph = xsph; e.sim.p.damp = damp
            e.fill(0.8f)
            e.run(LiquidEngine.IDLE_FRAMES + 2)
            assertTrue(e.sleeping)
            assertFalse(e.tick())
        }
    }

    @Test fun anyInputPutsOffTheIdleRest() {
        val e = LiquidEngine(340f, 440f, Random(2)).apply { fill(0.8f) }
        e.run(LiquidEngine.IDLE_FRAMES - 10)
        e.setGravity(0.3f, 0.95f, 0f)
        e.run(LiquidEngine.IDLE_FRAMES - 10)
        assertFalse(e.sleeping)
        e.touchDown(100f, 300f)
        e.run(LiquidEngine.IDLE_FRAMES + 10)
        assertFalse(e.sleeping)
        e.touchUp()
        e.run(LiquidEngine.IDLE_FRAMES + 2)
        assertTrue(e.sleeping)
    }

    @Test fun aTouchWakesAndPushesTheJuice() {
        val e = engine()
        e.run(600)
        val before = e.meanX()
        e.touchDown(40f, e.meanY())
        assertTrue(e.isTouching)
        repeat(30) { e.touchMove(40f + it * 4f, e.meanY()); e.tick() }
        e.touchUp()
        assertFalse(e.isTouching)
        assertTrue(e.meanX() > before)
    }

    @Test fun shakingMakesFoamAndBubbles() {
        val e = engine()
        e.shake(120)
        assertTrue(e.froth.agitation > 0.5f)
        assertTrue(e.froth.foamLive > 0)
        assertTrue(e.froth.bubbles.isNotEmpty() || e.froth.pops.isNotEmpty())
    }

    @Test fun onlyShakingThePhoneCountsAsAShake() {
        val e = engine()
        e.kick(8f); e.splash(2f)
        e.run(5)
        assertTrue(e.froth.agitation > 0.5f)
        assertEquals(0f, e.froth.shake)
        e.shake(60)
        assertTrue(e.froth.shake > 1f)
    }

    @Test fun anEruptionHeavesTheJuiceUpAndFrothsIt() {
        val e = engine()
        e.run(600)
        val before = e.meanY()
        e.erupt(6f)
        e.run(4)
        assertTrue(e.meanY() < before)
        assertTrue(e.froth.agitation > 2f)
    }

    @Test fun anEruptionShootsAllTheJuiceOutOfTheTopALittleAtATime() {
        val e = engine(particles = 500)
        e.run(60)
        val full = e.sim.count
        e.erupt(6f)
        e.fillTo(0f) // the meter resets on the same frame
        assertEquals(full, e.sim.count)
        e.run(LiquidEngine.VENT_FRAMES / 3)
        assertTrue(e.sim.count in 1 until full, "some is still in the glass")
        assertTrue(e.spray.count > 0)
        assertTrue((0 until e.spray.count).any { e.spray.y[it] < -50f }, "the rest flies above it")
        assertEquals(1f, e.loose)
        e.run(LiquidEngine.VENT_FRAMES + LiquidEngine.MAX_OVERTIME)
        assertEquals(0, e.sim.count)
        e.run(200)
        assertFalse(e.erupting)
        assertEquals(0f, e.loose)
        assertFalse(e.sim.openTop)
    }

    @Test fun noJuiceVanishesDuringAnEruption() {
        for (quality in LiquidQuality.entries) {
            val e = LiquidEngine(262f, 564f, Random(1)).apply { sim.setRadius(quality.h); fill(1f) }
            e.run(30)
            e.erupt(7f)
            e.fillTo(0f)
            while (e.sim.count > 0) {
                val before = e.sim.count
                e.tick()
                val near = (0 until e.spray.count).count { e.spray.y[it] < LiquidEngine.MOUTH + 1f }
                assertTrue(before - e.sim.count <= near, "what leaves the glass is in the air")
                assertTrue(before - e.sim.count < 60, "it leaves a little at a time")
            }
            assertTrue(e.spray.count > 0)
        }
    }

    @Test fun aRefillDuringAnEruptionPutsTheLidBackOn() {
        val e = engine()
        e.erupt(6f)
        e.run(20)
        e.fill(0.5f)
        assertFalse(e.sim.openTop)
        val poured = e.sim.count
        e.run(120)
        assertEquals(poured, e.sim.count)
        assertTrue(e.allInsideTheGlass())
    }

    @Test fun juiceEarnedDuringAnEruptionIsPouredInAfterIt() {
        val e = engine()
        e.erupt(6f)
        e.fillTo(0.25f)
        val wanted = LiquidEngine.particlesFor(0.25f, e.sim.width, e.sim.height, e.sim.p.h)
        e.run(LiquidEngine.VENT_FRAMES + LiquidEngine.MAX_OVERTIME + wanted)
        assertEquals(wanted, e.sim.count)
    }

    @Test fun reduceMotionStopsAnEruption() {
        val e = engine()
        e.run(600)
        e.motion = false
        e.erupt(6f)
        assertEquals(0f, e.froth.agitation)
    }

    @Test fun stillDrinksFoamButGrowNoBubbles() {
        val e = engine().apply { froth.carbonated = false }
        var bubbles = 0
        repeat(120) { e.shake(1); bubbles += e.froth.bubbles.size }
        assertEquals(0, bubbles)
        assertTrue(e.froth.foamLive > 0)
    }

    @Test fun frothOffMeansNoFoamBubblesOrPops() {
        val e = engine()
        e.shake(60)
        e.frothEnabled = false
        assertEquals(0, e.froth.bubbles.size + e.froth.pops.size)
        assertTrue((0 until e.sim.count).all { e.sim.foam[it] == 0f })
        e.shake(120)
        e.splash(3f)
        assertEquals(0, e.froth.bubbles.size + e.froth.pops.size + e.froth.foamLive)
    }

    @Test fun aSparklingDrinkBubblesUntilItRests() {
        val e = engine().apply { froth.sparkle = 0.5f }
        var seen = 0
        repeat(LiquidEngine.IDLE_FRAMES) { e.tick(); seen = maxOf(seen, e.froth.bubbles.size) }
        assertTrue(seen > 0)
        assertFalse(e.sleeping)
        e.run(10)
        assertTrue(e.sleeping)
    }

    @Test fun aSplashStirsUpFroth() {
        val e = engine()
        e.run(600)
        e.splash(2f)
        assertFalse(e.sleeping)
        e.run(30)
        assertTrue(e.froth.foamLive > 0)
    }

    @Test fun aKickSloshesTheJuiceAcrossGravity() {
        val e = engine()
        e.run(600)
        val before = e.meanX()
        e.kick(4f)
        e.run(8)
        assertTrue(e.meanX() > before + 2f)
        val left = engine().apply { run(600) }
        val start = left.meanX()
        left.kick(-4f)
        left.run(8)
        assertTrue(left.meanX() < start - 2f)
    }

    @Test fun reduceMotionHoldsGravityDownAndIgnoresInput() {
        val e = engine().apply { motion = false }
        e.setGravity(1f, 0f, 0f)
        assertEquals(0f, e.gx); assertEquals(1f, e.gy)
        e.touchDown(100f, 200f)
        assertFalse(e.isTouching)
        e.run(240)
        val x = e.meanX()
        e.kick(5f)
        e.run(4)
        assertEquals(x, e.meanX(), 0.5f)
        assertTrue(e.meanY() > e.sim.height * 0.6f)
        e.motion = true
        assertEquals(1f, e.gx); assertEquals(0f, e.gy)
    }

    @Test fun pouringStreamsJuiceInAFewParticlesAFrame() {
        val e = engine(particles = 0)
        e.pourTo(30)
        assertEquals(30, e.target)
        e.tick()
        assertEquals(LiquidEngine.POUR_PER_FRAME, e.sim.count)
        repeat(20) { e.tick() }
        assertEquals(30, e.sim.count)
        assertEquals(0, e.pending)
        e.run(240)
        assertTrue(e.allInsideTheGlass())
        assertTrue(e.meanY() > e.sim.height * 0.7f)
    }

    @Test fun pouringComesFromTheSideOppositeGravity() {
        val e = engine(particles = 0)
        e.setGravity(1f, 0f, 0f)
        e.pourTo(3)
        e.tick()
        assertTrue((0 until 3).all { e.sim.x[it] < e.sim.width / 2 })
    }

    @Test fun drainingTakesJuiceFromTheSurface() {
        val e = engine()
        e.run(240)
        val top = (0 until e.sim.count).minOf { e.sim.y[it] }
        e.pourTo(150)
        assertEquals(150, e.sim.count)
        assertTrue((0 until e.sim.count).all { e.sim.y[it] > top })
    }

    @Test fun pouringStopsAtCapacity() {
        val e = engine(particles = LiquidSim.CAPACITY - 2)
        e.pourTo(LiquidSim.CAPACITY + 50)
        e.tick()
        assertEquals(LiquidSim.CAPACITY, e.sim.count)
        assertEquals(0, e.pending)
    }

    @Test fun emptyGlassIsCalm() {
        val e = engine(particles = 0)
        e.shake(30)
        assertEquals(0, e.froth.foamLive)
        e.setGravity(0f, 1f, 0f)
        e.run(300)
        assertTrue(e.sleeping)
    }

    @Test fun particlesScaleWithFillAndArea() {
        assertEquals(LiquidEngine.FULL_PARTICLES, LiquidEngine.particlesFor(1f, 340f, 440f))
        assertEquals(LiquidEngine.FULL_PARTICLES / 2, LiquidEngine.particlesFor(0.5f, 340f, 440f))
        assertEquals(0, LiquidEngine.particlesFor(-1f, 340f, 440f))
        assertEquals(LiquidEngine.FULL_PARTICLES / 2, LiquidEngine.particlesFor(1f, 170f, 440f))
        assertEquals(LiquidSim.CAPACITY, LiquidEngine.particlesFor(1f, 2000f, 2000f))
    }

    @Test fun aFlatPhonePoursADiscInTheCentre() {
        val e = LiquidEngine(200f, 260f, Random(3)).apply { setGravity(0f, 0f, 1f); pour(100) }
        assertEquals(100f, e.meanX(), 8f)
        assertEquals(130f, e.meanY(), 8f)
    }

    @Test fun resizingKeepsTheJuiceInsideTheNewGlass() {
        val e = engine()
        e.run(60)
        e.resize(150f, 200f)
        e.run(120)
        assertEquals(150f, e.sim.width)
        assertTrue(e.allInsideTheGlass())
    }

    @Test fun aWiderGlassIsRefilledToTheSameLevelAcrossItsFloor() {
        val e = LiquidEngine(140f, 260f, Random(3)).apply { fill(0.15f) }
        e.run(60)
        e.resize(260f, 260f, 0.15f)
        assertEquals(LiquidEngine.particlesFor(0.15f, 260f, 260f, e.sim.p.h), e.sim.count)
        e.run(240)
        val xs = (0 until e.sim.count).map { e.sim.x[it] }
        val innerFloor = e.sim.width - 2 * e.sim.p.inset
        assertTrue(xs.max() - xs.min() >= 0.8f * innerFloor, "span ${xs.max() - xs.min()} of $innerFloor")
        assertTrue(e.allInsideTheGlass())
    }

    @Test fun resizingToTheSameSizeKeepsTheJuiceAsItIs() {
        val e = engine()
        e.run(30)
        val before = e.sim.x.copyOf(e.sim.count)
        e.resize(200f, 260f, 0.5f)
        assertContentEquals(before, e.sim.x.copyOf(e.sim.count))
    }

    @Test fun theSameSeedGivesTheSameSlosh() {
        fun run() = engine(seed = 9).apply { shake(90) }.sim.x.copyOf(200)
        assertContentEquals(run(), run())
    }

    @Test fun fiveSeededPercentSettlesAsAThinLevelLayerAcrossTheFloor() {
        val e = LiquidEngine(340f, 440f, Random(3)).apply { fill(0.05f) }
        e.run(300)
        val xs = (0 until e.sim.count).map { e.sim.x[it] }
        val ys = (0 until e.sim.count).map { e.sim.y[it] }
        val innerFloor = e.sim.width - 2 * e.sim.p.inset
        assertTrue(xs.max() - xs.min() >= 0.8f * innerFloor, "span ${xs.max() - xs.min()} of $innerFloor")
        assertTrue(ys.max() - ys.min() <= 4 * e.sim.p.h * 0.5f, "height spread ${ys.max() - ys.min()}")
    }

    @Test fun emptyMeterLeavesNoParticles() {
        val e = LiquidEngine(340f, 440f, Random(3)).apply { fill(0.5f); fill(0f) }
        assertEquals(0, e.sim.count)
        e.run(10)
        assertEquals(0, e.sim.count)
    }

    @Test fun fivePercentTiltedThenUprightDoesNotFreezeAsAWedge() {
        val e = LiquidEngine(360f, 513f, Random(3)).apply { sim.setRadius(34f); setGravity(0.6f, 1f, 0f); fill(0.05f) }
        repeat(200) { e.tick() }
        e.setGravity(0f, 1f, 0f)
        repeat(600) { e.tick() }
        val xs = (0 until e.sim.count).map { e.sim.x[it] }
        val ys = (0 until e.sim.count).map { e.sim.y[it] }
        assertTrue(xs.max() - xs.min() >= 0.8f * (e.sim.width - 2 * e.sim.p.inset), "span ${xs.max() - xs.min()}")
        assertTrue(ys.max() - ys.min() <= 4 * e.sim.p.h * 0.5f, "height spread ${ys.max() - ys.min()}")
    }
}
