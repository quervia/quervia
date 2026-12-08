package de.quervia.app.place

import ch.poole.openinghoursparser.DateRange
import ch.poole.openinghoursparser.DateWithOffset
import ch.poole.openinghoursparser.Holiday
import ch.poole.openinghoursparser.OpeningHoursParser
import ch.poole.openinghoursparser.Rule
import ch.poole.openinghoursparser.RuleModifier
import ch.poole.openinghoursparser.TimeSpan
import ch.poole.openinghoursparser.WeekDayRange
import ch.poole.openinghoursparser.WeekRange
import ch.poole.openinghoursparser.YearRange
import de.quervia.app.data.MINUTES_PER_HOUR
import de.quervia.app.data.OSM_TAG_MAX_LENGTH
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.util.Locale

/** Open or closed at a moment, by a place's OSM `opening_hours`. */
internal sealed interface OpenState {
    /** [until]: the next closing within about a week, or null when it does not close within that time. */
    data class Open(val until: LocalDateTime?) : OpenState

    /** [opens]: the next opening within about a week, or null when none is known. */
    data class Closed(val opens: LocalDateTime?) : OpenState
}

/** One day of the week as the place view lists it: [text] is "08:00–18:00", "geschlossen" or "unbekannt". */
internal data class OpeningDay(val days: String, val text: String, val today: Boolean)

/**
 * A place's OSM `opening_hours`, evaluated on the device in local time ([PlanningZone]), so it also works for saved
 * destinations without network. The parser (Simon Poole's, MIT) reads the syntax; the rules are applied here as OSM defines
 * them: a later rule for a day replaces the earlier ones, "," adds, "off" closes, "||" applies only to days no rule named.
 *
 * What needs more than the text gives, such as sunrise, school holidays or "every 30 minutes", is not guessed: [parse]
 * then returns null and the place view shows the text as it is. Public holidays ("PH") are the nationwide German ones;
 * holidays of single states are not known.
 */
internal class OpeningHours private constructor(val text: String, private val rules: List<Rule>) {
    /** "PH" appears: holidays of single states may differ. */
    val mentionsHolidays get() = rules.any { rule -> rule.holidays?.isNotEmpty() == true }

    /** Open or closed at [time]; null where the hours are unknown then ("unknown" modifier, open end, only a comment). */
    fun stateAt(time: LocalDateTime): OpenState? {
        val from = time.toLocalDate().minusDays(1)
        val open = merged((0L..HORIZON_DAYS).flatMap { day -> absolute(from.plusDays(day), schedule(from.plusDays(day)).open) })
        val unknown = (0L..HORIZON_DAYS).flatMap { day -> absolute(from.plusDays(day), schedule(from.plusDays(day)).unknown) }
        if (unknown.any { (start, end) -> !time.isBefore(start) && time.isBefore(end) }) return null
        val horizon = from.plusDays(HORIZON_DAYS).atStartOfDay()
        open.firstOrNull { (start, end) -> !time.isBefore(start) && time.isBefore(end) }?.let { (_, end) ->
            return OpenState.Open(end.takeIf { it.isBefore(horizon) })
        }
        // A closing day may still be unknown in parts; the next opening is then not certain either.
        val next = open.firstOrNull { (start, _) -> start.isAfter(time) }?.first
        val nextUnknown = unknown.filter { (start, _) -> start.isAfter(time) }.minOfOrNull { it.first }
        return OpenState.Closed(next?.takeIf { nextUnknown == null || it.isBefore(nextUnknown) })
    }

    /** The week from [today]'s Monday, days with the same hours joined ("Mo–Fr 08:00–18:00"). */
    fun week(today: LocalDate): List<OpeningDay> {
        val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
        val days = (0L until DAYS_PER_WEEK).map { monday.plusDays(it) }.map { day -> day to dayText(schedule(day)) }
        val result = mutableListOf<OpeningDay>()
        var first = 0
        for (index in days.indices) {
            val last = index == days.lastIndex || days[index + 1].second != days[index].second
            if (!last) continue
            val (start, end) = days[first].first to days[index].first
            val label = if (start == end) {
                DAY_NAMES[start.dayOfWeek.value - 1]
            } else {
                "${DAY_NAMES[start.dayOfWeek.value - 1]}${if (index - first == 1) ", " else "–"}${DAY_NAMES[end.dayOfWeek.value - 1]}"
            }
            result += OpeningDay(label, days[index].second, !today.isBefore(start) && !today.isAfter(end))
            first = index + 1
        }
        return result
    }

    private class Day(val open: List<IntRange>, val unknown: List<IntRange>)

    /** Minutes after the day's midnight; an end after 24:00 runs into the next day. */
    private fun schedule(date: LocalDate): Day {
        var open = listOf<IntRange>()
        var unknown = listOf<IntRange>()
        var matched = false
        for (rule in rules) {
            if (rule.isFallBack && matched) continue
            if (!applies(rule, date)) continue
            val times = spans(rule)
            val modifier = rule.modifier?.modifier
            // A day without times but with a remark ("nach Vereinbarung") says nothing certain; the parser keeps the remark on the
            // rule or on its modifier.
            val commentOnly = rule.times.isNullOrEmpty() &&
                !rule.isTwentyfourseven &&
                modifier != RuleModifier.Modifier.OFF &&
                modifier != RuleModifier.Modifier.CLOSED &&
                (rule.comment != null || rule.modifier?.comment != null)
            val kind = when {
                commentOnly || modifier == RuleModifier.Modifier.UNKNOWN -> Kind.UNKNOWN
                modifier == RuleModifier.Modifier.OFF || modifier == RuleModifier.Modifier.CLOSED -> Kind.CLOSED
                else -> Kind.OPEN
            }
            val openEnded = rule.times.orEmpty().filter { it.isOpenEnded }.map { it.start until MINUTES_PER_DAY }
            if (!rule.isAdditive || !matched) {
                // A rule for this day replaces what earlier rules said about it; "off" with times only closes those times.
                when (kind) {
                    Kind.OPEN -> {
                        open = times
                        unknown = openEnded
                    }
                    Kind.UNKNOWN -> {
                        open = emptyList()
                        unknown = times
                    }
                    Kind.CLOSED -> if (rule.times.isNullOrEmpty()) {
                        open = emptyList()
                        unknown = emptyList()
                    } else {
                        open = minus(open, times)
                        unknown = minus(unknown, times)
                    }
                }
            } else {
                when (kind) {
                    Kind.OPEN -> {
                        open = open + times
                        unknown = unknown + openEnded
                    }
                    Kind.UNKNOWN -> unknown = unknown + times
                    Kind.CLOSED -> {
                        open = minus(open, times)
                        unknown = minus(unknown, times)
                    }
                }
            }
            matched = true
        }
        return Day(open, unknown)
    }

    private enum class Kind { OPEN, CLOSED, UNKNOWN }

    private fun spans(rule: Rule): List<IntRange> {
        if (rule.isTwentyfourseven || rule.times.isNullOrEmpty()) return listOf(0 until MINUTES_PER_DAY)
        return rule.times.orEmpty().filterNot { it.isOpenEnded }.map { span ->
            // "22:00-02:00" is stored as 22:00 to 26:00 by the parser, a plain "24:00" end as 1440.
            val end = if (span.end <= span.start) span.end + MINUTES_PER_DAY else span.end
            span.start until end
        }
    }

    private fun applies(rule: Rule, date: LocalDate): Boolean {
        rule.years?.takeIf { it.isNotEmpty() }?.let { years -> if (years.none { it.contains(date.year) }) return false }
        rule.weeks?.takeIf {
            it.isNotEmpty()
        }?.let { weeks -> if (weeks.none { it.contains(date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)) }) return false }
        rule.dates?.takeIf { it.isNotEmpty() }?.let { dates -> if (dates.none { it.contains(date) }) return false }
        val days = rule.days.orEmpty()
        val holidays = rule.holidays.orEmpty()
        if (days.isEmpty() && holidays.isEmpty()) return true
        return days.any { it.contains(date) } || holidays.any { holiday -> isPublicHoliday(date.minusDays(holiday.offset.toLong())) }
    }

    private fun dayText(day: Day): String = when {
        day.unknown.isNotEmpty() && day.open.isEmpty() -> "unbekannt"
        day.open.isEmpty() -> "geschlossen"
        else -> merged(day.open.map { it.first.toLong() to it.last.toLong() + 1 }).joinToString(", ") { (start, end) ->
            if (start == 0L && end >= MINUTES_PER_DAY) "24 Stunden" else "${clockText(start)}–${clockText(end)}"
        } + if (day.unknown.isNotEmpty()) ", sonst unbekannt" else ""
    }

    companion object {
        private const val MINUTES_PER_DAY = 1440
        private const val DAYS_PER_WEEK = 7

        /** Dates as sortable numbers, 2026-12-24 as 20261224. */
        private const val YEAR_KEY = 10_000
        private const val MONTH_KEY = 100

        /** A range without a day runs to the end of the month, whatever its length. */
        private const val MONTH_END = 31

        /** Neujahr, Tag der Arbeit, Tag der Deutschen Einheit, both Christmas days (month to day). */
        private val FIXED_HOLIDAYS = setOf(1 to 1, 5 to 1, 10 to 3, 12 to 25, 12 to 26)

        /** Karfreitag, Ostermontag, Christi Himmelfahrt, Pfingstmontag (days from Easter Sunday). */
        private val EASTER_HOLIDAYS = setOf(-2L, 1L, 39L, 50L)

        /** How far ahead the next opening or closing is looked for; a day before is included for hours past midnight. */
        private const val HORIZON_DAYS = 8L
        private val DAY_NAMES = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

        /** The hours, or null when the text cannot be read or needs more than it gives (see the class). */
        fun parse(text: String?): OpeningHours? {
            if (text.isNullOrBlank() || text.length > OSM_TAG_MAX_LENGTH) return null
            return try {
                val rules = OpeningHoursParser(text.trim().byteInputStream(Charsets.UTF_8)).rules(false)
                rules.takeIf { it.isNotEmpty() && it.all(::supported) }?.let { OpeningHours(text.trim(), it) }
            } catch (_: Exception) {
                null
            } catch (_: Error) {
                // The generated parser reports some broken input as TokenMgrError.
                null
            }
        }

        private fun supported(rule: Rule): Boolean {
            val times = rule.times.orEmpty().all { span ->
                span.startEvent == null &&
                    span.endEvent == null &&
                    span.interval == 0 &&
                    span.start in 0..MINUTES_PER_DAY &&
                    (span.isOpenEnded || span.end != TimeSpan.UNDEFINED_TIME)
            }
            val days = rule.days.orEmpty().all { range -> range.offset == 0 && range.nths.orEmpty().all { it.startNth != 0 } }
            val holidays = rule.holidays.orEmpty().all { it.type == Holiday.Type.PH }
            val dates = rule.dates.orEmpty().all { range ->
                range.interval == 0 &&
                    plain(range.startDate) &&
                    (
                        range.endDate?.let {
                            plain(it, end = true)
                        } ?: true
                        )
            }
            val years = rule.years.orEmpty().all { it.startYear != YearRange.UNDEFINED_YEAR }
            val weeks = rule.weeks.orEmpty().all { it.startWeek != WeekRange.UNDEFINED_WEEK }
            return times && days && holidays && dates && years && weeks
        }

        /** A fixed month and day; an [end] may leave out the month when it is the start's ("Dec 24-26"). */
        private fun plain(date: DateWithOffset, end: Boolean = false) = date.varDate == null &&
            date.nthWeekDay == null &&
            date.weekDayOffset == null &&
            date.dayOffset == 0 &&
            !date.isOpenEnded &&
            (date.month != null || (end && !date.undefinedDay()))

        private fun YearRange.contains(year: Int): Boolean {
            val end = when {
                isOpenEnded -> Int.MAX_VALUE
                endYear == YearRange.UNDEFINED_YEAR -> startYear
                else -> endYear
            }
            return year in startYear..end && (interval <= 1 || (year - startYear) % interval == 0)
        }

        private fun WeekRange.contains(week: Int): Boolean {
            val end = if (endWeek == WeekRange.UNDEFINED_WEEK) startWeek else endWeek
            return week in startWeek..end && (interval <= 1 || (week - startWeek) % interval == 0)
        }

        private fun WeekDayRange.contains(date: LocalDate): Boolean {
            val day = date.dayOfWeek.value - 1
            val start = startDay.ordinal
            val end = endDay?.ordinal ?: start
            val inRange = if (start <= end) day in start..end else day >= start || day <= end
            if (!inRange) return false
            val nths = nths.orEmpty()
            if (nths.isEmpty()) return true
            val fromStart = (date.dayOfMonth - 1) / DAYS_PER_WEEK + 1
            val fromEnd = -((date.lengthOfMonth() - date.dayOfMonth) / DAYS_PER_WEEK + 1)
            return nths.any { nth ->
                val last = if (nth.endNth == ch.poole.openinghoursparser.Nth.INVALID_NTH) nth.startNth else nth.endNth
                fromStart in nth.startNth..last || fromEnd in nth.startNth..last
            }
        }

        /** Month and day ranges, also across the turn of the year ("Nov-Feb"); a range of whole months ends with the last one. */
        private fun DateRange.contains(date: LocalDate): Boolean {
            val start = startDate
            val end = endDate
            fun key(year: Int, month: Int, day: Int) = year * YEAR_KEY + month * MONTH_KEY + day
            val year = if (start.year != YearRange.UNDEFINED_YEAR) start.year else null
            val startDay = if (start.undefinedDay()) 1 else start.day
            val startMonth = start.month.ordinal + 1
            val (endMonth, endDay, endYear) = if (end == null) {
                Triple(startMonth, if (start.undefinedDay()) MONTH_END else start.day, year)
            } else {
                Triple(
                    end.month?.let { it.ordinal + 1 } ?: startMonth,
                    if (end.undefinedDay()) MONTH_END else end.day,
                    if (end.year != YearRange.UNDEFINED_YEAR) end.year else year
                )
            }
            if (year != null) {
                val today = key(date.year, date.monthValue, date.dayOfMonth)
                return today >= key(year, startMonth, startDay) && today <= key(endYear ?: year, endMonth, endDay)
            }
            val today = key(0, date.monthValue, date.dayOfMonth)
            val from = key(0, startMonth, startDay)
            val to = key(0, endMonth, endDay)
            return if (from <= to) today in from..to else today >= from || today <= to
        }

        /** The public holidays of all of Germany. */
        fun isPublicHoliday(date: LocalDate): Boolean {
            val easter = easterSunday(date.year)
            if (date.monthValue to date.dayOfMonth in FIXED_HOLIDAYS) return true
            return ChronoUnit.DAYS.between(easter, date) in EASTER_HOLIDAYS
        }

        /** Gauss's rule for the Gregorian calendar (anonymous Gregorian algorithm). */
        @Suppress("MagicNumber") // The numbers are the algorithm.
        private fun easterSunday(year: Int): LocalDate {
            val a = year % 19
            val b = year / 100
            val c = year % 100
            val d = b / 4
            val e = b % 4
            val f = (b + 8) / 25
            val g = (b - f + 1) / 3
            val h = (19 * a + b - d - g + 15) % 30
            val i = c / 4
            val k = c % 4
            val l = (32 + 2 * e + 2 * i - h - k) % 7
            val m = (a + 11 * h + 22 * l) / 451
            val month = (h + l - 7 * m + 114) / 31
            val day = (h + l - 7 * m + 114) % 31 + 1
            return LocalDate.of(year, month, day)
        }

        private fun clockText(minutes: Long): String {
            val inDay = if (minutes == MINUTES_PER_DAY.toLong()) MINUTES_PER_DAY.toLong() else minutes % MINUTES_PER_DAY
            return String.format(Locale.GERMANY, "%02d:%02d", inDay / MINUTES_PER_HOUR, inDay % MINUTES_PER_HOUR)
        }

        private fun absolute(date: LocalDate, ranges: List<IntRange>) = ranges.map { range ->
            date.atStartOfDay().plusMinutes(range.first.toLong()) to date.atStartOfDay().plusMinutes(range.last.toLong() + 1)
        }

        private fun <T : Comparable<T>> merged(ranges: List<Pair<T, T>>): List<Pair<T, T>> {
            val result = mutableListOf<Pair<T, T>>()
            for ((start, end) in ranges.filter { it.first < it.second }.sortedBy { it.first }) {
                val last = result.lastOrNull()
                if (last != null && start <= last.second) {
                    result[result.lastIndex] = last.first to maxOf(last.second, end)
                } else {
                    result += start to end
                }
            }
            return result
        }

        /** Open ranges less the closed ones, both in minutes of one day. */
        private fun minus(ranges: List<IntRange>, removed: List<IntRange>): List<IntRange> = ranges.flatMap { range ->
            removed.fold(listOf(range)) { pieces, cut ->
                pieces.flatMap { piece ->
                    if (cut.last < piece.first || cut.first > piece.last) {
                        listOf(piece)
                    } else {
                        listOfNotNull(
                            (piece.first until cut.first).takeIf { !it.isEmpty() },
                            (cut.last + 1..piece.last).takeIf { !it.isEmpty() }
                        )
                    }
                }
            }
        }
    }
}

private val DAY_SHORT = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

internal fun clock(time: LocalDateTime) = String.format(Locale.GERMANY, "%02d:%02d", time.hour, time.minute)

/** How soon before closing the place view warns "Schließt bald". */
internal const val CLOSING_SOON_MINUTES = 30L

/** The status line of the place view, e.g. "Geöffnet · bis 18:00" or "Geschlossen · öffnet morgen um 09:00". */
internal fun openStateText(state: OpenState, now: LocalDateTime): String = when (state) {
    is OpenState.Open -> when {
        state.until == null -> "Geöffnet"
        ChronoUnit.MINUTES.between(now, state.until) <= CLOSING_SOON_MINUTES -> "Schließt bald · um ${clock(state.until)}"
        else -> "Geöffnet · bis ${closingText(state.until, now)}"
    }
    is OpenState.Closed -> when (val opens = state.opens) {
        null -> "Geschlossen"
        else -> "Geschlossen · öffnet ${if (opens.toLocalDate() == now.toLocalDate()) {
            ""
        } else {
            dayWord(
                opens.toLocalDate(),
                now.toLocalDate()
            ) + " "
        }}um ${clock(opens)}"
    }
}

/**
 * The planning's line to its destination, short: "Geöffnet" with "bis 20:00", "Schließt bald" with "um 20:00", "Geschlossen" with
 * "· öffnet um 08:00" or "· öffnet morgen um 08:00". The first part carries the colour, open in `live`, closed or closing soon in
 * `warn`.
 */
internal fun openStateShort(state: OpenState, now: LocalDateTime): Pair<String, String?> = when (state) {
    is OpenState.Open -> when {
        state.until == null -> "Geöffnet" to null
        ChronoUnit.MINUTES.between(now, state.until) <= CLOSING_SOON_MINUTES -> "Schließt bald" to "um ${clock(state.until)}"
        else -> "Geöffnet" to "bis ${closingText(state.until, now)}"
    }
    // "öffnet", not "ab": "Geschlossen ab 06:00" would read as closing at six.
    is OpenState.Closed -> "Geschlossen" to state.opens?.let { opens ->
        "· öffnet ${if (opens.toLocalDate() == now.toLocalDate()) {
            ""
        } else {
            dayWord(
                opens.toLocalDate(),
                now.toLocalDate()
            ) + " "
        }}um ${clock(opens)}"
    }
}

/** Open or closed in the sense of the colour: closing soon counts as a warning like closed. */
internal fun OpenState.openWithoutWarning(now: LocalDateTime) = this is OpenState.Open &&
    (until == null || ChronoUnit.MINUTES.between(now, until) > CLOSING_SOON_MINUTES)

/** Closing until then counts as the same evening. */
private val NIGHT_END = LocalTime.of(6, 0)

/** "18:00", "02:00" past midnight for the evening's opening, else with the day: "morgen 18:00", "Mo 18:00". */
private fun closingText(until: LocalDateTime, now: LocalDateTime) = if (until.toLocalDate() == now.toLocalDate() ||
    (
        until.toLocalDate() == now.toLocalDate().plusDays(1) &&
            until.toLocalTime() <= NIGHT_END
        )
) {
    clock(until)
} else {
    "${dayWord(until.toLocalDate(), now.toLocalDate())} ${clock(until)}"
}

private fun dayWord(day: LocalDate, today: LocalDate) = when (day) {
    today.plusDays(1) -> "morgen"
    else -> DAY_SHORT[day.dayOfWeek.value - 1]
}

/**
 * The same note, short, for the planning's line to the destination, which then says it instead of the state now:
 * "Bei Ankunft 00:27 geschlossen · öffnet um 06:00" or "Schließt um 20:00, du bist um 19:50 da"; null where [arrivalNote] is.
 */
internal fun arrivalLine(hours: OpeningHours?, arrival: LocalDateTime): String? = when (val state = hours?.stateAt(arrival)) {
    is OpenState.Closed -> "Bei Ankunft ${clock(arrival)} geschlossen" + (
        state.opens?.let { opens ->
            " · öffnet ${if (opens.toLocalDate() == arrival.toLocalDate()) {
                ""
            } else {
                dayWord(
                    opens.toLocalDate(),
                    arrival.toLocalDate()
                ) + " "
            }}um ${clock(opens)}"
        } ?: ""
        )
    is OpenState.Open -> state.until?.takeIf { ChronoUnit.MINUTES.between(arrival, it) in 0..CLOSING_SOON_MINUTES }
        ?.let { "Schließt um ${clock(it)}, du bist um ${clock(arrival)} da" }
    null -> null
}

/**
 * A quiet note for the planning sheet when the destination is closed at [arrival], or closes soon after it; null otherwise
 * and for unknown hours. OSM hours can be out of date, so this never stops a route.
 */
internal fun arrivalNote(hours: OpeningHours?, arrival: LocalDateTime): String? = when (val state = hours?.stateAt(arrival)) {
    is OpenState.Closed -> "Bei Ankunft um ${clock(arrival)} laut OpenStreetMap geschlossen" +
        (state.opens?.let { opens -> if (opens.toLocalDate() == arrival.toLocalDate()) ", öffnet um ${clock(opens)}" else "" } ?: "") + "."
    is OpenState.Open -> state.until?.takeIf { ChronoUnit.MINUTES.between(arrival, it) in 0..CLOSING_SOON_MINUTES }
        ?.let { "Schließt laut OpenStreetMap um ${clock(it)}, kurz nach der Ankunft." }
    null -> null
}
