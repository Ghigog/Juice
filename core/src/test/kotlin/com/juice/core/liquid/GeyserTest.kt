package com.juice.core.liquid

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeyserTest {
    private fun armed(seed: Int = 1) = Geyser(Random(seed)).apply { armed = true }

    /** Steps [frames] frames at [shake]; returns how many of them burst. */
    private fun Geyser.run(frames: Int, shake: Float = 0f): Int {
        var bursts = 0
        repeat(frames) { if (step(shake, 300f)) bursts++ }
        return bursts
    }

    @Test fun anUnarmedGeyserIgnoresShaking() {
        val g = Geyser(Random(1))
        assertEquals(0, g.run(600, shake = 3f))
        assertEquals(0f, g.pressure)
        assertFalse(g.prompting)
        assertFalse(g.busy)
    }

    @Test fun aFullMeterPromptsToShake() {
        val g = armed()
        assertTrue(g.prompting)
        assertEquals(Geyser.Phase.IDLE, g.phase)
    }

    @Test fun aTrembleBuildsNoPressure() {
        val g = armed()
        g.run(600, shake = Geyser.SHAKE_MIN)
        assertEquals(0f, g.pressure)
    }

    @Test fun thePromptGoesAsSoonAsThePhoneIsShaken() {
        val g = armed()
        g.run(1, shake = 1f)
        assertFalse(g.prompting)
        g.run(200)
        assertTrue(g.prompting, "shaking stopped before the burst, so it asks again")
    }

    @Test fun hardShakingBurstsOnceAndExplodesOutOfTheTop() {
        val g = armed()
        assertEquals(0, g.run(30, shake = 3f))
        assertEquals(Geyser.Phase.BUILDING, g.phase)
        assertTrue(g.pressure in 0.3f..0.9f)
        assertEquals(1, g.run(60, shake = 3f))
        assertEquals(Geyser.Phase.SPURTING, g.phase)
        assertFalse(g.prompting)
        assertTrue(g.drops.size > Geyser.BLAST_DROPS)
        assertTrue(g.drops.any { it.foam } && g.drops.any { !it.foam }, "both foam and juice")
        assertTrue(g.drops.minOf { it.y } < -200f, "it flies far above the card")
    }

    @Test fun theSprayNeverOutgrowsItsLimit() {
        val g = armed()
        repeat(400) { g.step(3f, 300f); assertTrue(g.drops.size <= Geyser.MAX_DROPS) }
    }

    @Test fun stoppingLetsThePressureLeakAway() {
        val g = armed()
        g.run(30, shake = 3f)
        g.run(200)
        assertEquals(0f, g.pressure)
        assertEquals(Geyser.Phase.IDLE, g.phase)
    }

    @Test fun aGeyserLeftArmedSettlesAndCanBeShakenAgain() {
        val g = armed()
        g.run(90, shake = 3f)
        g.run(500)
        assertEquals(Geyser.Phase.IDLE, g.phase)
        assertTrue(g.drops.isEmpty())
        assertTrue(g.prompting)
        assertEquals(1, g.run(90, shake = 3f))
    }

    @Test fun droppingBelowFullWhileBuildingLetsThePressureOut() {
        val g = armed()
        g.run(30, shake = 3f)
        g.armed = false
        assertFalse(g.prompting)
        assertEquals(0f, g.pressure)
        assertFalse(g.busy)
    }

    @Test fun emptyingTheMeterOnTheBurstDoesNotCutTheExplosionShort() {
        val g = armed()
        assertEquals(1, g.run(65, shake = 3f))
        g.armed = false
        assertEquals(0, g.run(120, shake = 3f))
        assertEquals(Geyser.Phase.SPURTING, g.phase)
        assertTrue(g.drops.size > 300)
        g.run(500, shake = 3f)
        assertTrue(g.drops.isEmpty())
        assertFalse(g.prompting)
        assertFalse(g.busy)
    }

    @Test fun thePhoneBuzzesFromTheFirstShakeUntilTheLastDrop() {
        val g = armed()
        assertEquals(0f, g.rumble)
        var burst = false
        while (!burst) { burst = g.step(3f, 300f); assertTrue(g.rumble > 0f) }
        assertEquals(1f, g.rumble)
        g.armed = false
        g.step(0f, 300f)
        while (g.drops.isNotEmpty()) { assertTrue(g.rumble > 0f); g.step(0f, 300f) }
        assertEquals(0f, g.rumble)
    }

    @Test fun theSameSeedSpraysTheSameDrops() {
        val a = armed(7); val b = armed(7)
        a.run(90, shake = 3f); b.run(90, shake = 3f)
        assertEquals(a.drops.size, b.drops.size)
        assertEquals(a.drops.map { it.x to it.y }, b.drops.map { it.x to it.y })
    }
}
