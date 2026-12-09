package com.juice.core.notify

import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Slowest handle spin, in degrees per second, the moment a reminder passes. */
const val MIN_NUDGE_SPIN_DEG_PER_SEC = 20f

/** Fastest handle spin, in degrees per second, just before a deadline. */
const val MAX_NUDGE_SPIN_DEG_PER_SEC = 120f

/**
 * What the slice handle shows at one instant.
 *
 * [incomingCount] is how many items are past their reminder and not yet ticked or dismissed (overdue ones included);
 * [spinDegPerSec] is the speed for the most urgent of them (0 when none);
 * [nextChange] is the next instant the set of incoming items changes, or null when it never will.
 */
data class DeadlineNudge(val incomingCount: Int, val spinDegPerSec: Float, val nextChange: Instant?)

/** An item's reminder-to-deadline window, from [start] to [deadline]. */
private class Window(val start: Instant, val deadline: Instant)

/** The window of an Active item with a reminder and a deadline; a timed Routine's reminder is its due day's (see [nudgeStart]). */
private fun Item.window(zone: ZoneId): Window? {
    if (status != ItemStatus.Active) return null
    val start = nudgeStart(this, zone) ?: return null
    return Window(start, deadline ?: return null)
}

/** How far [now] is through the window, 0 at the reminder and 1 at the deadline. */
private fun Window.progress(now: Instant): Float {
    val length = Duration.between(start, deadline).toMillis()
    if (length <= 0) return 1f
    return (Duration.between(start, now).toMillis().toFloat() / length).coerceIn(0f, 1f)
}

/** Spin speed for window progress [p]: eases from the minimum up to the maximum, so it depends on [p] alone. */
fun nudgeSpinFor(p: Float): Float {
    val eased = p.coerceIn(0f, 1f).let { it * it }
    return MIN_NUDGE_SPIN_DEG_PER_SEC + (MAX_NUDGE_SPIN_DEG_PER_SEC - MIN_NUDGE_SPIN_DEG_PER_SEC) * eased
}

/**
 * The nudge for [items] at [now], with Routine times read in [zone]. Incoming means Active with a reminder and deadline set
 * and the reminder reached: past its reminder and not yet ticked or dismissed, so it keeps counting after the deadline.
 */
fun deadlineNudge(items: List<Item>, now: Instant, zone: ZoneId): DeadlineNudge {
    val windows = items.mapNotNull { it.window(zone) }
    val incoming = windows.filter { !it.start.isAfter(now) }
    val spin = incoming.maxOfOrNull { nudgeSpinFor(it.progress(now)) } ?: 0f
    val next = windows.flatMap { listOf(it.start, it.deadline) }.filter { it.isAfter(now) }.minOrNull()
    return DeadlineNudge(incoming.size, spin, next)
}
