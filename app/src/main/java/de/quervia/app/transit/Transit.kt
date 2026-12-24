package de.quervia.app.transit

import de.quervia.app.data.DataStatus
import de.quervia.app.data.MapPoint
import de.quervia.app.data.PlanningException
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.guidance.NBSP
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.TransitProgress
import de.quervia.app.guidance.TransitStage
import de.quervia.app.guidance.durationMinutes
import de.quervia.app.guidance.spokenDuration
import de.quervia.app.planner.MapStop
import de.quervia.app.ui.SEP
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** Time zone of the Köln–Bonn data region; requests and displayed times both use it. */
internal val PlanningZone: ZoneId = ZoneId.of("Europe/Berlin")

/** The ways to travel. The app cannot be set to [WALK] yet: the switch has no field for it and no link names it. */
internal enum class TravelMode { BICYCLE, TRANSIT, CAR, WALK }

internal data class TransitStop(val name: String, val platform: String?, val id: String? = null)

/** A stop a ride passes on the way; [arrival] includes a live delay when [live]. */
internal data class PassedStop(val name: String?, val point: MapPoint, val arrival: Instant, val live: Boolean = false)

/** What identifies a ride when asking the own service for its live state during guidance. */
internal data class TripRef(val trip: String, val serviceDate: String, val from: String, val to: String)

/**
 * A rental bicycle on a cycling leg: the [system] such as "KVB Rad", the stations to pick it up at and leave it at (null where
 * it stands free or may be left anywhere), and an https [link] to it from the operator's feed. [returnTo] is "station" or
 * "same_station" where the bicycle must go back to a station even when the planner names none (nextbike Düsseldorf).
 */
internal data class Rental(
    val system: String?,
    val pickUp: String?,
    val dropOff: String?,
    val electric: Boolean = false,
    val link: String? = null,
    val returnTo: String? = null
) {
    /** How the bicycle is given back, as in "KVB Rad: an X ausleihen, <giveBack>". */
    val giveBack get() = dropOff?.let { "an $it zurückgeben" } ?: when (returnTo) {
        "same_station" -> "an der Ausleihstation zurückgeben"
        "station" -> "an einer Station zurückgeben"
        else -> "abstellen, wo es das System erlaubt"
    }
}

/** Live state of one ride; delays are null where there is no live data. */
internal data class TripStatus(val cancelled: Boolean, val departureDelay: Long?, val arrivalDelay: Long?)

internal data class TransitLeg(
    val mode: String,
    val line: String?,
    val lineName: String?,
    val tripName: String?,
    val headsign: String?,
    val from: TransitStop?,
    val to: TransitStop?,
    val departure: Instant,
    val arrival: Instant,
    val meters: Double,
    val points: List<MapPoint>,
    /** Seconds from MOTIS' live estimate; null where the trip has no live data. [departure] and [arrival] already include them. */
    val departureDelay: Long? = null,
    val arrivalDelay: Long? = null,
    val cancelled: Boolean = false,
    /** Turns of a walking or cycling leg; empty for rides. */
    val steps: List<RouteStep> = emptyList(),
    /** Stops a ride passes between [from] and [to]; empty for walking and cycling. */
    val stops: List<PassedStop> = emptyList(),
    val trip: String? = null,
    val serviceDate: String? = null,
    /** Set on a cycling leg with a rental bicycle; the own bicycle has none. */
    val rental: Rental? = null,
    /** The line's colour and the colour of text on it from the operator's timetable data, as 0xRRGGBB; null where it has none. */
    val color: Int? = null,
    val textColor: Int? = null,
    /** Of a train: LONG_DISTANCE, REGIONAL or SUBURBAN, as the own service tells them apart; null for other vehicles. */
    val service: String? = null
) {
    val tripRef get() = trip?.let { t -> serviceDate?.let { d -> from?.id?.let { f -> to?.id?.let { TripRef(t, d, f, it) } } } }
    val walking get() = mode == "WALK"
    val cycling get() = mode == "BICYCLE"
    val rented get() = cycling && rental != null

    /** On the street under the rider's own power, not in a vehicle: no line, no live data, guided turn by turn. */
    val onStreet get() = walking || cycling
    val live get() = departureDelay != null || arrivalDelay != null

    /** Short line name, else other real trip/route data, else only the vehicle type. Nothing is invented. */
    val lineLabel: String get() = line ?: tripName ?: lineName ?: modeLabel(mode)
}

/** [live]: the service had fresh live data when it planned; legs without delays then simply have none. */
internal data class TransitConnection(val departure: Instant, val arrival: Instant, val legs: List<TransitLeg>, val live: Boolean = false) {
    val rides get() = legs.filterNot { it.onStreet }
    val cancelled get() = legs.any { it.cancelled }
    val transfers get() = maxOf(0, rides.size - 1)
    val walkMeters get() = legs.filter { it.walking }.sumOf { it.meters }
    val walkSeconds get() = legs.filter { it.walking }.sumOf { ChronoUnit.SECONDS.between(it.departure, it.arrival) }
    val cycleMeters get() = legs.filter { it.cycling }.sumOf { it.meters }
    val cycleSeconds get() = legs.filter { it.cycling }.sumOf { ChronoUnit.SECONDS.between(it.departure, it.arrival) }

    /** With a rental bicycle on at least one leg; such a connection never takes the own bicycle along. */
    val rented get() = legs.any { it.rented }
    val seconds get() = ChronoUnit.SECONDS.between(departure, arrival)
    val points get() = legs.flatMap { it.points }
}

private const val SHOWN_RUNNING = 3

/** Up to three running connections; cancelled ones between them stay listed, so a cancellation never hides a running one. */
internal fun List<TransitConnection>.atMostThreeRunning(): List<TransitConnection> {
    var running = 0
    return filter { it.cancelled || ++running <= SHOWN_RUNNING }
}

internal enum class PageDirection { EARLIER, LATER }

private const val PAGE_GAP_SECONDS = 60L

/**
 * What "Früher" and "Später" ask for: later connections leave from a minute after the last shown departure; earlier ones
 * arrive by a minute before the first shown arrival (a search backwards), so each page reaches past everything shown.
 * The second value is the request's arriveBy.
 */
internal fun List<TransitConnection>.pageTime(direction: PageDirection): Pair<ZonedDateTime, Boolean>? {
    if (isEmpty()) return null
    return when (direction) {
        PageDirection.LATER -> maxOf { it.departure }.plusSeconds(PAGE_GAP_SECONDS).atZone(PlanningZone) to false
        PageDirection.EARLIER -> minOf { it.arrival }.minusSeconds(PAGE_GAP_SECONDS).atZone(PlanningZone) to true
    }
}

/** The same rides make the same connection, even when its live times moved between two requests; a walk is a walk. */
private val TransitConnection.identity: List<Any> get() =
    if (rides.isEmpty()) {
        listOf("walk")
    } else {
        rides.map { ride ->
            ride.trip?.let {
                listOf(it, ride.serviceDate)
            } ?: listOf(ride.lineLabel, ride.departure, ride.arrival)
        }
    }

/** Shown connections plus those of a further page that are not shown yet, in the order they leave. */
internal fun List<TransitConnection>.withPage(page: List<TransitConnection>): List<TransitConnection> {
    val known = mapTo(HashSet()) { it.identity }
    return (this + page.filter { known.add(it.identity) }).sortedWith(compareBy({ it.departure }, { it.arrival }))
}

/** Time between arriving with one ride and departing with the next, plus walking inside that window. */
internal data class Transfer(val at: TransitStop?, val seconds: Long, val walkSeconds: Long)

internal fun TransitConnection.transferAfter(ride: TransitLeg): Transfer? {
    val index = legs.indexOf(ride)
    if (index < 0) return null
    val next = (index + 1 until legs.size).firstOrNull { !legs[it].onStreet } ?: return null
    val walk = legs.subList(index + 1, next).sumOf { ChronoUnit.SECONDS.between(it.departure, it.arrival) }
    return Transfer(ride.to, ChronoUnit.SECONDS.between(ride.arrival, legs[next].departure), walk)
}

/**
 * The stops the map marks on a connection: each ride boarded and left, where it is not a transfer, and each transfer from the
 * end of one ride to the start of the next. Rides without a course on the map are left out. A stop is grey where its ride is
 * gone ([gone]) or left behind: every stop of a ride before leg [current], and where the ride at [current] was boarded once the
 * rider is [aboard].
 */
internal fun TransitConnection.mapStops(gone: Int? = null, current: Int = -1, aboard: Boolean = false): List<MapStop> {
    val drawn = legs.indices.filter { !legs[it].onStreet && legs[it].points.isNotEmpty() }
    fun left(index: Int) = legs[index].cancelled || (gone != null && index >= gone) || index < current
    fun boardedBehind(index: Int) = left(index) || (aboard && index == current)
    val stops = mutableListOf<MapStop>()
    drawn.forEachIndexed { i, index ->
        val ride = legs[index]
        val line = ride.lineColors()
        if (i == 0) stops += MapStop(ride.points.first(), line, ridden = boardedBehind(index))
        val nextIndex = drawn.getOrNull(i + 1)
        val next = nextIndex?.let { legs[it] }
        stops += if (next == null) {
            MapStop(ride.points.last(), line, ridden = left(index))
        } else {
            MapStop(
                ride.points.last(),
                line,
                transfer = MapStop(next.points.first(), next.lineColors(), ridden = boardedBehind(nextIndex)),
                ridden = left(index)
            )
        }
    }
    return stops
}

/**
 * Whether a transfer is tight: less than [TIGHT_TRANSFER_SECONDS] are left besides the walk, or the live times leave none.
 * The view of the trip then sets it apart in the transfer colours.
 */
internal fun Transfer.tight() = tightTransfer(seconds, walkSeconds)

/** Whether [seconds] to a departure leave less than [TIGHT_TRANSFER_SECONDS] besides [walkSeconds] of way there. */
internal fun tightTransfer(seconds: Long, walkSeconds: Long) = seconds - walkSeconds < TIGHT_TRANSFER_SECONDS

internal const val TIGHT_TRANSFER_SECONDS = 180L

/** Any transfer of the connection is tight, by the same rule as in the trip and the guidance. */
internal fun TransitConnection.tightTransfer() = rides.any { transferAfter(it)?.tight() == true }

/**
 * When to set off for a connection seen at [now]: "Los in 20 Min.", "Los jetzt" within the minute; none once it has left or
 * when it is more than an hour away, where its time says more than a count.
 */
internal fun leaveLabel(departure: Instant, now: Instant): String? {
    val seconds = ChronoUnit.SECONDS.between(now, departure)
    return when {
        seconds < 0 || seconds > LEAVE_AHEAD_SECONDS -> null
        seconds < SECONDS_PER_MINUTE -> "Los jetzt"
        else -> "Los in ${minutes(seconds)}"
    }
}

private const val LEAVE_AHEAD_SECONDS = 60L * 60

internal fun modeLabel(mode: String) = when (mode) {
    "WALK" -> "Fußweg"
    "BICYCLE" -> "Rad"
    "RAIL" -> "Zug"
    "SUBWAY" -> "U-Bahn"
    "TRAM" -> "Stadtbahn"
    "BUS", "COACH" -> "Bus"
    "FERRY" -> "Fähre"
    "FUNICULAR", "GONDOLA", "CABLE_CAR" -> "Seilbahn"
    else -> "ÖV"
}

private val Clock = DateTimeFormatter.ofPattern("HH:mm")

/** Local clock time; another day than the reference's is marked instead of silently looking like the same day. */
internal fun clock(time: Instant, reference: Instant? = null): String {
    val local = time.atZone(PlanningZone)
    val days = reference?.let { ChronoUnit.DAYS.between(it.atZone(PlanningZone).toLocalDate(), local.toLocalDate()) } ?: 0
    return Clock.format(local) + when {
        days > 0 -> " (+$days)"
        days < 0 -> " ($days)"
        else -> ""
    }
}

/** "10:20 – 10:54", both marked against the requested [day], else the arrival against the departure. */
internal fun TransitConnection.timesLabel(day: Instant?) = "${clock(departure, day)} – ${clock(arrival, day ?: departure)}"

private fun roundedMinutes(seconds: Long) = (seconds.toDouble() / SECONDS_PER_MINUTE).roundToInt()

internal fun minutes(seconds: Long) = durationMinutes(roundedMinutes(seconds))

internal fun spokenMinutes(seconds: Long) = spokenDuration(roundedMinutes(seconds))

/** "5 Min.", "2,3 km": a number with its unit, never broken apart. */
internal fun unbroken(amount: String) = amount.replace(' ', NBSP)

/**
 * Delay in words, "4 Min. später" or "1 Min. früher" for an early departure, never "+4 Min."; null when it rounds to on time.
 * The number never parts from "Min."; a narrow line may still break before "später".
 */
internal fun delayLabel(seconds: Long): String? {
    val rounded = roundedMinutes(seconds)
    return when {
        rounded > 0 -> "${durationMinutes(rounded, NBSP)} später"
        rounded < 0 -> "${durationMinutes(-rounded, NBSP)} früher"
        else -> null
    }
}

/** One line on the collapsed card: a cancellation first, else the largest live delay of its rides, or null without live data. */
internal fun TransitConnection.liveSummary(): String? {
    if (cancelled) {
        val gone = rides.filter { it.cancelled }
        return if (gone.size == rides.size) "Fällt aus" else "Fällt aus: ${gone.joinToString(", ") { it.lineLabel }}"
    }
    val delays = rides.flatMap { listOfNotNull(it.departureDelay, it.arrivalDelay) }
    if (delays.isEmpty()) return null
    val partly = if (rides.all { it.live }) "" else " (nicht für alle Fahrten)"
    val worst = delays.maxBy { abs(it) }
    return delayLabel(worst)?.let { "Live: bis $it$partly" } ?: "Live: pünktlich$partly"
}

/** What a stop or connection with live data and no delay says. */
internal const val ON_TIME = "pünktlich"

/** The right column of a connection row: "pünktlich" or the largest live delay such as "2 Min. später"; [late] marks a delay. */
internal data class Punctuality(val text: String, val late: Boolean)

/** Null without live data for any of its rides, and for a cancelled connection, which says so below its band instead. */
internal fun TransitConnection.punctuality(): Punctuality? {
    if (cancelled) return null
    val delays = rides.flatMap { listOfNotNull(it.departureDelay, it.arrivalDelay) }
    if (delays.isEmpty()) return null
    val worst = delayLabel(delays.maxBy { abs(it) })
    return Punctuality(worst ?: ON_TIME, late = worst != null)
}

/**
 * The first ride the live times leave too little time to reach: the ride before it arrives, plus the walk between them, after
 * it leaves. The same test as during guidance; with planned times it never holds.
 */
internal fun TransitConnection.endangeredConnection(): TransitLeg? {
    val rides = legs.indices.filter { !legs[it].onStreet }
    for ((a, b) in rides.zipWithNext()) {
        val walk = (a + 1 until b).sumOf { ChronoUnit.SECONDS.between(legs[it].departure, legs[it].arrival) }
        if (legs[a].arrival.plusSeconds(walk).isAfter(legs[b].departure)) return legs[b]
    }
    return null
}

internal const val BIKE_WAY = "mit dem Rad"
internal const val RENTAL_WAY = "mit Leihrad"

/** What follows the duration in a connection row: how it is travelled when that is not plain bus and train with a transfer. */
internal fun TransitConnection.wayNote(): String? = when {
    rented -> RENTAL_WAY
    legs.any { it.cycling } -> BIKE_WAY
    rides.isEmpty() -> "zu Fuß"
    rides.size == 1 -> "direkt"
    else -> null
}

/**
 * One piece of the line band: a ride or a cycled stretch as a pill ([leg] set), or the walking between them as dots ([leg]
 * null). [seconds] is what its width follows; a walk also takes the waiting around it, a wait at the same stop is left out.
 */
internal data class BandPiece(val leg: TransitLeg?, val seconds: Long)

internal fun TransitConnection.bandPieces(): List<BandPiece> {
    val pieces = mutableListOf<BandPiece>()
    var from = departure
    var walked = false
    for (leg in legs) {
        if (leg.walking) {
            walked = true
            continue
        }
        if (walked) pieces += BandPiece(null, maxOf(0, ChronoUnit.SECONDS.between(from, leg.departure)))
        pieces += BandPiece(leg, maxOf(0, ChronoUnit.SECONDS.between(leg.departure, leg.arrival)))
        from = leg.arrival
        walked = false
    }
    if (walked) pieces += BandPiece(null, maxOf(0, ChronoUnit.SECONDS.between(from, arrival)))
    return pieces
}

/**
 * Widths for the pieces of a band [total] wide: each in proportion to its [seconds], but never below its [minimums] (a pill
 * as wide as its line number). Pieces held at their minimum leave the rest to the others. The widths add up to [total] exactly;
 * when even the minimums do not fit, they are returned as they are.
 */
internal fun bandWidths(seconds: List<Long>, minimums: List<Int>, total: Int): List<Int> {
    require(seconds.size == minimums.size)
    if (seconds.isEmpty()) return emptyList()
    if (minimums.sum() >= total) return minimums
    val held = BooleanArray(seconds.size)
    while (true) {
        val free = total - minimums.filterIndexed { i, _ -> held[i] }.sum()
        val open = seconds.indices.filter { !held[it] }
        val weight = open.sumOf { seconds[it].coerceAtLeast(0) }
        val share = { i: Int -> if (weight == 0L) free.toDouble() / open.size else free.toDouble() * seconds[i].coerceAtLeast(0) / weight }
        val tooNarrow = open.filter { share(it) < minimums[it] }
        if (tooNarrow.isNotEmpty()) {
            tooNarrow.forEach { held[it] = true }
            continue
        }
        // Rounded down, the pixels left over go to the pieces that lost the most in rounding.
        val widths = IntArray(seconds.size) { if (held[it]) minimums[it] else share(it).toInt() }
        val rest = total - widths.sum()
        open.sortedByDescending { share(it) - widths[it] }.take(rest).forEach { widths[it]++ }
        return widths.toList()
    }
}

/** Which piece of [TransitConnection.bandPieces] each leg is drawn in: walks share the piece up to the next ride. */
internal fun TransitConnection.bandPieceOfLegs(): List<Int> {
    var piece = 0
    var walked = false
    return legs.map { leg ->
        if (leg.walking) {
            walked = true
            piece
        } else {
            if (walked) piece++
            walked = false
            piece++
        }
    }
}

/** Where the rider is on the line band: in piece [piece] of [TransitConnection.bandPieces], [fraction] of its width along. */
internal data class BandSpot(val piece: Int, val fraction: Float)

/**
 * The rider's place on the connection's line band during guidance. On foot by the share of the walk done, as the walk's
 * piece also holds the wait before the ride; at the stop at the start of the ride's pill; in the vehicle by the clock between its
 * live departure and arrival, but never before the stop last passed nor beyond the next one, so it moves with the stops counted.
 */
internal fun TransitConnection.bandSpot(progress: TransitProgress, now: Instant): BandSpot? {
    val pieces = bandPieces()
    if (pieces.isEmpty()) return null
    val pieceOf = bandPieceOfLegs()
    fun share(from: Instant, to: Instant, at: Instant): Double {
        val whole = ChronoUnit.MILLIS.between(from, to)
        return if (whole <= 0) 1.0 else (ChronoUnit.MILLIS.between(from, at).toDouble() / whole).coerceIn(0.0, 1.0)
    }
    return when (val stage = progress.stage) {
        TransitStage.Arrived -> BandSpot(pieces.lastIndex, 1f)
        is TransitStage.Wait -> BandSpot(pieceOf[stage.leg], 0f)
        is TransitStage.Walk -> {
            val leg = legs[stage.leg]
            val walked = stage.progress?.let { walk ->
                if (walk.arrived) {
                    1.0
                } else if (leg.meters > 0) {
                    (1 - walk.remainingMeters / leg.meters).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
            } ?: 0.0
            val piece = pieceOf[stage.leg]
            if (!leg.walking) return BandSpot(piece, walked.toFloat())
            // The walk's piece runs from the arrival of the ride before (or the start) to the departure of the ride after (or the end).
            val start = legs.subList(0, stage.leg).lastOrNull { !it.walking }?.arrival ?: departure
            val end = legs.subList(stage.leg + 1, legs.size).firstOrNull { !it.walking }?.departure ?: arrival
            val at = leg.departure.plusMillis((ChronoUnit.MILLIS.between(leg.departure, leg.arrival) * walked).toLong())
            BandSpot(piece, share(start, end, at).toFloat())
        }
        is TransitStage.Ride -> {
            val times = progress.times.getOrNull(stage.leg)
            val sections = stage.ride.stops.size + 1
            val passed = (sections - stage.stopsLeft).coerceIn(0, sections - 1)
            val clock = share(times?.departure ?: stage.ride.departure, times?.arrival ?: stage.ride.arrival, now)
            BandSpot(pieceOf[stage.leg], clock.coerceIn(passed.toDouble() / sections, (passed + 1).toDouble() / sections).toFloat())
        }
    }
}

/** Stop with its platform, unless the feed already put the platform into the stop name. */
internal fun TransitStop.label(mode: String): String {
    val platform = platform ?: return name
    if (name.contains("($platform)") || name.contains("Gleis $platform") || name.contains("Steig $platform")) return name
    return "$name$SEP${platformWord(mode)} $platform"
}

/** What a platform is called where [mode] leaves: "Steig" for a bus or coach, "Gleis" for the rest. */
internal fun platformWord(mode: String) = if (mode == "BUS" || mode == "COACH") "Steig" else "Gleis"

internal fun departureNow(): ZonedDateTime = ZonedDateTime.now(PlanningZone)

/** The user's time choice for transit; planned times are already resolved to one instant in [PlanningZone]. */
internal sealed interface TransitTime {
    data object Now : TransitTime
    data class DepartAt(val at: ZonedDateTime) : TransitTime
    data class ArriveBy(val at: ZonedDateTime) : TransitTime
}

internal enum class TimeKind(val label: String, val tag: String) {
    NOW("Jetzt", "timeNow"),
    DEPART("Abfahrt", "timeDepart"),
    ARRIVE("Ankunft bis", "timeArrive")
}

internal val TransitTime.kind get() = when (this) {
    TransitTime.Now -> TimeKind.NOW
    is TransitTime.DepartAt -> TimeKind.DEPART
    is TransitTime.ArriveBy -> TimeKind.ARRIVE
}

internal val TransitTime.planned: ZonedDateTime? get() = when (this) {
    TransitTime.Now -> null
    is TransitTime.DepartAt -> at
    is TransitTime.ArriveBy -> at
}

private val Weekdays = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")
private val Day = DateTimeFormatter.ofPattern("dd.MM.")

/** Locale-independent short German date such as "Mi 18.11."; the year only where asked for. */
internal fun dayLabel(date: LocalDate, year: Boolean = false): String {
    val day = "${Weekdays[date.dayOfWeek.value - 1]} ${Day.format(date)}"
    return if (year) day + date.year else day
}

/** The time choice in full, as read out and as the time dialog names it: mode, date and time. */
internal fun TransitTime.description(): String = when (this) {
    TransitTime.Now -> "Abfahrt jetzt"
    is TransitTime.DepartAt -> "Abfahrt ${dayLabel(at.toLocalDate())} ${Clock.format(at)}"
    is TransitTime.ArriveBy -> "Ankunft bis ${dayLabel(at.toLocalDate())} ${Clock.format(at)}"
}

/**
 * The short label on the button above the connections: "Ab jetzt", "Ab 16:40", "An 18:00"; tomorrow is "morgen", any other day
 * than [today] is named with its date. Kept short so "Früher" still fits beside it.
 */
internal fun TransitTime.label(today: LocalDate): String {
    fun moment(at: ZonedDateTime) = when (at.toLocalDate()) {
        today -> Clock.format(at)
        today.plusDays(1) -> "morgen ${Clock.format(at)}"
        else -> "${dayLabel(at.toLocalDate())} ${Clock.format(at)}"
    }
    return when (this) {
        TransitTime.Now -> "Ab jetzt"
        is TransitTime.DepartAt -> "Ab ${moment(at)}"
        is TransitTime.ArriveBy -> "An ${moment(at)}"
    }
}

/**
 * Resolves a chosen local date/time in [PlanningZone]. A time skipped by the switch to summer time, or repeated by the
 * switch to winter time, is refused with an explanation instead of being shifted or guessed.
 */
internal fun planningTime(local: LocalDateTime): ZonedDateTime {
    val wall = local.truncatedTo(ChronoUnit.MINUTES)
    val rules = PlanningZone.rules
    if (rules.getValidOffsets(wall).size == 1) return ZonedDateTime.ofStrict(wall, rules.getOffset(wall), PlanningZone)
    val transition = rules.getTransition(wall)
    // Gap: 02:00 (before) jumps to 03:00 (after). Overlap: 03:00 (before) falls back to 02:00 (after).
    val from = if (transition.isGap) transition.dateTimeBefore else transition.dateTimeAfter
    val until = (if (transition.isGap) transition.dateTimeAfter else transition.dateTimeBefore).minusMinutes(1)
    val window = "${Clock.format(from)} bis ${Clock.format(until)}"
    val day = dayLabel(wall.toLocalDate(), year = true)
    throw PlanningException(
        if (transition.isGap) {
            "Am $day gibt es $window Uhr wegen der Umstellung auf Sommerzeit nicht. Bitte eine andere Uhrzeit wählen."
        } else {
            "Am $day gibt es $window Uhr wegen der Umstellung auf Winterzeit zweimal. " +
                "Bitte eine Uhrzeit davor oder danach wählen, damit die Anfrage eindeutig ist."
        }
    )
}

/**
 * Local date/time sent to the own gateway, which converts it for MOTIS with fold=0 (backend/motis.py, motis_time):
 * inside the autumn overlap it assumes the earlier (summer time) offset.
 * Planned times never fall into a gap or overlap ([planningTime] refuses them), but "now" can lie in the repeated
 * winter-time hour, which cannot be written as an unambiguous local time. Then a departure is sent as the end of the
 * overlap (never earlier than asked, so no connection that is already gone), and an arrival keeps its clock time,
 * which the gateway reads one hour earlier (never later than asked).
 */
internal fun requestLocalTime(time: ZonedDateTime, arriveBy: Boolean): LocalDateTime {
    val local = time.withZoneSameInstant(PlanningZone)
    val wall = local.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)
    val offsets = PlanningZone.rules.getValidOffsets(wall)
    if (offsets.size < 2 || local.offset == offsets[0] || arriveBy) return wall
    return PlanningZone.rules.getTransition(wall).dateTimeBefore
}

internal data class TimetableNotice(val text: String, val warning: Boolean)

/** What the loaded timetable covers, relative to today; an expired or not yet valid timetable is said plainly. */
internal fun timetableNotice(status: DataStatus?, today: LocalDate): TimetableNotice? {
    val first = status?.firstDay
    val last = status?.lastDay
    if (first == null || last == null) return null
    return when {
        last.isBefore(
            today
        ) -> TimetableNotice(
            "Der Fahrplan ist am ${dayLabel(
                last,
                year = true
            )} abgelaufen. Verbindungen gibt es wieder, sobald der neue Fahrplan vorliegt.",
            true
        )
        first.isAfter(today) -> TimetableNotice("Der Fahrplan gilt erst ab ${dayLabel(first, year = true)}.", true)
        else -> TimetableNotice("Fahrplan: ${dayLabel(first, year = true)} bis ${dayLabel(last, year = true)}", false)
    }
}

/** A suggestion saves at least this much, so it never reads "0 Min. schneller". */
private const val SUGGEST_FROM_SECONDS = 60

internal fun List<TransitConnection>.quickestBikeAndRide(): TransitConnection? = filter { c ->
    !c.cancelled && c.rides.isNotEmpty() && c.legs.any { it.cycling } && !c.rented
}.minByOrNull { it.seconds }

/**
 * Of connections planned with rental bicycles, the quickest that really rides one; those MOTIS found quicker on foot are no offer.
 * The whole way by rental bicycle is one of them: the service leaves out what takes as long as that with a ride added.
 */
internal fun List<TransitConnection>.quickestRental(): TransitConnection? = filter { c -> !c.cancelled && c.rented }
    .minByOrNull { it.seconds }

/** [bikeAndRide] when it takes at least a minute less than every running connection in [shown], else null. */
internal fun fasterBikeAndRide(shown: List<TransitConnection>, bikeAndRide: TransitConnection?): TransitConnection? {
    val quickest = shown.filterNot { it.cancelled }.minOfOrNull { it.seconds } ?: return null
    return bikeAndRide?.takeIf { !it.cancelled && it.seconds <= quickest - SUGGEST_FROM_SECONDS }
}
