package com.juice.core.liquid

import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiquidPacerTest {
    private class Run(val pictures: Int, val steps: Int)

    /** Runs the loop for ten seconds of made-up time on a [hz] display, with each step taking [costMs]. */
    private fun run(costMs: Double, hz: Double = 60.0): Run {
        val pacer = LiquidPacer(); val vsync = 1000 / hz
        var now = 1.0; var pictures = 0; var steps = 0
        while (now < 10_000) {
            val n = pacer.steps((now * 1e6).toLong())
            pacer.took(n, (n * costMs * 1e6).toLong())
            if (n > 0) pictures++
            steps += n
            now += n * costMs
            if (!pacer.behind) now = (floor(now / vsync) + 1) * vsync + 1.0
        }
        return Run(pictures / 10, steps / 10)
    }

    @Test fun aFastPhoneStepsAtSixtyOnAnyDisplay() {
        for (hz in listOf(60.0, 90.0, 120.0)) {
            val r = run(3.0, hz)
            assertTrue(r.steps in 59..60, "$hz Hz: ${r.steps} steps")
            assertTrue(r.pictures in 58..60, "$hz Hz: ${r.pictures} pictures")
        }
    }

    @Test fun fallingJustBehindCostsAFewPicturesNotMostOfThem() {
        assertTrue(run(15.0).pictures >= 58)
        assertTrue(run(17.0).pictures >= 57, "${run(17.0).pictures} pictures")
        assertTrue(run(20.0).pictures >= 48, "${run(20.0).pictures} pictures")
        assertTrue(run(25.0).pictures >= 38, "${run(25.0).pictures} pictures")
    }

    @Test fun aHiccupIsCaughtUpWhenStepsAreCheap() {
        val pacer = LiquidPacer()
        assertEquals(0, pacer.steps(1_000_000))
        pacer.took(1, 2_000_000)
        assertEquals(3, pacer.steps(1_000_000 + 51_000_000))
    }

    @Test fun aLongPauseIsNotPlayedBack() {
        val pacer = LiquidPacer()
        pacer.steps(1_000_000)
        assertEquals(LiquidPacer.MAX_STEPS, pacer.steps(5_000_000_000))
        assertTrue((1..3).sumOf { pacer.steps(5_000_000_000) } <= 1)
    }

    @Test fun aResetForgetsTheTimeOwed() {
        val pacer = LiquidPacer()
        pacer.steps(1_000_000); pacer.took(1, 30_000_000)
        assertTrue(pacer.behind)
        pacer.reset()
        assertFalse(pacer.behind)
        assertEquals(0, pacer.steps(900_000_000))
    }
}
