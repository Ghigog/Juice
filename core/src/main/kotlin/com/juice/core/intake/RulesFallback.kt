package com.juice.core.intake

import com.juice.core.routine.Cadence
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Local classifier for offline, API failure and on-device-only mode, and the final say on a card's type: the first of [typeRules] to match wins.
 * A list ("Title: a, b and c", "get a, b and c") makes a List, or a Project when it names a date or time; a cadence phrase ("every Sunday") a Routine,
 * a date or time phrase a Goal, a leading action verb ("find my passport") a Task, anything else a Note.
 */
object RulesFallback {
    /** Spans of time; a bare "week" or "month" needs "this", "next" or "end of" to count. */
    private const val PERIOD =
        """end of (the |this |next )?(day|week|month)|eod|eow|eom|""" +
            """(this |next )(week ?end|week|month)|(the )?week ?end(?!\s+\w)"""
    private const val WITHIN = """(?:in|within) (\d+|a|an|one) (hours?|days?|weeks?|months?)"""

    private val monthNames = "jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec"
    private val dateOrTimePhrase = Regex(
        """\b(today|tonight|tomorrow|next (week|month|year|mon|tue|wed|thu|fri|sat|sun)\w*|""" +
            """(mon|tues?|wed(nes)?|thu(rs)?|fri|sat(ur)?|sun)(day)?|""" +
            """($monthNames)[a-z]*\.? \d{1,2}|\d{1,2}(st|nd|rd|th)? ($monthNames)[a-z]*|""" +
            """\d{1,2}[/-]\d{1,2}([/-]\d{2,4})?|\d{4}-\d{2}-\d{2}|""" +
            """\d{1,2}(:\d{2})? ?(am|pm)|\d{1,2}:\d{2}|\d{1,2} ?o['\u2019]?clock|noon|midnight|""" +
            """in \d+ (minutes?|hours?|days?|weeks?|months?)|(by|before|at) \d{1,2}|""" +
            """$PERIOD|$WITHIN)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val verbs = listOf(
        "buy", "call", "send", "email", "finish", "do", "write", "fix", "book", "pay", "order", "reply", "clean", "plan",
        "review", "ship", "pick", "make", "record", "submit", "check", "update", "cancel", "renew", "schedule", "prepare",
        "draft", "read", "text", "ask", "return", "file", "tidy", "wash", "find", "go", "get", "take", "bring", "look",
        "set", "try", "remember", "put", "move", "change", "open", "stop", "start", "see", "meet", "visit", "grab",
        "fetch", "collect", "drop", "cook", "bake", "water", "feed", "walk", "run", "practice", "study", "learn",
        "install", "download", "upload", "sign", "apply", "register", "contact", "message", "rent", "sell", "donate",
        "repair", "replace", "build", "create", "design", "test", "deploy", "organise", "organize", "sort", "pack",
        "unpack", "load", "empty", "vacuum", "sweep", "mop", "iron", "fold", "charge", "print", "scan", "share",
        "post", "invite", "thank", "confirm", "arrange", "deliver", "throw", "hang", "water", "rinse", "wipe",
        "join", "attend", "enrol", "enroll", "subscribe", "reserve", "request", "remind", "follow", "watch", "speak",
        "talk", "discuss", "volunteer", "complete", "add", "remove", "delete",
    )
    private val leadingVerb = Regex(
        """^(?:(?:please|pls|to)\s+)*(${verbs.joinToString("|")})\b""",
        RegexOption.IGNORE_CASE,
    )
    /** Where a shopping-style list ends and the rest of the sentence ("when I go to…", "tomorrow") begins. */
    private val listEnd = Regex(
        """\s+(?:when|while|at|from|in|on|by|before|after|for|if|once|every|daily|weekly|today|tonight|tomorrow|next|this|within)\b.*$""",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_LIST_ITEM_WORDS = 4
    private const val MIN_PLAIN_LIST_ITEMS = 3
    private const val MAX_COLON_TITLE_WORDS = 3
    private const val MIN_BULLETS = 2
    private val bulletMarker = Regex("""^[-\u2022*]\s*""")
    /** Words that open a clause rather than name a thing: an item starting with one means the text is prose. */
    private val clauseOpener = Regex(
        """^(?:instead of|such as|to|so|but|then|maybe|with|that|which|because|and|or|if|when|while|like)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val intervalCadence = Regex(
        """\bevery\s+(?:(\d+|two|three|four)\s+weeks?|other(?:\s+week)?(?!\s+day)|second\s+week)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val dayInterval = Regex(
        """\bevery\s+(?:(\d+|two|three|four|five|six)\s+days?|other\s+day)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** Groups: 1-3 "6pm", 4 "12 o'clock", 5-6 "by 6", 7 "noon" or "midnight", 8-9 a bare 24-hour "19:00". */
    private val clockTime = Regex(
        """\b(?:(?:by|at|before)\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b|""" +
            """\b(?:(?:by|at|before)\s+)?(\d{1,2})\s*o['\u2019]?clock\b|""" +
            """\b(?:by|at|before)\s+(\d{1,2})(?::(\d{2}))?\b|\b(noon|midnight)\b|""" +
            """\b(\d{1,2}):(\d{2})\b""",
        RegexOption.IGNORE_CASE,
    )
    /** A colon that is not part of a clock time, so "19:00" is never a list separator. */
    private val listColon = Regex("""(?<!\d):|:(?!\d)""")
    private val dayWord = Regex("""\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""", RegexOption.IGNORE_CASE)
    private const val WEEKDAY = """(?:mon(?:day)?|tue(?:s(?:day)?)?|wed(?:nesday)?|thu(?:r(?:s(?:day)?)?)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)\b"""
    /** Between two weekdays in a list: ", ", ", and ", " and ", "/", "&" or just a space ("Tuesday Thursday and Sunday"). */
    private const val WEEKDAY_SEPARATOR = """(?:\s*[,/&]\s*(?:and\s+)?|\s+(?:and\s+)?)"""
    private val dailyPhrase = Regex("""\b(?:every ?day|daily)\b""", RegexOption.IGNORE_CASE)
    private val weekdayCadence = Regex(
        """\b(?:every|weekly on)\s+($WEEKDAY(?:$WEEKDAY_SEPARATOR$WEEKDAY)*)""",
        RegexOption.IGNORE_CASE,
    )
    private val weekdayAnywhere = Regex("""\b$WEEKDAY""", RegexOption.IGNORE_CASE)
    private val weekdayName = Regex(WEEKDAY, RegexOption.IGNORE_CASE)
    private val listSplit = Regex(""",|\band\b""", RegexOption.IGNORE_CASE)
    private val period = Regex("""\b($PERIOD)\b""", RegexOption.IGNORE_CASE)
    private val within = Regex("""\b$WITHIN\b""", RegexOption.IGNORE_CASE)

    private const val MONTH = """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"""
    /** Groups: 1 day then 2 month ("14th of Nov"), or 3 month then 4 day ("Nov 14"). Never a numeric date like 14/11. */
    private val monthDate = Regex(
        """\b(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?$MONTH\b|\b$MONTH\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b""",
        RegexOption.IGNORE_CASE,
    )
    private const val LEAP_SEARCH_YEARS = 8

    /**
     * The deadline [text] names by an explicit day and month ("14 Nov", "November 14th") or a day word (today, tonight,
     * tomorrow, a weekday), or null when it names none or a span ("end of the week", "in 3 days") instead. The deadline a
     * model's must agree with the day of.
     */
    fun namedDayDeadline(text: String, now: ZonedDateTime): ZonedDateTime? =
        if (periodEnd(text, now) == null && (monthDate.containsMatchIn(text) || dayWord.containsMatchIn(text))) deadlineIn(text, now) else null

    /** The next date at or after today that [m] names, or null when it is not a real date ("31 Feb"). */
    private fun dateOf(m: MatchResult, today: java.time.LocalDate): java.time.LocalDate? {
        val g = m.groupValues
        val day = (g[1].ifEmpty { g[4] }).toInt()
        val month = java.time.Month.entries.first { it.name.startsWith((g[2].ifEmpty { g[3] }).take(3).uppercase()) }
        return (today.year..today.year + LEAP_SEARCH_YEARS).firstNotNullOfOrNull { y ->
            runCatching { java.time.LocalDate.of(y, month, day) }.getOrNull()?.takeIf { !it.isBefore(today) }
        }
    }

    private class Input(val text: String, val title: String, val now: ZonedDateTime?)

    /** The type rules, checked in order; the first to answer decides. To add a rule, add an entry here and its test. */
    private val typeRules: List<(Input) -> ParsedItem?> = listOf(
        ::listRule, // several concrete tasks in a list
        ::routineRule, // "every …" or another repeat
        ::goalRule, // a date or time
        ::taskRule, // starts with a verb
        { ParsedItem(ItemType.Note, it.title) }, // anything else, "I'd like to…" and "one day…" included
    )

    /** [now] resolves simple phrases like "by 6pm" or "tomorrow" into a deadline. */
    fun classify(rawText: String, now: ZonedDateTime? = null): ParsedItem {
        val text = rawText.trim()
        val input = Input(text, text.take(IntakeValidator.MAX_TITLE_LENGTH), now)
        return withReminder(typeRules.firstNotNullOf { it(input) }, now)
    }

    /** A Goal, Task or Project with a deadline gets the reminder [reminderFor] picks, worded as its title. */
    private fun withReminder(item: ParsedItem, now: ZonedDateTime?): ParsedItem {
        val deadline = item.deadline?.takeIf { now != null && item.type in REMINDED_TYPES }?.atZone(now!!.zone) ?: return item
        val at = reminderFor(deadline, now!!, deadline.toLocalTime() != DATE_ONLY_TIME, item.type) ?: return item
        return item.copy(notifyAt = at.toInstant(), notifyText = item.title)
    }

    private val REMINDED_TYPES = setOf(ItemType.Goal, ItemType.Task, ItemType.Project)

    /** The words of [rawText] that made it a [type], as ranges of its title. Notes and Projects have none. */
    fun spansOf(rawText: String, type: ItemType): List<ChipSpan> {
        val text = rawText.trim()
        val spans = when (type) {
            ItemType.Task -> listOfNotNull(leadingVerb.find(text)?.groups?.get(1)?.let { ChipSpan(ChipKind.Verb, it.range) })
            ItemType.Goal -> listOfNotNull(
                (dayWord.find(text) ?: period.find(text) ?: within.find(text))?.let { ChipSpan(ChipKind.Deadline, it.range) },
            )
            ItemType.Routine -> routineSpans(text)
            ItemType.Note, ItemType.Project, ItemType.List -> emptyList()
        }
        return spans.filter { it.range.last < IntakeValidator.MAX_TITLE_LENGTH }
    }

    private fun routineSpans(text: String): List<ChipSpan> {
        if (dayIntervalOf(text) != null) return listOf(ChipSpan(ChipKind.Interval, dayInterval.find(text)!!.range))
        intervalCadence.find(text)?.let { m ->
            return listOf(ChipSpan(ChipKind.Interval, m.range)) + weekdaySpans(weekdayAnywhere.findAll(text, m.range.last))
        }
        dailyPhrase.find(text)?.let { return listOf(ChipSpan(ChipKind.Interval, it.range)) }
        val m = weekdayCadence.find(text) ?: return emptyList()
        val list = m.groups[1]!!
        val prefix = text.substring(m.range.first, list.range.first).trimEnd()
        val interval = ChipSpan(ChipKind.Interval, m.range.first until m.range.first + prefix.length)
        // Offset the matches inside the list group back into the title.
        val days = weekdayName.findAll(list.value).map {
            ChipSpan(ChipKind.Weekday, (it.range.first + list.range.first)..(it.range.last + list.range.first))
        }
        return listOf(interval) + days
    }

    private fun weekdaySpans(matches: Sequence<MatchResult>) = matches.map { ChipSpan(ChipKind.Weekday, it.range) }.toList()

    /** A list's title, its steps and the text that may name its date (after the colon, so "Sunday roast" is no date). */
    private class ListParse(val title: String?, val steps: List<String>, val dateText: String)

    /** A list with a date or time is a Project with that deadline; with none it is a List. */
    private fun listRule(i: Input): ParsedItem? {
        val list = bulletList(i.text) ?: colonList(i.text) ?: plainList(i.text) ?: return null
        return ParsedItem(
            if (dateOrTimePhrase.containsMatchIn(list.dateText)) ItemType.Project else ItemType.List,
            list.title?.take(IntakeValidator.MAX_TITLE_LENGTH) ?: i.title,
            deadline = i.now?.let { deadlineIn(list.dateText, it) }?.toInstant(),
            subItems = list.steps.take(IntakeValidator.MAX_SUB_ITEMS),
        )
    }

    private fun routineRule(i: Input): ParsedItem? =
        cadenceOf(i.text)?.let { ParsedItem(ItemType.Routine, i.title, cadence = it) }

    private fun goalRule(i: Input): ParsedItem? =
        if (dateOrTimePhrase.containsMatchIn(i.text)) ParsedItem(ItemType.Goal, i.title, deadline = deadlineOf(i)) else null

    private fun taskRule(i: Input): ParsedItem? =
        if (leadingVerb.containsMatchIn(i.text)) ParsedItem(ItemType.Task, i.title) else null

    private fun deadlineOf(i: Input) = i.now?.let { deadlineIn(i.text, it) }?.toInstant()

    /** "every day", "daily", "every Mon and Thu" or "weekly on Friday", with an optional clock time. */
    private fun cadenceOf(text: String): Cadence? {
        dayIntervalOf(text)?.let { return Cadence(DayOfWeek.entries.toSet(), clockTimeIn(text), intervalDays = it) }
        intervalCadence.find(text)?.let { m ->
            val days = weekdayAnywhere.findAll(text, m.range.last).map { dayOfWeek(it.value) }.toSet()
            if (days.isEmpty()) return null
            val interval = when (val n = m.groupValues[1].lowercase()) {
                "" -> 2
                "two" -> 2
                "three" -> 3
                "four" -> 4
                else -> n.toInt()
            }
            return if (interval >= 1) Cadence(days, clockTimeIn(text), interval) else null
        }
        val days = if (dailyPhrase.containsMatchIn(text)) {
            DayOfWeek.entries.toSet()
        } else {
            val list = weekdayCadence.find(text)?.groupValues?.get(1) ?: return null
            weekdayName.findAll(list).map { dayOfWeek(it.value) }.toSet()
        }
        return Cadence(days, clockTimeIn(text))
    }

    /** N of "every N days", "every other day" or "every two…six days" when it is 2..6, else null. */
    private fun dayIntervalOf(text: String): Int? {
        val n = when (val word = dayInterval.find(text)?.groupValues?.get(1)?.lowercase() ?: return null) {
            "" -> 2
            "two" -> 2
            "three" -> 3
            "four" -> 4
            "five" -> 5
            "six" -> 6
            else -> word.toInt()
        }
        return n.takeIf { it in 2..6 }
    }

    private fun dayOfWeek(name: String): DayOfWeek =
        DayOfWeek.entries.first { it.name.startsWith(name.take(3).uppercase()) }

    private fun clockTimeIn(text: String): LocalTime? = clockTime.find(text)?.let { clockOf(it.groupValues, null) }

    /**
     * The time a [clockTime] match names. With [nowHour], "by 6" or "6 o'clock" with no am/pm means the next
     * such hour on the clock face; "noon" and "midnight" are 12:00 and 00:00.
     */
    private fun clockOf(g: List<String>, nowHour: Int?): LocalTime? {
        if (g[7].isNotEmpty()) return if (g[7].equals("noon", ignoreCase = true)) LocalTime.NOON else LocalTime.MIDNIGHT
        var hour = (g[1].ifEmpty { g[4] }.ifEmpty { g[5] }.ifEmpty { g[8] }).toInt()
        val minute = (g[2].ifEmpty { g[6] }.ifEmpty { g[9] }).ifEmpty { "0" }.toInt()
        when (g[3].lowercase()) {
            "pm" -> if (hour < 12) hour += 12
            "am" -> if (hour == 12) hour = 0
            else -> if (nowHour != null && hour in 1..11 && hour < nowHour && hour + 12 > nowHour) hour += 12
        }
        return if (hour in 0..23 && minute in 0..59) LocalTime.of(hour, minute) else null
    }

    /** A title line then 2 or more lines starting with '-', '•' or '*': a list by its marker, the bullets its steps. */
    private fun bulletList(text: String): ListParse? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val bullets = lines.drop(1)
        if (bullets.size < MIN_BULLETS || bulletMarker.containsMatchIn(lines.first()) || bullets.any { !bulletMarker.containsMatchIn(it) }) {
            return null
        }
        val steps = bullets.map { it.replace(bulletMarker, "").trim().replaceFirstChar { c -> c.uppercase() } }
        return ListParse(lines.first(), steps, bullets.joinToString("\n"))
    }

    /** "Launch: write copy, record demo and ship" is titled "Launch" with three steps. */
    private fun colonList(text: String): ListParse? {
        val colon = listColon.find(text)?.range?.first ?: return null
        if (colon <= 0) return null
        val title = text.substring(0, colon).trim()
        if (wordCount(title) > MAX_COLON_TITLE_WORDS) return null
        val after = text.substring(colon + 1)
        val steps = after.split(listSplit).map { it.trim() }.filter { it.isNotEmpty() }
        if (steps.size < 2 || !areListItems(steps)) return null
        return ListParse(title, steps.map { s -> s.replaceFirstChar { it.uppercase() } }, after)
    }

    /**
     * A list with no colon: "get tape, rope and boxes at the warehouse" gives "Get tape", "Get rope", "Get boxes";
     * "call mum, email Sam and book flights" keeps each step's own verb.
     */
    private fun plainList(text: String): ListParse? {
        val verb = leadingVerb.find(text) ?: return null
        val rest = text.substring(verb.range.last + 1).replace(listEnd, "").trimEnd('.', '!', ' ')
        val items = rest.split(listSplit).map { it.trim() }.filter { it.isNotEmpty() }
        if (items.size < MIN_PLAIN_LIST_ITEMS || !areListItems(items)) return null
        val head = verb.groupValues[1].lowercase()
        // Each item after the first leading with its own verb: the list is already steps.
        val steps = if (items.drop(1).all { leadingVerb.containsMatchIn(it) }) {
            listOf("$head ${items.first()}") + items.drop(1)
        } else {
            items.map { "$head $it" }
        }
        return ListParse(null, steps.map { s -> s.replaceFirstChar { it.uppercase() } }, text)
    }

    /** Short noun-phrase-like items: at most 4 words each (a trailing date cut from the last) and none opening a clause. */
    private fun areListItems(items: List<String>): Boolean =
        items.withIndex().none { (n, item) ->
            val counted = if (n == items.lastIndex) item.replace(listEnd, "") else item
            wordCount(counted) > MAX_LIST_ITEM_WORDS || clauseOpener.containsMatchIn(item)
        }

    private fun wordCount(s: String) = s.trim().split(Regex("""\s+""")).count { it.isNotEmpty() }

    /**
     * The day and clock time named in [text], or null when it names neither. The day is a day word or an explicit
     * day and month with no year ("14 Nov", the next one at or after today; an invalid date gives null). Always in the future.
     */
    internal fun deadlineIn(text: String, now: ZonedDateTime): ZonedDateTime? {
        periodEnd(text, now)?.let { return it }
        val explicit = monthDate.find(text)
        // Cut the date out so "by 14 Nov" is not read as 14:00.
        val rest = if (explicit == null) text else text.removeRange(explicit.range)
        val explicitDate = explicit?.let { dateOf(it, now.toLocalDate()) ?: return null }
        val time = clockTime.find(rest)
        val day = if (explicitDate != null) null else dayWord.find(rest)?.value?.lowercase()
        if (time == null && day == null && explicitDate == null) return null
        // A day with no time means by the end of that day.
        var hour = END_OF_DAY_HOUR
        var minute = END_OF_DAY_MINUTE
        if (time != null) {
            val clock = clockOf(time.groupValues, now.hour) ?: return null
            hour = clock.hour
            minute = clock.minute
        }
        var date = explicitDate ?: now.toLocalDate()
        when (day) {
            null, "today", "tonight" -> Unit
            "tomorrow" -> date = date.plusDays(1)
            else -> date = date.with(TemporalAdjusters.next(DayOfWeek.valueOf(day.uppercase())))
        }
        var at = date.atTime(hour, minute).atZone(now.zone)
        if (!at.isAfter(now)) {
            if (explicitDate != null) return null
            if (day != null && day != "today" && day != "tonight") return null
            at = at.plusDays(1)
        }
        return at.truncatedTo(ChronoUnit.MINUTES)
    }

    /**
     * Spans rather than moments: "end of the week", "this weekend", "next month" mean the end of
     * that span; "in 3 days" or "within a week" count from now.
     */
    internal fun periodEnd(text: String, now: ZonedDateTime): ZonedDateTime? {
        within.find(text)?.let { m ->
            val n = m.groupValues[1].lowercase().let { if (it in setOf("a", "an", "one")) 1L else it.toLong() }
            val unit = when (m.groupValues[2].lowercase().removeSuffix("s")) {
                "hour" -> ChronoUnit.HOURS
                "day" -> ChronoUnit.DAYS
                "week" -> ChronoUnit.WEEKS
                else -> ChronoUnit.MONTHS
            }
            return now.plus(n, unit).truncatedTo(ChronoUnit.MINUTES)
        }
        val span = period.find(text)?.value?.lowercase()?.replace(Regex("\\s+"), " ")?.replace("week end", "weekend")
            ?: return null
        val today = now.toLocalDate()
        val sunday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        val date = when {
            span.endsWith("day") || span == "eod" -> today
            span.startsWith("next") && (span.endsWith("week") || span.endsWith("weekend")) -> sunday.plusWeeks(1)
            span.startsWith("next") && span.endsWith("month") -> today.plusMonths(1).with(TemporalAdjusters.lastDayOfMonth())
            span.endsWith("week") || span.endsWith("weekend") || span == "eow" -> sunday
            span.endsWith("month") || span == "eom" -> today.with(TemporalAdjusters.lastDayOfMonth())
            else -> return null
        }
        return date.atTime(END_OF_DAY_HOUR, END_OF_DAY_MINUTE).atZone(now.zone)
    }

    private const val END_OF_DAY_HOUR = 23
    private const val END_OF_DAY_MINUTE = 59
}
