package com.juice.core.liquid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeyserTest {
    private fun armed() = Geyser().apply { armed = true }

    /** Steps [frames] frames at [shake]; returns how many of them burst. */
    private fun Geyser.run(frames: Int, shake: Float = 0f, spraying: Boolean = false): Int {
        var bursts = 0
        repeat(frames) { if (step(shake, spraying)) bursts++ }
        return bursts
    }

    @Test fun anUnarmedGeyserIgnoresShaking() {
        val g = Geyser()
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

    @Test fun hardShakingBurstsOnce() {
        val g = armed()
        assertEquals(0, g.run(30, shake = 3f))
        assertEquals(Geyser.Phase.BUILDING, g.phase)
        assertTrue(g.pressure in 0.3f..0.9f)
        assertFalse(g.erupting)
        assertEquals(1, g.run(60, shake = 3f))
        assertEquals(Geyser.Phase.SPURTING, g.phase)
        assertTrue(g.erupting)
        assertFalse(g.prompting)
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
        g.run(300)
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

    @Test fun emptyingTheMeterOnTheBurstDoesNotCutTheEruptionShort() {
        val g = armed()
        assertEquals(1, g.run(65, shake = 3f))
        g.armed = false
        assertEquals(0, g.run(LiquidEngine.VENT_FRAMES / 2, shake = 3f, spraying = true))
        assertEquals(Geyser.Phase.SPURTING, g.phase)
        g.run(LiquidEngine.VENT_FRAMES, shake = 3f, spraying = true)
        assertEquals(Geyser.Phase.SETTLING, g.phase)
        g.run(1)
        assertFalse(g.prompting)
        assertFalse(g.busy)
    }

    @Test fun sprayThatNeverEndsDoesNotKeepItGoing() {
        val g = armed()
        g.run(65, shake = 3f)
        g.armed = false
        g.run(LiquidEngine.VENT_FRAMES + Geyser.SETTLE_FRAMES + 10, spraying = true)
        assertFalse(g.busy)
        assertEquals(0f, g.rumble)
    }

    @Test fun thePhoneBuzzesFromTheFirstShakeUntilTheLastDrop() {
        val g = armed()
        assertEquals(0f, g.rumble)
        repeat(58) { g.step(3f, false); assertTrue(g.rumble > 0f) }
        assertEquals(1f, g.rumble)
        g.armed = false
        repeat(LiquidEngine.VENT_FRAMES + 60) { g.step(0f, true); assertTrue(g.rumble > 0f) }
        g.step(0f, false)
        assertEquals(0f, g.rumble)
    }
}
