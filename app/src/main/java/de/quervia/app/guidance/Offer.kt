package de.quervia.app.guidance

import de.quervia.app.data.MapPoint
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/**
 * A replacement offered after a break, or another connection found, as the guidance shows it until the rider takes it.
 * [label] heads it ("Stattdessen", "Neu:"); [ride] is its first new ride and [countdown] when it leaves ("in 10 Min.", beyond
 * half an hour "um 11:38", then without [tight]); [where] and [cost] the facts below; [then] further new rides; [keep] what stays
 * as planned before it; [leaveBy] when to set off for a ride that leaves late; [take] the label of the button that takes it.
 */
internal data class OfferView(
    val label: String,
    val ride: TransitLeg?,
    val countdown: String?,
    val tight: Boolean?,
    val where: String?,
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
    /** Tells this offer from a new one: the trip of its ride, or what taking it says where the ride has no trip. */
    val key: String get() = ride?.trip ?: take
}

/**
 * The chip at the map's edge: the offered [ride], "ab ‹Haltestelle›" ([stop]) at [at], and how to get there ([how]); none where
 * the way there is with the same line, which the pill already names.
 */
internal data class EdgeChipView(val ride: TransitLeg, val at: MapPoint, val stop: String, val how: String?)

/** What the offer is compared with: the trip it replaces, when it arrived, and when its broken ride would have left. */
internal data class OfferBase(val trips: Set<String>, val arrival: Instant?, val departure: Instant?, val cancelled: Boolean)

/** The first ride of the connection that is not one of [trips]: where the replacement starts to differ. */
internal fun TransitConnection.firstNewRide(trips: Set<String>): Int? =
    legs.indices.firstOrNull { !legs[it].onStreet && legs[it].trip.let { trip -> trip == null || trip !in trips } }

/** A line as the button names it: "Linie 3" for a bare number, else its name ("RE5"). */
internal fun takeName(leg: TransitLeg) = leg.lineLabel.let { if (it.all(Char::isDigit)) "Linie $it" else it }

/** A comparison in words: "11 Min. später", "1 Std. später", "5 Min. früher", "gleich". */
internal fun compareText(seconds: Long): String {
    val minutes = (seconds.toDouble() / SECONDS_PER_MINUTE).roundToLong()
    val size = Math.abs(minutes)
    val amount = if (size >= MINUTES_PER_HOUR) {
        "${size / MINUTES_PER_HOUR}${NBSP}Std." + if (size % MINUTES_PER_HOUR > 0) " ${size % MINUTES_PER_HOUR}${NBSP}Min." else ""
    } else {
        "$size${NBSP}Min."
    }
    return when {
        minutes > 0 -> "$amount später"
        minutes < 0 -> "$amount früher"
        else -> "gleich"
    }
}

/**
 * The parts of a connection an offer is made of: its first new ride, what comes before it, and the walk right before boarding;
 * [walkNow] the seconds of that walk as the rider's way on foot knows them, where it is under way.
 */
private class OfferParts(connection: TransitConnection, base: OfferBase, now: Instant, walkNow: Long?, val riding: String?) {
    val legs = connection.legs
    val first = connection.firstNewRide(base.trips)
    val ride = first?.let { legs[it] }
    val before = legs.take(first ?: legs.size)
    val kept = before.filter { !it.onStreet }
    val walk = walkNow ?: before.drop(before.indexOfLast { !it.onStreet } + 1).sumOf { Duration.between(it.departure, it.arrival).seconds }
    val far = ride != null && Duration.between(now, ride.departure).seconds > FAR_SECONDS
    val nothingSooner = ride != null && base.departure != null && Duration.between(base.departure, ride.departure).seconds > FAR_SECONDS
    val strip = ride?.let { departureStrip(it, null, now, kept.lastOrNull()?.arrival ?: now, walk) }
    val walkText = walkMinutes(walk)?.let { "$it${NBSP}Min. Fußweg" }
}

/**
 * The offer of [connection] against [base], seen at [now]; [walkNow] as in [OfferParts]. [riding] is the trip the rider sits in:
 * an offer that goes on with it names the ride to catch, not the one the rider is in.
 */
internal fun offerView(
    connection: TransitConnection,
    base: OfferBase,
    now: Instant,
    others: List<ReplanChoice>,
    keepOld: Boolean,
    walkNow: Long? = null,
    riding: String? = null
): OfferView {
    val parts = OfferParts(connection, base, now, walkNow, riding)
    val ride = parts.ride
    return OfferView(
        label = (if (base.cancelled) "Stattdessen" else "Neu:") + if (parts.nothingSooner) " · nichts fährt früher" else "",
        ride = ride,
        countdown = ride?.let { if (parts.far) "um ${clock(it.departure)}" else parts.strip?.countdown },
        tight = parts.strip?.tight?.takeIf { !parts.far },
        where = parts.where(),
        cost = listOfNotNull(
            "an ${clock(connection.arrival)}",
            base.arrival?.let { compareText(Duration.between(it, connection.arrival).seconds) }
        )
            .joinToString(DOT),
        then = parts.first?.let { parts.legs.drop(it + 1).filter { leg -> !leg.onStreet && leg.trip !in base.trips } }.orEmpty(),
        keep = parts.keep(),
        leaveBy = parts.leaveBy(),
        take = "${ride?.let(::takeName) ?: "Fußweg"} nehmen",
        others = others,
        keepOld = keepOld,
        chip = parts.chip()
    )
}

/** "10:30 ab Neumarkt, Gleis 1 · 2 Min. Fußweg"; far off without the walk, which [leaveBy] then names. */
private fun OfferParts.where(): String? = ride?.let { r ->
    val stop = listOfNotNull(r.from?.name?.let { "ab $it" }, r.from?.platform?.let(::platformLabel)).joinToString(", ")
    listOfNotNull("${clock(r.departure)} $stop".trim(), walkText.takeIf { !far }).joinToString(DOT)
}

/**
 * "Erst wie geplant: 16 bis Barbarossaplatz, 10 Min. zu Fuß." when the replacement starts later along the trip; "Bleib in der 16
 * bis Ebertplatz." when what stays is only the ride the rider sits in.
 */
private fun OfferParts.keep(): String? = kept.takeIf { it.isNotEmpty() }?.let { rides ->
    stayIn(rides.singleOrNull()?.takeIf { it.trip != null && it.trip == riding })?.let(::sentence)
        ?: sentence(
            "Erst wie geplant: ${rides.joinToString(", ") { "${it.lineLabel} bis ${it.to?.name ?: "Ausstieg"}" }}" +
                (walkMinutes(walk)?.let { ", $it${NBSP}Min. zu Fuß" } ?: "")
        )
}

/** A full stop at the end, but not a second one after "Slabystr.". */
private fun sentence(text: String) = if (text.endsWith(".")) text else "$text."

/** "Bleib in der 16 bis Ebertplatz" for the ride the rider sits in; "Bleib im RE5 bis …" for a named line. */
private fun stayIn(ride: TransitLeg?): String? = ride?.let { "Bleib ${inRide(it)} bis ${it.to?.name ?: "zum Ausstieg"}" }

/** "in der 16", "im RE5". */
private fun inRide(ride: TransitLeg) = ride.lineLabel.let { if (it.all(Char::isDigit)) "in der $it" else "im $it" }

/** For a ride leaving late and walked to from here: "Losgehen spätestens 11:16 · 22 Min. Fußweg". */
private fun OfferParts.leaveBy(): String? = ride?.takeIf { far && kept.isEmpty() }?.let {
    "Losgehen spätestens ${clock(it.departure.minusSeconds(walk))}" + (walkText?.let { w -> DOT + w } ?: "")
}

/** The chip for the stop the offered ride leaves from: how to get there, with the ride kept before it or on foot. */
private fun OfferParts.chip(): EdgeChipView? = ride?.takeIf { it.points.isNotEmpty() }?.let { r ->
    val last = kept.lastOrNull()
    val how = when {
        last == null -> walkMinutes(walk)?.let { "$it${NBSP}Min. zu Fuß" } ?: "zu Fuß"
        // The pill names the line already: "16 ab Barbarossaplatz", never "… mit der 16".
        last.lineLabel == r.lineLabel -> null
        else -> "mit ${if (last.lineLabel.all(Char::isDigit)) "der ${last.lineLabel}" else last.lineLabel}"
    }
    EdgeChipView(r, r.points.first(), "ab ${r.from?.name ?: "Haltestelle"}", how)
}

/**
 * The offer in one sentence for the announcement: "Stattdessen Linie 3 in 10 Minuten ab Gleis 1."; going on with the ride of
 * trip [riding] first, "Bleib in der 16 bis Ebertplatz, dann ICE 55 in 12 Minuten ab Gleis 3."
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
    val then = "${takeName(ride)} $time${from?.let { " ab $it" }.orEmpty()}."
    val stay = connection.legs.take(first).filter { !it.onStreet }.singleOrNull()?.takeIf { it.trip != null && it.trip == riding }
    return stay?.let { "${stayIn(it)}, dann $then" } ?: "Stattdessen $then"
}

/** "Bleib in der 16 bis Ebertplatz, dann ICE 55" where [connection] goes on first with the ride of trip [riding]; else null. */
internal fun stayThen(connection: TransitConnection, riding: String?): String? {
    val rides = connection.rides
    val stay = rides.firstOrNull()?.takeIf { it.trip != null && it.trip == riding } ?: return null
    return listOfNotNull(stayIn(stay), rides.getOrNull(1)?.let { "dann ${takeName(it)}" }).joinToString(", ")
}

private fun walkMinutes(seconds: Long) = (seconds.toDouble() / SECONDS_PER_MINUTE).roundToLong().takeIf { it > 0 }

/** Beyond half an hour a departure is a clock time, not a countdown, and the replacement "nothing sooner". */
internal const val FAR_SECONDS = 30L * SECONDS_PER_MINUTE

private const val MINUTES_PER_HOUR = 60L
