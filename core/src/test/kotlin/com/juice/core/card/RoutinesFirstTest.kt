package com.juice.core.card

import com.juice.core.intake.ItemType
import com.juice.core.model.Item
import com.juice.core.routine.Cadence
import java.time.DayOfWeek
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class RoutinesFirstTest {
    private val daily = Cadence(DayOfWeek.values().toSet())

    private fun note(id: String, starred: Boolean = false) =
        Item(id, ItemType.Note, id, starredAt = if (starred) Instant.parse("2026-01-01T00:00:00Z") else null)

    private fun routine(id: String, at: String? = null) = Item(
        id, ItemType.Routine, id, cadence = daily, deadline = at?.let { Instant.parse("2026-01-01T${it}:00Z") },
    )

    private fun ids(items: List<Item>) = items.map { it.id }

    @Test
    fun routinesComeBeforeEveryOtherCardEvenStarredOnes() =
        assertEquals(listOf("r", "s", "a"), ids(listOf(note("s", starred = true), note("a"), routine("r")).withRoutinesFirst()))

    @Test
    fun theSoonestDueRoutineIsFirstAndUntimedOnesFollow() =
        assertEquals(
            listOf("early", "late", "untimed"),
            ids(listOf(routine("untimed"), routine("late", "18:00"), note("a"), routine("early", "07:30")).withRoutinesFirst())
                .take(3),
        )

    @Test
    fun otherCardsKeepTheirOrder() =
        assertEquals(listOf("r", "c", "a", "b"), ids(listOf(note("c"), routine("r"), note("a"), note("b")).withRoutinesFirst()))

    @Test
    fun aListWithNoRoutinesIsUnchanged() =
        assertEquals(listOf("b", "a"), ids(listOf(note("b"), note("a")).withRoutinesFirst()))
}
