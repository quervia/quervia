package de.quervia.app.guidance

import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.stopsCount
import de.quervia.app.ui.SEP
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
     * A stage of a connection: [large] what counts now, [line] below it. With a [ride] the head shows its pill, and takes its line's
     * colour only [riding] in it; without a ride it shows [symbol]. [spoken] is what TalkBack says for [large] where it needs [line]
     * to make a sentence.
     */
    data class Stage(
        val large: String,
        val line: String,
        val ride: TransitLeg?,
        val symbol: StageSymbol?,
        val spoken: String?,
        val riding: Boolean = false
    ) : GuidanceTop

    /**
     * A break, on the ink banner with the warning sign until the rider decides: the [ride] as a pill, "fällt aus" when [cancelled],
     * else "schaffst du nicht", and below it which ride and when, or [why] it is out of reach.
     */
    data class Break(val ride: TransitLeg, val cancelled: Boolean, val why: String?) : GuidanceTop {
        val words get() = if (cancelled) "fällt aus" else "schaffst du nicht"
        val line get() = if (cancelled) "${lineOf(ride)}$SEP$short" else why ?: lineOf(ride)

        /** The line where room is short: "10:24 ab Köln Neumarkt". */
        val short get() = listOfNotNull(clock(ride.departure), ride.from?.name?.let { "ab $it" }).joinToString(" ")
    }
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
    /** A replacement or another connection found, to take with "nehmen" or choose among "Andere". */
    data class Offer(val offer: OfferView) : GuidanceMessage

    /** A break and nothing found to replace it: [failure] says so, with "Erneut suchen" and "Andere Wege". */
    data class Stranded(val failure: String) : GuidanceMessage

    /** The connection arrives [seconds] later than planned at the destination; "Andere Verbindungen" beside it. */
    data class Delay(val seconds: Long) : GuidanceMessage

    /**
     * A connection that no longer works, or the new search for the rest of the way: [headline] what went wrong, none for a break,
     * which stands in the head; [certain] for a ride gone or missed. [offerReplan] while
     * nothing was searched yet; then [searching], or a [failure] with its two ways on. What a search found is an [Offer].
     */
    data class Replan(val headline: String?, val certain: Boolean, val offerReplan: Boolean, val searching: Boolean, val failure: String?) :
        GuidanceMessage {
        /** Nothing found: a cross closes the message at its top right. */
        val closable get() = failure != null && !searching
    }
}

/**
 * A further connection found, shown below the offer in the offer's whole form: its first new [ride] with its [countdown] and,
 * within half an hour, whether the way there is enough ([tight]), [where] it leaves, what it [cost]s, what stays as planned
 * before it ([keep]), when to set off for a ride far off ([leaveBy]), and the button that takes it ([take]); [spoken] is what
 * TalkBack says for that button.
 */
internal data class ReplanChoice(
    val connection: TransitConnection,
    val ride: TransitLeg?,
    val countdown: String,
    val tight: Boolean?,
    val where: String?,
    val cost: String,
    val keep: String?,
    val leaveBy: String?,
    val take: String,
    val spoken: String
)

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
    /** [DONE] at the destination, else [FINISH]. */
    val finish: String,
    /** The arrival is that of an offer not taken yet: muted, and [remaining] names it ("mit Linie 3 · statt 10:54"). */
    val offered: Boolean = false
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
    val message = message(navigation, at)
    val offered = (message as? GuidanceMessage.Offer)?.let { offeredArrival(navigation) }
    return GuidanceView(
        head = top(navigation, at),
        then = progress?.takeIf { transit == null && !it.arrived }?.upcoming?.map { (step, after) ->
            ThenStep(step.turn, if (step.turn == Turn.ARRIVE) navigation.destination.orEmpty() else step.instruction(), after)
        }.orEmpty(),
        message = message,
        warnings = warnings(navigation, muted),
        notificationsOff = notificationsOff && !arrived,
        foot = offered?.let { offeredFoot(it, arrived) } ?: GuidanceFoot(
            arrival = if (message is GuidanceMessage.Stranded) null else arrival(navigation, at),
            remaining = remaining(navigation, at)?.let { (late, left) -> listOfNotNull(late, left).joinToString(SEP) },
            remainingShort = remaining(navigation, at)?.let { (late, left) -> late ?: left },
            replan = connection != null && !arrived,
            replanEnabled = navigation.replan?.searching != true,
            finish = if (arrived) DONE else FINISH
        ),
        notification = notification(navigation, at),
        chip = statusChip(navigation, now)
    )
}

private fun top(navigation: Navigation, at: Instant): GuidanceTop =
    breakHead(navigation) ?: stageTop(navigation, at) ?: streetTop(navigation.progress, navigation.destination)

private fun stageTop(navigation: Navigation, at: Instant): GuidanceTop.Stage? {
    val transit = navigation.transit ?: return null
    return transit.head(navigation.progress, at, navigation.destination, navigation.connection)?.let { head ->
        val symbol = when {
            head.ride != null -> null
            transit.arrived -> StageSymbol.ARRIVE
            (transit.stage as? TransitStage.Walk)?.cycling == true -> StageSymbol.BICYCLE
            else -> StageSymbol.WALK
        }
        GuidanceTop.Stage(head.large, head.line, head.ride, symbol, head.spoken, riding = transit.stage is TransitStage.Ride)
    }
}

private fun streetTop(progress: NavigationProgress?, destination: String?): GuidanceTop = when {
    progress == null -> GuidanceTop.Waiting
    progress.arrived -> GuidanceTop.Arrived(destination, progress.next.turn)
    else -> GuidanceTop.Step(distanceLabel(progress.metersToNext), progress.next.turn, progress.next.instruction())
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
            val late = connection?.let { transit.lateAtDestination(it) }?.let(::delayLabel)
            late to "noch $minutes${NBSP}Min."
        }
        else -> {
            val meters = distanceLabel(navigation.progress?.remainingMeters ?: navigation.route.meters)
            // By car the time left counts most, jams included; a bicycle's way is told by its length.
            val seconds = navigation.progress?.remainingSeconds ?: navigation.route.travelSeconds
            null to if (navigation.pace == Pace.CAR) "noch ${durationLabel(seconds)}$SEP$meters" else "noch $meters"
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
        is TransitStage.Walk -> stage.away?.let {
            "${distanceLabel(
                it
            )} · ${stage.goal()}"
        } ?: stage.progress?.takeIf { !it.arrived }?.let {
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
            "Jetzt aussteigen: ${stage.ride.to?.name ?: ""}".trim()
        } else if (stage.getOffNext) {
            "Nächste Haltestelle aussteigen: ${stage.ride.to?.name ?: ""}".trim()
        } else {
            "Noch ${stopsCount(stage.stopsLeft)} bis ${stage.ride.to?.name ?: "zum Ausstieg"}"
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
            is TransitStage.Walk -> stage.metersShown?.let(::distanceLabel)
            is TransitStage.Wait -> Duration.between(at, stage.departure).toMinutes().let { if (it < 1) "jetzt" else "$it Min." }
            is TransitStage.Ride -> if (stage.getOffNext) "Aussteigen" else stopsCount(stage.stopsLeft)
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

/** The word of the foot's first control while guiding, and once arrived. */
internal const val FINISH = "Beenden"
internal const val DONE = "Fertig"
