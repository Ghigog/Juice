package com.juice.core.character

/** How the player is keeping up with a coach's tasks. */
enum class Pace { Unknown, GoingWell, Mixed, Struggling }

/** One of a coach's regular tasks and how often it was [done] or [missed] since the last conversation. */
data class TaskProgress(val title: String, val cadence: String?, val done: Int, val missed: Int)

/**
 * What the player did with a coach's tasks since their last conversation. [done] and [missed] also count tasks that are
 * gone by now, so they can be more than the [tasks] add up to. A skipped occurrence counts as missed.
 */
data class CoachProgress(
    val done: Int = 0,
    val missed: Int = 0,
    val tasks: List<TaskProgress> = emptyList(),
    val finishedOnce: List<String> = emptyList(),
    val openOnce: List<String> = emptyList(),
) {
    val pace: Pace
        get() {
            val ticked = done + finishedOnce.size
            val total = ticked + missed
            return when {
                total < MIN_SIGNAL -> Pace.Unknown
                ticked >= total * WELL_SHARE -> Pace.GoingWell
                ticked < total * STRUGGLING_SHARE -> Pace.Struggling
                else -> Pace.Mixed
            }
        }

    private companion object {
        /** Fewer ticks and misses than this say nothing yet. */
        const val MIN_SIGNAL = 3
        const val WELL_SHARE = 0.8
        const val STRUGGLING_SHARE = 0.5
    }
}

/** The part of a coach's prompt that turns a chat into a check-in instead of a first interview. */
object CheckInPrompt {
    /** Sent as the player's turn so the coach speaks first; never shown or saved. */
    const val OPENING_REQUEST = "(The player just opened a check-in with you. Say your opening message now.)"

    /** The instructions and the report on [progress]; [daysSince] is how long ago the last conversation was. */
    fun section(progress: CoachProgress, daysSince: Long): String = buildString {
        append(
            """
            This chat is a check-in. You and the player have already met, you already interviewed them, and they are on your tasks. This replaces the interview steps above:
            - Do not introduce yourself, repeat your disclaimer or redo the first interview. Ask again about their routine or health only if something changed.
            - Open by reacting to the record below in your own voice, naming a real task and how it went. Then ask one short question about it.
            - ${tone(progress.pace)}
            - Then suggest at least one fresh task idea that builds on what works or replaces what does not, to keep them inspired. Ask what they think of it.
            - After one to three replies from the player, when you agree on what to add, change, remove or keep, reply [ready]. The proposal holds only the differences; an empty task list means everything stays as it is.
            - Never invent numbers. Use only the record below.
            """.trimIndent(),
        )
        append("\n\nThe record since your last conversation (${days(daysSince)}):")
        if (progress.done + progress.missed == 0) {
            append("\n- No regular task has been ticked or missed on record yet.")
        } else {
            append("\n- Regular tasks: done ${progress.done}, missed or skipped ${progress.missed}.")
        }
        progress.tasks.forEach { task ->
            append("\n- ${task.title}${task.cadence?.let { " ($it)" }.orEmpty()}: ")
            append(if (task.done + task.missed == 0) "nothing on record yet" else "done ${task.done}, missed ${task.missed}")
        }
        progress.finishedOnce.forEach { append("\n- One-off finished: $it") }
        progress.openOnce.forEach { append("\n- One-off still open: $it") }
    }

    private fun tone(pace: Pace): String = when (pace) {
        Pace.GoingWell -> "It is going well: celebrate it, and offer a small step up or something new."
        Pace.Struggling -> "They are struggling: be honest but kind, never shame them, find out what gets in the way, and offer something smaller or different."
        Pace.Mixed -> "It is mixed: praise what stuck, and find out why the rest did not."
        Pace.Unknown -> "There is too little on record to judge: do not praise or scold, ask how it has been going."
    }

    private fun days(count: Long): String = when {
        count <= 0 -> "earlier today"
        count == 1L -> "1 day ago"
        else -> "$count days ago"
    }
}
