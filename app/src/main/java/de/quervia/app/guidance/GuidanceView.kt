package de.quervia.app.guidance

import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayLabel
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * What the guidance says now, in one place for the phone, its notification and Android Auto: they only draw it. Made from
 * the [Navigation], whether the announcements are muted, whether notifications are off, and one clock.
 */
internal data class GuidanceView(
    val head: GuidanceTop,
    /** On a street route the manoeuvres after the next one, however far, the destination last. */
    val then: List<ThenStep>,
    /** What went wrong with the connection and the new search, or that it arrives later; upright a row, across fixed below the head. */
    val message: GuidanceMessage?,
    /** What keeps the guidance from working as it should: replanning the route, no position, no voice. */
    val warnings: List<String>,
    /** Notifications are off: the guidance still runs with the screen off, but does not show in the status bar. */
    val notificationsOff: Boolean,
    val foot: GuidanceFoot,
    /** The running notification's title and text, readable on the lock screen. */
    val notification: Pair<String, String>,
    /** The short text of the status bar chip of a Live Update (Android 16). */
    val chip: String?
)

/** The head fixed at the top: one of these, each drawn in its own way. */
internal sealed interface GuidanceTop {
    /** No position yet. */
    data object Waiting : GuidanceTop

    /** At the destination of a street route; [turn] the step shown last, mostly the arrival's. */
    data class Arrived(val destination: String?, val turn: Turn) : GuidanceTop

    /** The next manoeuvre of a street route, or of the walk to a stop: [distance] large, [instruction] below. */
    data class Step(val distance: String, val turn: Turn, val instruction: String) : GuidanceTop

    /**
     * A stage of a connection: [large] what counts now, [line] below it. With a [ride] the head takes its line's colour and pill,
     * without it shows [symbol]. [spoken] is what TalkBack says for [large] where it needs [line] to make a sentence.
     */
    data class Stage(val large: String, val line: String, val ride: TransitLeg?, val symbol: StageSymbol?, val spoken: String?) :
        GuidanceTop
}

/** The symbol before a stage without a vehicle: on foot, by bicycle, or arrived. */
internal enum class StageSymbol { WALK, BICYCLE, ARRIVE }

/** A manoeuvre after the next one: [instruction] is the destination's name for the arrival. */
internal data class ThenStep(val turn: Turn, val instruction: String, val afterMeters: Double) {
    val after get() = "in ${distanceLabel(afterMeters)}"

    /** "halb rechts auf Heumarkt" after "Dann ↗ in 560 m"; the arrival "am Ziel: ‹Ort›". */
    val text get() = if (turn == Turn.ARRIVE) {
        listOfNotNull("am Ziel", instruction.ifEmpty { null }).joinToString(": ")
    } else {
        instruction.replaceFirstChar { it.lowercase() }
    }
}

internal sealed interface GuidanceMessage {
    /** The connection arrives [seconds] later than planned at the destination; "Neu berechnen" beside it. */
    data class Delay(val seconds: Long) : GuidanceMessage

    /**
     * A connection that no longer works, or the new search for the rest of the way: [headline] what went wrong or what was
     * found, [certain] for a ride gone or missed, the heaviest message, [alarm] in the colour of a warning. [offerReplan]
     * while nothing was searched yet; then [searching], a [failure] with its two ways on, or the [options] found.
     */
    data class Replan(
        val headline: String?,
        val certain: Boolean,
        val alarm: Boolean,
        val offerReplan: Boolean,
        val searching: Boolean,
        val failure: String?,
        val options: List<ReplanChoice>,
        /** "Andere Verbindungen:" above the options, once one was taken by itself. */
        val othersLabel: Boolean,
        /** The way to close the message below the options: "Alte behalten" or "Schließen"; null while searching or failed. */
        val dismiss: String?
    ) : GuidanceMessage {
        /** Nothing found: a cross closes the message at its top right. */
        val closable get() = failure != null && !searching
    }
}

/** A connection the search found: its first ride, its arrival compared with the one followed now, and what is read out. */
internal data class ReplanChoice(val connection: TransitConnection, val ride: String, val detail: String, val spoken: String)

/**
 * The bar fixed at the bottom: the time of arrival, or none while a ride is gone for sure, what remains, and which
 * buttons it offers.
 */
internal data class GuidanceFoot(
    /** Null: "Ankunft offen", until a new connection is taken. */
    val arrival: ZonedDateTime?,
    /** What remains, with a delay at the destination first: "10 Min. später · noch 44 Min.". */
    val remaining: String?,
    /** The same where room is short: the delay alone, else what remains. */
    val remainingShort: String?,
    /** "Andere Verbindungen" in the steps of a connection on its way. */
    val replan: Boolean,
    val replanEnabled: Boolean,
    /** "Fertig" at the destination, else "Beenden". */
    val finish: String
) {
    val arrivalText get() = arrival?.let { String.format(Locale.GERMANY, "%02d:%02d", it.hour, it.minute) }
    val arrivalSpoken get() = arrival?.let { "Ankunft ca. ${it.hour}:${"%02d".format(it.minute)}" } ?: "Ankunft offen"
}

/**
 * The view of [navigation] at [now], the one clock of the guidance. On a connection the stage's own time counts, so minutes
 * to a departure agree with the stage shown.
 */
internal fun guidanceView(navigation: Navigation, muted: Boolean, notificationsOff: Boolean, now: Instant): GuidanceView {
    val transit = navigation.transit
    val connection = navigation.connection
    val progress = navigation.progress
    val at = transit?.at ?: now
    val arrived = navigation.arrived
    return GuidanceView(
        head = top(navigation, at),
        then = progress?.takeIf { transit == null && !it.arrived }?.upcoming?.map { (step, after) ->
            ThenStep(step.turn, if (step.turn == Turn.ARRIVE) navigation.destination.orEmpty() else step.instruction(), after)
        }.orEmpty(),
        message = message(navigation),
        warnings = warnings(navigation, muted),
        notificationsOff = notificationsOff && !arrived,
        foot = GuidanceFoot(
            arrival = arrival(navigation, at),
            remaining = remaining(navigation, at)?.let { (late, left) -> listOfNotNull(late, left).joinToString(" · ") },
            remainingShort = remaining(navigation, at)?.let { (late, left) -> late ?: left },
            replan = connection != null && !arrived,
            replanEnabled = navigation.replan?.searching != true,
            finish = if (arrived) "Fertig" else "Beenden"
        ),
        notification = notification(navigation, at),
        chip = statusChip(navigation, now)
    )
}

private fun top(navigation: Navigation, at: Instant): GuidanceTop {
    val progress = navigation.progress
    val transit = navigation.transit
    transit?.head(progress, at, navigation.destination, navigation.connection)?.let { head ->
        val symbol = when {
            head.ride != null -> null
            transit.arrived -> StageSymbol.ARRIVE
            (transit.stage as? TransitStage.Walk)?.cycling == true -> StageSymbol.BICYCLE
            else -> StageSymbol.WALK
        }
        return GuidanceTop.Stage(head.large, head.line, head.ride, symbol, head.spoken)
    }
    return when {
        progress == null -> GuidanceTop.Waiting
        progress.arrived -> GuidanceTop.Arrived(navigation.destination, progress.next.turn)
        else -> GuidanceTop.Step(distanceLabel(progress.metersToNext), progress.next.turn, progress.next.instruction())
    }
}

private fun message(navigation: Navigation): GuidanceMessage? {
    if (navigation.arrived) return null
    val transit = navigation.transit
    val search = navigation.replan
    val problem = transit?.problem
    if (problem == null && search == null) {
        return navigation.connection?.let { transit?.lateAtDestination(it) }?.let(GuidanceMessage::Delay)
    }
    val arrival = transit?.arrival
    val headline = when {
        search?.switched == true -> "${search.reason.orEmpty()} Neue Verbindung, an ${arrival?.let { clock(it) } ?: ""}.".trim()
        search?.manual == true -> search.from?.let { from -> "Neue Verbindungen ab ${from.stop?.name ?: "hier"}" } ?: "Neue Verbindungen"
        else -> search?.reason ?: problem?.text
    }
    val settled = search != null && !search.searching && search.failure == null
    return GuidanceMessage.Replan(
        headline = headline,
        certain = problem?.certain == true && search?.switched != true && search?.manual != true,
        alarm = search?.manual != true,
        offerReplan = search == null,
        searching = search?.searching == true,
        failure = search?.failure?.takeIf { !search.searching },
        options = if (settled) search!!.options.map { choice(it, arrival) } else emptyList(),
        othersLabel = settled && search!!.switched && search.options.isNotEmpty(),
        dismiss = if (settled) (if (search!!.switched || search.manual) "Schließen" else "Alte behalten") else null
    )
}

private fun choice(option: TransitConnection, followed: Instant?): ReplanChoice {
    val later = followed?.let { Duration.between(it, option.arrival).seconds }
    val compared = later?.let { delayLabel(it)?.let { label -> " ($label)" } ?: " (gleich)" }.orEmpty()
    val ride = option.firstRideText() ?: "Zu Fuß"
    return ReplanChoice(
        option,
        ride,
        "an ${clock(option.arrival)}$compared${if (option.transfers > 0) " · ${option.transfers}× umsteigen" else ""}",
        "Übernehmen: $ride, Ankunft ${clock(option.arrival)}"
    )
}

/**
 * What remains below the time of arrival: the delay at the destination ("10 Min. später") and how long or far it is still
 * ("noch 34 Min." on a connection, "noch 30 km" by bicycle or car); none with a ride gone for sure.
 */
private fun remaining(navigation: Navigation, at: Instant): Pair<String?, String>? {
    val transit = navigation.transit
    val connection = navigation.connection
    return when {
        transit?.goneRide() != null -> null
        navigation.arrived -> null to "angekommen"
        transit != null -> {
            val minutes = ceil(maxOf(0L, Duration.between(at, transit.arrival).seconds).toDouble() / SECONDS_PER_MINUTE).toInt()
            val late = connection?.let { transit.lateAtDestination(it) }?.let { laterText(it) }
            late to "noch $minutes Min."
        }
        else -> {
            val meters = distanceLabel(navigation.progress?.remainingMeters ?: navigation.route.meters)
            // By car the time left counts most, jams included; a bicycle's way is told by its length.
            val seconds = navigation.progress?.remainingSeconds ?: navigation.route.travelSeconds
            null to if (navigation.pace == Pace.CAR) "noch ${durationLabel(seconds)} · $meters" else "noch $meters"
        }
    }
}

/** When the guidance gets there: the connection's arrival, else the rest of the route from [at]; none with a ride gone for sure. */
private fun arrival(navigation: Navigation, at: Instant): ZonedDateTime? {
    val transit = navigation.transit
    if (transit != null) return if (transit.goneRide() != null) null else transit.arrival.atZone(PlanningZone)
    val seconds = navigation.progress?.remainingSeconds ?: navigation.route.travelSeconds
    return at.plusSeconds(seconds.roundToInt().toLong()).atZone(PlanningZone)
}

private fun notification(navigation: Navigation, at: Instant): Pair<String, String> {
    navigation.routeNotice?.let { return it to (navigation.destination?.let { "Ziel: $it" } ?: "Navigation läuft") }
    navigation.transit?.let { return transitNotification(it, navigation.destination, at) }
    val progress = navigation.progress ?: return "Navigation läuft" to "Warte auf Standort …"
    if (progress.arrived) return "Ziel erreicht" to (navigation.destination ?: "Navigation beendet")
    val arrival = arrival(navigation, at)!!
    val to = navigation.destination?.let { " bis $it" }.orEmpty()
    return "${distanceLabel(progress.metersToNext)} · ${progress.next.instruction()}" to
        String.format(
            Locale.GERMANY,
            "Ankunft ca. %02d:%02d · %s%s",
            arrival.hour,
            arrival.minute,
            distanceLabel(progress.remainingMeters),
            to
        )
}

private fun transitNotification(transit: TransitProgress, destination: String?, at: Instant): Pair<String, String> {
    val ending = "Ankunft ca. ${clock(transit.arrival)}${destination?.let { " · $it" }.orEmpty()}"
    transit.problem?.let { return it.text to ending }
    val title = when (val stage = transit.stage) {
        is TransitStage.Walk -> stage.progress?.takeIf { !it.arrived }?.let {
            "${distanceLabel(
                it.metersToNext
            )} · ${it.next.instruction()}"
        }
            ?: stage.goal()
        // As in the head on the phone: "in 4 Min.", "jetzt" in the last minute.
        is TransitStage.Wait -> "${lineOf(
            stage.ride
        )} um ${clock(stage.departure)}${stage.ride.from?.platform?.let { " · Gleis $it" }.orEmpty()} · " +
            untilDeparture(at, stage.departure).replace(NBSP, ' ')
        is TransitStage.Ride -> if (stage.exitSoon) {
            "Gleich aussteigen: ${stage.ride.to?.name ?: ""}".trim()
        } else if (stage.getOffNext) {
            "Nächste Haltestelle aussteigen: ${stage.ride.to?.name ?: ""}".trim()
        } else {
            "Noch ${stage.stopsLeft} Halte bis ${stage.ride.to?.name ?: "zum Ausstieg"}"
        }
        TransitStage.Arrived -> "Ziel erreicht"
    }
    return title to ending
}

/**
 * The chip in the status bar: a few characters, so the minutes to a departure without "in" ("4 Min."), and nothing while the
 * route is replanned, the position missing, or the connection has a problem.
 */
internal fun statusChip(navigation: Navigation, now: Instant): String? {
    val transit = navigation.transit
    val at = transit?.at ?: now
    if (navigation.connection != null && transit != null) {
        if (transit.problem != null) return null
        return when (val stage = transit.stage) {
            is TransitStage.Walk -> stage.progress?.takeIf { !it.arrived }?.let { distanceLabel(it.metersToNext) }
            is TransitStage.Wait -> Duration.between(at, stage.departure).toMinutes().let { if (it < 1) "jetzt" else "$it Min." }
            is TransitStage.Ride -> if (stage.getOffNext) "Aussteigen" else "${stage.stopsLeft} Halte"
            TransitStage.Arrived -> "Ziel"
        }
    }
    val progress = navigation.progress
    return when {
        navigation.routeNotice != null || progress == null -> null
        progress.arrived -> "Ziel"
        else -> distanceLabel(progress.metersToNext)
    }
}

/**
 * Notes above everything else: a new route, the guidance's own notice, a jam and a closure, roadworks or accident coming up by car
 * (a closure ahead before roadworks already reached), and why it is silent.
 */
private fun warnings(navigation: Navigation, muted: Boolean): List<String> {
    val progress = navigation.progress
    val driving = progress != null && navigation.transit == null && !progress.arrived
    val jam = progress?.jam?.takeIf { driving && it.meters <= TRAFFIC_SHOWN_WITHIN }
    val incident = progress?.let(::shownIncident)?.takeIf { driving }
    return listOfNotNull(
        navigation.routeNotice,
        navigation.notice,
        jam?.let(::jamLabel),
        incident?.let(::incidentLabel),
        navigation.speechProblem.takeIf { !muted }
    )
}
