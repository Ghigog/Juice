package com.juice.core.notify

import com.juice.core.intake.ItemType
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** A notification to post at [at] saying [text]. */
data class Reminder(val at: Instant, val text: String)

/** The morning hour a Routine with no time notifies at; a timed one is never reminded earlier than this unless its time is. */
private val MORNING: LocalTime = LocalTime.of(8, 0)

/** How long before a timed Routine's time it reminds, and the handle starts to turn. */
val ROUTINE_REMINDER_LEAD: Duration = Duration.ofHours(1)

/** The most due days looked through for a Routine's next reminder: years of a daily one. */
private const val MAX_OCCURRENCES = 1000

/** The next reminder for [item] after [now], or null when it should not notify. */
fun plan(item: Item, now: Instant, zone: ZoneId): Reminder? {
    if (item.status != ItemStatus.Active || item.characterId != null) return null
    return if (item.type == ItemType.Routine) routineReminder(item, now, zone) else itemReminder(item)?.takeIf { it.at.isAfter(now) }
}

/**
 * When a Routine due on [due] reminds: 08:00 with no [time]; with one, an hour before it (not before 08:00), or at the time
 * itself when that is 08:00 or earlier.
 */
fun routineReminderAt(due: LocalDate, time: LocalTime?, zone: ZoneId): Instant {
    val at = when {
        time == null -> MORNING
        time <= MORNING -> time
        else -> maxOf(time.minus(ROUTINE_REMINDER_LEAD), MORNING)
    }
    return due.atTime(at).atZone(zone).toInstant()
}

/**
 * When the handle starts turning for [item]: its own reminder, or for a timed Routine the reminder of its due day, so the
 * handle turns from then to the Routine's time and keeps turning until it is ticked. Null when it has none.
 */
fun nudgeStart(item: Item, zone: ZoneId): Instant? {
    if (item.type != ItemType.Routine) return item.notifyAt
    val time = item.cadence?.time ?: return null
    return routineReminderAt(item.nextDueOn ?: return null, time, zone)
}

/**
 * True when [item] is a Routine due by the day of [now] whose reminder for that day has already passed, so [plan] has
 * moved on to a later due day. It is still due today until it is ticked, so the card says that instead of the later reminder.
 */
fun routineDueNow(item: Item, now: Instant, zone: ZoneId): Boolean {
    if (item.type != ItemType.Routine || item.status != ItemStatus.Active || item.characterId != null) return false
    val due = item.nextDueOn ?: return false
    val today = now.atZone(zone).toLocalDate()
    if (due.isAfter(today)) return false
    val next = plan(item, now, zone) ?: return true
    return next.at.atZone(zone).toLocalDate().isAfter(today)
}

private fun itemReminder(item: Item): Reminder? {
    val at = item.notifyAt ?: return null
    val text = item.notifyText ?: item.title
    return Reminder(at, text)
}

/** The first due day from its next one whose reminder is still to come, so a missed or already reminded day does not end its reminders. */
private fun routineReminder(item: Item, now: Instant, zone: ZoneId): Reminder? {
    var due = item.nextDueOn ?: return null
    val cadence = item.cadence
    repeat(MAX_OCCURRENCES) {
        val at = routineReminderAt(due, cadence?.time, zone)
        if (at.isAfter(now)) return Reminder(at, item.title)
        due = cadence?.nextDueAfter(due) ?: return null
    }
    return null
}
