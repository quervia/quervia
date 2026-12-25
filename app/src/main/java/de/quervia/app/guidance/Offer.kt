package de.quervia.app.guidance

import de.quervia.app.data.MapPoint
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.transit.ON_TIME
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayWords
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/**
 * A replacement offered after a break, or another connection found, as the guidance shows it until the rider takes it.
 * [label] heads it ("Stattdessen"); [ride] is its first new ride and [countdown] when it leaves ("in 10 Min.", beyond
 * half an hour "um 11:38", then without [tight]); [place] and [cost] the facts below; [then] further new rides; [keep] what stays
 * as planned before it; [leaveBy] when to set off for a ride that leaves late; [take] the label of the button that takes it.
 */
internal data class OfferView(
    val label: String,
    val ride: TransitLeg?,
    val countdown: String?,
    val tight: Boolean?,
    val place: OfferPlace?,
    val cost: String,
    val then: List<TransitLeg>,
    val keep: String?,
    val leaveBy: String?,
    val take: String,
    /** The other connections found, behind "Andere". */
    val others: List<ReplanChoice>,
    /** Only an offer: the old trip still runs and "Alte behalten" keeps it. */
    val keepOld: Boolean,
    /** Where the offered ride leaves, for the chip at the edge of the map while that stop is out of view. */
    val chip: EdgeChipView? = null
) {
    val where: String? get() = place?.text

    /** Tells this offer from a new one: the trip of its ride, or what taking it says where the ride has no trip. */
    val key: String get() = ride?.trip ?: take

    /** [take] without "Linie" where the button is short of room: "18 nehmen"; the verb stays, it is what the button does. */
    val takeShort: String get() = "${ride?.lineLabel ?: WALK} $TAKE"

    /** The last line shown with [keep], the [cost] and [leaveBy] where they still stand: where "Alte behalten" goes across. */
    fun lastLine(keep: String?, cost: Boolean, leaveBy: Boolean = this.leaveBy != null) = when {
        leaveBy -> OfferLine.LeaveBy
        keep != null -> OfferLine.Keep
        cost -> OfferLine.Cost
        else -> OfferLine.Where
    }
}

/**
 * Where the offered ride [leaves] ("10:30 ab Neumarkt, Gleis 1"), how it [runs] unless on time ("5 Min. später", "ohne Live-Daten"),
 * and the [walk] there.
 */
internal data class OfferPlace(val leaves: String?, val runs: String?, val walk: String?) {
    val text: String? get() = joined(leaves, runs, walk)

    /**
     * What stands in any case once the column gave way as [giveWay] says, and what is joined on only where the line has room for it;
     * a [button] at the line's end has that room itself.
     */
    fun parts(giveWay: OfferGiveWay, button: Boolean): Pair<String?, String?> = when {
        leaves == null -> text to null
        giveWay.stateMayGo -> leaves to joined(runs, walk).takeIf { !button }
        giveWay.walkMayGo -> joined(leaves, runs) to walk
        else -> text to null
    }

    private fun joined(vararg parts: String?) = listOfNotNull(*parts).joinToString(SEP).ifEmpty { null }
}

/**
 * The chip at the map's edge: the offered [ride], "ab ‹Haltestelle›" ([stop]) at [at], and how to get there ([how]); none where
 * the way there is with the same line, which the pill already names.
 */
internal data class EdgeChipView(val ride: TransitLeg, val at: MapPoint, val stop: String, val how: String?)

/** What the offer is compared with: the trip it replaces, when it arrived, and when its broken ride would have left. */
internal data class OfferBase(val trips: Set<String>, val arrival: Instant?, val departure: Instant?)

/** The first ride of the connection that is not one of [trips]: where the replacement starts to differ. */
internal fun TransitConnection.firstNewRide(trips: Set<String>): Int? =
    legs.indices.firstOrNull { !legs[it].onStreet && legs[it].trip.let { trip -> trip == null || trip !in trips } }

/** A line as the button names it: "Linie 3" for a bare number, else its name ("RE5"). */
internal fun takeName(leg: TransitLeg) = leg.lineLabel.let { if (it.all(Char::isDigit)) "Linie $it" else it }

/** An arrival at the compared one's minute, in [compareText]'s words; never "gleich" alone, which the guidance says for "soon". */
internal const val SAME = "gleiche Ankunft"

/** A comparison in words: "11 Min. später", "1 Std. später", "5 Min. früher", "gleiche Ankunft". */
internal fun compareText(seconds: Long): String {
    val minutes = (seconds.toDouble() / SECONDS_PER_MINUTE).roundToLong()
    val amount = durationMinutes(Math.abs(minutes).toInt(), NBSP)
    return when {
        minutes > 0 -> "$amount später"
        minutes < 0 -> "$amount früher"
        else -> SAME
    }
}

/**
 * Where the rider stands when the offer is made: the time [now], and [walkLeft], the seconds of the walk to the offered ride as
 * the rider's way on foot knows them, where that walk is under way;
 * [riding] the trip the rider sits in: an offer that goes on with it names the ride to catch, not the one the rider is in;
 * [liveArrivals] the arrival of each trip as the live times know it, which the offered connection may still hold as planned.
 */
internal class OfferRider(
    val now: Instant,
    val walkLeft: Long? = null,
    val riding: String? = null,
    val liveArrivals: Map<String, Instant> = emptyMap()
)

/** The parts of a connection an offer is made of: its first new ride, what comes before it, and the walk right before boarding. */
private class OfferParts(connection: TransitConnection, base: OfferBase, rider: OfferRider) {
    private val now = rider.now
    val riding = rider.riding
    val legs = connection.legs
    val first = connection.firstNewRide(base.trips)
    val ride = first?.let { legs[it] }
    val before = legs.take(first ?: legs.size)
    val kept = before.filter { !it.onStreet }
    val walk = rider.walkLeft ?: before.drop(
        before.indexOfLast {
            !it.onStreet
        } + 1
    ).sumOf { Duration.between(it.departure, it.arrival).seconds }
    val far = ride != null && Duration.between(now, ride.departure).seconds > FAR_SECONDS
    val nothingSooner = ride != null && base.departure != null && Duration.between(base.departure, ride.departure).seconds > FAR_SECONDS
    private val arrivesAt = kept.lastOrNull()?.let { leg -> listOfNotNull(leg.arrival, leg.trip?.let(rider.liveArrivals::get)).max() }
    val strip = ride?.let { departureStrip(it, null, now, arrivesAt ?: now, walk) }
    val walkText = walkMinutes(walk)?.let { "$it Fußweg" }
}

/** The offer of [connection] against [base], as the [rider] sees it. */
internal fun offerView(
    connection: TransitConnection,
    base: OfferBase,
    rider: OfferRider,
    others: List<ReplanChoice>,
    keepOld: Boolean
): OfferView {
    val parts = OfferParts(connection, base, rider)
    val ride = parts.ride
    return OfferView(
        label = "Stattdessen" + if (parts.nothingSooner) "${SEP}nichts fährt früher" else "",
        ride = ride,
        countdown = ride?.let { if (parts.far) "um ${clock(it.departure)}" else parts.strip?.countdown },
        tight = parts.strip?.tight?.takeIf { !parts.far },
        place = parts.place(),
        cost = listOfNotNull(
            "an ${clock(connection.arrival)}",
            base.arrival?.let { compareText(Duration.between(it, connection.arrival).seconds) }
        )
            .joinToString(SEP),
        then = parts.first?.let { parts.legs.drop(it + 1).filter { leg -> !leg.onStreet && leg.trip !in base.trips } }.orEmpty(),
        keep = parts.keep(),
        leaveBy = parts.leaveBy(),
        take = "${ride?.let(::takeName) ?: WALK} $TAKE",
        others = others,
        keepOld = keepOld,
        chip = parts.chip()
    )
}

/**
 * "10:30 ab Neumarkt, Gleis 1 · 5 Min. später · 2 Min. Fußweg", "ohne Live-Daten" where nothing is known of the ride; far off
 * "ab Neumarkt, Gleis 1", as the countdown above already is the clock time and [leaveBy] names the walk.
 */
private fun OfferParts.place(): OfferPlace? = ride?.let { r ->
    val stop = listOfNotNull(r.from?.name?.let { "ab $it" }, r.from?.platform?.let(::platformLabel)).joinToString(", ")
    val leaves = listOfNotNull(clock(r.departure).takeIf { !far }, stop.ifEmpty { null }).joinToString(" ")
    OfferPlace(leaves.ifEmpty { null }, delayWords(r.departureDelay).takeIf { it != ON_TIME }, walkText.takeIf { !far })
}

/**
 * "Erst wie geplant: 16 bis Barbarossaplatz, 10 Min. zu Fuß." when the replacement starts later along the trip; "Bleib in der 16
 * bis Ebertplatz." when what stays is only the ride the rider sits in.
 */
private fun OfferParts.keep(): String? = kept.takeIf { it.isNotEmpty() }?.let { rides ->
    stayIn(rides.singleOrNull()?.takeIf { it.trip != null && it.trip == riding })?.let(::sentence)
        ?: sentence(
            "Erst wie geplant: ${rides.joinToString(", ") { "${it.lineLabel} bis ${it.to?.name ?: "Ausstieg"}" }}" +
                (walkMinutes(walk)?.let { ", $it zu Fuß" } ?: "")
        )
}

/** For a ride leaving late and walked to from here: "Losgehen spätestens 11:16 · 22 Min. Fußweg". */
private fun OfferParts.leaveBy(): String? = ride?.takeIf { far && kept.isEmpty() }?.let {
    "Losgehen spätestens ${clock(it.departure.minusSeconds(walk))}" + (walkText?.let { w -> SEP + w } ?: "")
}

/** The chip for the stop the offered ride leaves from: how to get there, with the ride kept before it or on foot. */
private fun OfferParts.chip(): EdgeChipView? = ride?.takeIf { it.points.isNotEmpty() }?.let { r ->
    val last = kept.lastOrNull()
    val how = when {
        last == null -> walkMinutes(walk)?.let { "$it zu Fuß" } ?: "zu Fuß"
        // The pill names the line already: "16 ab Barbarossaplatz", never "… mit der 16".
        last.lineLabel == r.lineLabel -> null
        else -> "mit ${if (last.lineLabel.all(Char::isDigit)) "der ${last.lineLabel}" else last.lineLabel}"
    }
    EdgeChipView(r, r.points.first(), "ab ${r.from?.name ?: "Haltestelle"}", how)
}

/**
 * The offer in one sentence for the announcement: "Stattdessen Linie 3 in 10 Minuten ab Gleis 1, pünktlich."; going on with the ride
 * of trip [riding] first, "Bleib in der 16 bis Ebertplatz, dann ICE 55 in 12 Minuten ab Gleis 3, ohne Live-Daten."
 */
internal fun offerSpoken(connection: TransitConnection, trips: Set<String>, now: Instant, riding: String? = null): String? {
    val first = connection.firstNewRide(trips) ?: return null
    val ride = connection.legs[first]
    val minutes = Duration.between(now, ride.departure).toMinutes()
    val time = when {
        minutes * SECONDS_PER_MINUTE > FAR_SECONDS -> "um ${clock(ride.departure)}"
        minutes < 1 -> "jetzt"
        minutes == 1L -> "in 1 Minute"
        else -> "in $minutes Minuten"
    }
    val from = ride.from?.platform?.let { "Gleis $it" } ?: ride.from?.name
    val then = "${takeName(ride)} $time${from?.let { " ab $it" }.orEmpty()}, ${spokenDelay(ride.departureDelay)}."
    val stay = connection.legs.take(first).filter { !it.onStreet }.singleOrNull()?.takeIf { it.trip != null && it.trip == riding }
    return stay?.let { "${stayIn(it)}, dann $then" } ?: "Stattdessen $then"
}

internal fun walkMinutes(seconds: Long) = (seconds.toDouble() / SECONDS_PER_MINUTE).roundToLong().takeIf {
    it > 0
}?.let { durationMinutes(it.toInt(), NBSP) }

/** Beyond half an hour a departure is a clock time, not a countdown, and the replacement "nothing sooner". */
internal const val FAR_SECONDS = 30L * SECONDS_PER_MINUTE

/** The lines below an offer's departure, top to bottom. */
internal enum class OfferLine { Where, Cost, Keep, LeaveBy }

/** What taking an offer says after the ride's name, in its long and short form alike; [WALK] stands for the name without a ride. */
private const val TAKE = "nehmen"
private const val WALK = "Fußweg"
