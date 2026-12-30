package com.juice.core.liquid

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SprayTest {
    private fun Spray.launchMany(n: Int) = repeat(n) { launch(100f, 10f, 0f, -15f, 0f) }

    @Test fun juiceFliesOnFromWhereItLeftTheGlass() {
        val s = Spray(Random(1))
        s.launch(100f, 10f, 0f, -15f, 0f)
        assertEquals(100f, s.x[0]); assertEquals(10f, s.y[0])
        s.step()
        assertTrue(s.y[0] < 0f)
    }

    @Test fun someOfTheJuiceTurnsToFoamAndSomeStaysJuice() {
        val s = Spray(Random(1))
        s.launchMany(100)
        repeat(50) { s.step() }
        assertTrue((0 until s.count).any { s.foam[it] == 1f })
        assertTrue((0 until s.count).any { s.foam[it] == 0f })
    }

    @Test fun whatGoesUpComesDownAndIsGone() {
        val s = Spray(Random(1))
        s.launchMany(100)
        repeat(20) { s.step() }
        assertTrue((0 until s.count).minOf { s.y[it] } < -200f)
        repeat(50) { s.step() }
        assertTrue((0 until s.count).any { s.vy[it] > 0f })
        repeat(100) { s.step() }
        assertEquals(0, s.count)
    }

    @Test fun dropsHaveASizeUntilTheyAreGoneAndNeverOutgrowTheirLimit() {
        val s = Spray(Random(1))
        repeat(200) {
            s.launchMany(40); s.step()
            assertTrue(s.count <= Spray.CAPACITY)
            assertTrue((0 until s.count).all { s.size(it) > 0f })
        }
    }

    @Test fun theSameSeedSpraysTheSameDrops() {
        val a = Spray(Random(7)); val b = Spray(Random(7))
        for (s in listOf(a, b)) { s.launchMany(50); repeat(30) { s.step() } }
        assertEquals(a.count, b.count)
        assertContentEquals(a.x.copyOf(a.count), b.x.copyOf(b.count))
    }
}
