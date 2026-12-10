package com.juice.core.notify

import com.juice.core.intake.ItemType
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import com.juice.core.routine.Cadence
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReminderPlanTest {
    private val zone = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 3, 10)
    private val everyTwoDays = Cadence(DayOfWeek.entries.toSet(), intervalDays = 2)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = date.atTime(hour, minute).toInstant(zone)

    private fun routine(due: LocalDate, cadence: Cadence = everyTwoDays) =
        Item("r", ItemType.Routine, "Water plants", cadence = cadence, nextDueOn = due)

    private fun timed(status: ItemStatus = ItemStatus.Active, notifyAt: Instant? = at(day, 12), characterId: String? = null) =
        Item("t", ItemType.Task, "Call", status = status, notifyAt = notifyAt, notifyText = "Ring Sam", characterId = characterId)

    @Test
    fun `a routine without a time notifies at 8 on its due day with the title`() {
        assertEquals(Reminder(at(day, 8), "Water plants"), plan(routine(day), at(day, 6), zone))
    }

    @Test
    fun `a routine with an earlier cadence time notifies then`() {
        val cadence = everyTwoDays.copy(time = LocalTime.of(7, 30))
        assertEquals(at(day, 7, 30), plan(routine(day, cadence), at(day, 6), zone)?.at)
    }

    @Test
    fun `a later cadence time notifies an hour before it`() {
        val cadence = everyTwoDays.copy(time = LocalTime.of(19, 0))
        assertEquals(at(day, 18), plan(routine(day, cadence), at(day, 6), zone)?.at)
    }

    @Test
    fun `a time just after 8 notifies at 8`() {
        val cadence = everyTwoDays.copy(time = LocalTime.of(8, 30))
        assertEquals(at(day, 8), plan(routine(day, cadence), at(day, 6), zone)?.at)
    }

    @Test
    fun `a routine advanced two days notifies on that day and not the day between`() {
        val advanced = routine(day.plusDays(2))
        assertEquals(at(day.plusDays(2), 8), plan(advanced, at(day, 9), zone)?.at)
    }

    @Test
    fun `once a due day's moment has passed the next due day is reminded`() {
        assertEquals(at(day.plusDays(2), 8), plan(routine(day), at(day, 9), zone)?.at)
    }

    @Test
    fun `a missed weekday routine reminds on each of its next due days`() {
        // 10 March 2026 is a Tuesday; the bins go out Tuesday, Thursday and Sunday at 7pm.
        val bins = routine(day, Cadence(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SUNDAY), LocalTime.of(19, 0)))
        assertEquals(at(day, 18), plan(bins, at(day, 12), zone)?.at)
        assertEquals(at(day.plusDays(2), 18), plan(bins, at(day, 18), zone)?.at)
        assertEquals(at(day.plusDays(5), 18), plan(bins, at(day.plusDays(2), 20), zone)?.at)
        // Weeks after a missed tick it still reminds on the next bin day.
        assertEquals(at(day.plusDays(21), 18), plan(bins, at(day.plusDays(20), 12), zone)?.at)
    }

    @Test
    fun `a routine with no cadence reminds its due day only`() {
        assertNull(plan(routine(day).copy(cadence = null), at(day, 9), zone))
    }

    @Test
    fun `a routine without a due day plans nothing`() {
        assertNull(plan(routine(day).copy(nextDueOn = null), at(day, 6), zone))
    }

    @Test
    fun `a future notifyAt uses its text`() {
        assertEquals(Reminder(at(day, 12), "Ring Sam"), plan(timed(), at(day, 6), zone))
    }

    @Test
    fun `missing notifyText falls back to the title`() {
        assertEquals("Call", plan(timed().copy(notifyText = null), at(day, 6), zone)?.text)
    }

    @Test
    fun `completed and archived items plan nothing`() {
        assertNull(plan(timed(ItemStatus.Completed), at(day, 6), zone))
        assertNull(plan(timed(ItemStatus.Archived), at(day, 6), zone))
        assertNull(plan(routine(day).copy(status = ItemStatus.Completed), at(day, 6), zone))
    }

    @Test
    fun `coach items plan nothing`() {
        assertNull(plan(timed(characterId = "coach"), at(day, 6), zone))
    }

    @Test
    fun `past or missing notifyAt plans nothing`() {
        assertNull(plan(timed(notifyAt = at(day, 5)), at(day, 6), zone))
        assertNull(plan(timed(notifyAt = null), at(day, 6), zone))
    }

    private val trashDays = Cadence(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY))
    private val guayaquil = java.time.ZoneId.of("America/Guayaquil")
    private val thursday = LocalDate.of(2026, 12, 10)
    private val thursdayAfternoon = Instant.parse("2026-12-10T18:39:00Z")

    @Test
    fun `a routine due today whose morning reminder passed is still due now while the next reminder is on its next day`() {
        val trash = routine(thursday, trashDays)
        assertEquals(LocalDate.of(2026, 12, 12), plan(trash, thursdayAfternoon, guayaquil)?.at?.atZone(guayaquil)?.toLocalDate())
        assertTrue(routineDueNow(trash, thursdayAfternoon, guayaquil))
    }

    @Test
    fun `a routine due today is not due now before its reminder, which is still today`() {
        val trash = routine(thursday, trashDays)
        assertFalse(routineDueNow(trash, Instant.parse("2026-12-10T12:00:00Z"), guayaquil))
    }

    @Test
    fun `a missed routine from an earlier day is due now`() {
        assertTrue(routineDueNow(routine(thursday.minusDays(2), trashDays), thursdayAfternoon, guayaquil))
    }

    @Test
    fun `a routine due on a later day, a finished one and a non routine are not due now`() {
        assertFalse(routineDueNow(routine(LocalDate.of(2026, 12, 12), trashDays), thursdayAfternoon, guayaquil))
        assertFalse(routineDueNow(routine(thursday, trashDays).copy(status = ItemStatus.Completed), thursdayAfternoon, guayaquil))
        assertFalse(routineDueNow(routine(thursday, trashDays).copy(characterId = "coach"), thursdayAfternoon, guayaquil))
        assertFalse(routineDueNow(routine(thursday, trashDays).copy(nextDueOn = null), thursdayAfternoon, guayaquil))
        assertFalse(routineDueNow(timed(), thursdayAfternoon, guayaquil))
    }

    @Test
    fun `a routine due today with no later due day is due now`() {
        assertTrue(routineDueNow(routine(thursday, trashDays).copy(cadence = null), thursdayAfternoon, guayaquil))
    }

    @Test
    fun `the day is read in the routine's zone, not UTC`() {
        // 23:30 in Guayaquil on Thursday is already Friday in UTC; the routine is still due on Thursday there.
        assertTrue(routineDueNow(routine(thursday, trashDays), Instant.parse("2026-12-11T04:30:00Z"), guayaquil))
    }
}
