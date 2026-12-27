package com.darwinmaps.app

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** A stretch of a day, in seconds since its midnight. One that runs past midnight ends beyond 86400. */
data class Span(val from: Int, val to: Int)

/** The hours of each day of a week, Sunday first. A day without any is closed. */
data class Week(
    val days: List<List<Span>>,
    /** Set for hours that only hold for a while, as over a holiday: from and until, in seconds since 1970. */
    val during: LongRange? = null,
)

/** When a place is open, in its own time. */
data class Hours(val usual: Week, val special: Week? = null, val zone: String = "") {
    enum class Kind { Open, Soon, Closed }

    /** How things stand: [text] as "Closed Today", and [next] as "Opens Mon 09:00". */
    data class State(val kind: Kind, val text: String, val next: String = "")

    private fun at(seconds: Long) = Instant.ofEpochSecond(seconds)
        .atZone(runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.systemDefault()))

    /** The week in force at a time, in seconds since 1970. */
    fun week(at: Long): Week = special?.takeIf { it.during?.contains(at) == true } ?: usual

    /** How things stand at [now], in seconds since 1970. [time] words a time of day. */
    fun state(now: Long, time: (Int) -> String): State {
        val here = at(now)
        val today = here.dayOfWeek.value % 7
        val clock = here.toLocalTime().toSecondOfDay()
        /** The spans of the day that is [ahead] days from today. */
        fun spans(ahead: Int) = week(now + ahead * DAY.toLong()).days[Math.floorMod(today + ahead, 7)]

        // Either one of today's, or the end of one that began yesterday.
        val end = spans(0).firstOrNull { clock >= it.from && clock < it.to }?.to
            ?: spans(-1).firstOrNull { clock < it.to - DAY }?.let { it.to - DAY }
        if (end != null) {
            // Open past midnight may be written as two days that meet.
            var until: Int = end
            var days = 1
            while (days <= 7 && until == days * DAY) {
                val more = spans(days).firstOrNull { it.from == 0 } ?: break
                until = days * DAY + more.to
                days++
            }
            if (until - clock >= 7 * DAY) return State(Kind.Open, "Open 24 Hours")
            val next = "Closes " + time(until % DAY)
            return if (until - clock <= SOON) State(Kind.Soon, "Closing Soon", next) else State(Kind.Open, "Open", next)
        }
        for (ahead in 0..7) {
            val opens = spans(ahead).map { it.from }.filter { ahead > 0 || it > clock }.minOrNull() ?: continue
            val day = if (ahead == 0) "" else dayName((today + ahead) % 7, short = true) + " "
            val next = "Opens $day${time(opens)}"
            return when {
                ahead * DAY + opens - clock <= SOON -> State(Kind.Soon, "Opening Soon", next)
                spans(0).isEmpty() -> State(Kind.Closed, "Closed Today", next)
                else -> State(Kind.Closed, "Closed", next)
            }
        }
        return State(Kind.Closed, "Closed")
    }

    companion object {
        const val DAY = 86_400
        private const val SOON = 3_600

        private fun dayName(sunday: Int, short: Boolean) = DayOfWeek.of(if (sunday == 0) 7 else sunday)
            .getDisplayName(if (short) TextStyle.SHORT else TextStyle.FULL, Locale.getDefault())

        /** A week as rows of days and their hours, with days alike taken together: "Mon – Sat". */
        fun rows(week: Week, firstDay: Int, time: (Int) -> String): List<Pair<String, String>> {
            val runs = ArrayList<MutableList<Int>>()
            for (day in (0..6).map { (firstDay + it) % 7 }) {
                val last = runs.lastOrNull()
                if (last != null && week.days[last[0]] == week.days[day]) last += day else runs += mutableListOf(day)
            }
            return runs.map { run ->
                val days = when (run.size) {
                    7 -> "Every Day"
                    1 -> dayName(run[0], short = false)
                    else -> "${dayName(run.first(), true)} – ${dayName(run.last(), true)}"
                }
                val spans = week.days[run[0]]
                days to when {
                    spans.isEmpty() -> "Closed"
                    spans == listOf(Span(0, DAY)) -> "Open 24 Hours"
                    else -> spans.joinToString("\n") { "${time(it.from)} – ${time(it.to % DAY)}" }
                }
            }
        }
    }
}
