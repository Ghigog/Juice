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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeadlineNudgeTest {
    private val zone = ZoneOffset.UTC
    private fun item(id: String, notifyAt: String?, deadline: String?, status: ItemStatus = ItemStatus.Active) =
        Item(id, ItemType.Task, id, deadline = deadline?.let(Instant::parse), status = status, notifyAt = notifyAt?.let(Instant::parse))

    private val trash = item("trash", "2026-12-03T09:00:00Z", "2026-12-03T15:00:00Z")
    private val essay = item("essay", "2026-12-05T09:00:00Z", "2026-12-12T23:59:00Z")

    @Test
    fun `half way through either window gives the same speed`() {
        val trashHalf = deadlineNudge(listOf(trash), Instant.parse("2026-12-03T12:00:00Z"), zone)
        val essayHalf = deadlineNudge(listOf(essay), Instant.parse("2026-12-09T04:29:30Z"), zone)
        assertEquals(trashHalf.spinDegPerSec, essayHalf.spinDegPerSec, 0.001f)
        assertEquals(1, trashHalf.incomingCount)
    }

    @Test
    fun `speed starts at the minimum rises monotonically and stays under the maximum`() {
        assertEquals(MIN_NUDGE_SPIN_DEG_PER_SEC, nudgeSpinFor(0f), 0f)
        val speeds = (0..100).map { nudgeSpinFor(it / 100f) }
        assertTrue(speeds.zipWithNext().all { (a, b) -> b > a })
        assertTrue(speeds.last() <= MAX_NUDGE_SPIN_DEG_PER_SEC && MAX_NUDGE_SPIN_DEG_PER_SEC < 720f)
    }

    @Test
    fun `two incoming items count 2 and spin at the one further through`() {
        val now = Instant.parse("2026-12-05T13:00:00Z")
        val nudge = deadlineNudge(listOf(essay, trash.copy(notifyAt = Instant.parse("2026-12-05T10:00:00Z"), deadline = Instant.parse("2026-12-05T15:00:00Z"))), now, zone)
        assertEquals(2, nudge.incomingCount)
        assertEquals(nudgeSpinFor(0.6f), nudge.spinDegPerSec, 0.001f)
    }

    @Test
    fun `ticked or unset items are not incoming`() {
        val now = Instant.parse("2026-12-03T10:00:00Z")
        val ticked = item("t", "2026-12-03T09:00:00Z", "2026-12-04T09:00:00Z", ItemStatus.Completed)
        val noReminder = item("n", null, "2026-12-04T09:00:00Z")
        val noDeadline = item("d", "2026-12-03T09:00:00Z", null)
        val nudge = deadlineNudge(listOf(ticked, noReminder, noDeadline), now, zone)
        assertEquals(DeadlineNudge(0, 0f, null), nudge)
    }

    @Test
    fun `nothing past its reminder gives 0 and the earliest upcoming reminder`() {
        val nudge = deadlineNudge(listOf(essay, trash), Instant.parse("2026-12-03T08:00:00Z"), zone)
        assertEquals(0, nudge.incomingCount)
        assertEquals(0f, nudge.spinDegPerSec, 0f)
        assertEquals(Instant.parse("2026-12-03T09:00:00Z"), nudge.nextChange)
    }

    @Test
    fun `next change is the earliest deadline once reminders have passed `() {
        val nudge = deadlineNudge(listOf(trash, essay), Instant.parse("2026-12-03T10:00:00Z"), zone)
        assertEquals(Instant.parse("2026-12-03T15:00:00Z"), nudge.nextChange)
        assertNull(deadlineNudge(emptyList(), Instant.EPOCH, zone).nextChange)
    }

    @Test
    fun `at and after the deadline an active item is still incoming at max speed`() {
        for (at in listOf("2026-12-03T15:00:00Z", "2026-12-03T16:00:00Z", "2026-12-04T15:00:00Z")) {
            val nudge = deadlineNudge(listOf(trash), Instant.parse(at), zone)
            assertEquals(1, nudge.incomingCount)
            assertEquals(MAX_NUDGE_SPIN_DEG_PER_SEC, nudge.spinDegPerSec, 0.001f)
            assertNull(nudge.nextChange)
        }
    }

    @Test
    fun `a completed or archived overdue item is not incoming`() {
        val now = Instant.parse("2026-12-03T16:00:00Z")
        for (status in listOf(ItemStatus.Completed, ItemStatus.Archived)) {
            assertEquals(DeadlineNudge(0, 0f, null), deadlineNudge(listOf(trash.copy(status = status)), now, zone))
        }
    }

    @Test
    fun `an overdue item beside a future reminder counts 1 and the next change is that reminder`() {
        val nudge = deadlineNudge(listOf(trash, essay), Instant.parse("2026-12-03T16:00:00Z"), zone)
        assertEquals(1, nudge.incomingCount)
        assertEquals(Instant.parse("2026-12-05T09:00:00Z"), nudge.nextChange)
    }

    private val trashRoutine = Item(
        "bins", ItemType.Routine, "Take out the trash every Tue, Thu and Sun at 7pm",
        cadence = Cadence(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SUNDAY), LocalTime.of(19, 0)),
        nextDueOn = LocalDate.of(2026, 12, 10),
        deadline = Instant.parse("2026-12-10T19:00:00Z"),
    )

    @Test
    fun `a timed routine turns the handle from an hour before its time and keeps turning until ticked`() {
        val before = deadlineNudge(listOf(trashRoutine), Instant.parse("2026-12-10T17:59:00Z"), zone)
        assertEquals(DeadlineNudge(0, 0f, Instant.parse("2026-12-10T18:00:00Z")), before)
        val halfway = deadlineNudge(listOf(trashRoutine), Instant.parse("2026-12-10T18:30:00Z"), zone)
        assertEquals(1, halfway.incomingCount)
        assertEquals(nudgeSpinFor(0.5f), halfway.spinDegPerSec, 0.001f)
        assertEquals(Instant.parse("2026-12-10T19:00:00Z"), halfway.nextChange)
        val late = deadlineNudge(listOf(trashRoutine), Instant.parse("2026-12-10T22:00:00Z"), zone)
        assertEquals(MAX_NUDGE_SPIN_DEG_PER_SEC, late.spinDegPerSec, 0.001f)
    }

    @Test
    fun `a routine without a time never turns the handle and ignores a stale reminder`() {
        val untimed = trashRoutine.copy(cadence = trashRoutine.cadence!!.copy(time = null), deadline = null, notifyAt = Instant.parse("2026-12-10T09:00:00Z"))
        assertEquals(DeadlineNudge(0, 0f, null), deadlineNudge(listOf(untimed), Instant.parse("2026-12-10T12:00:00Z"), zone))
    }
}
