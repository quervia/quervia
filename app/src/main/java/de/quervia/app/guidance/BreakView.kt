package de.quervia.app.guidance

import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/**
 * The head of a break: the replacement not yet taken, or a ride gone for sure while a replacement is searched or none was found.
 */
internal fun breakHead(navigation: Navigation): GuidanceTop.Break? {
    navigation.replan?.takeIf { it.pending }?.replaced?.let { return GuidanceTop.Break(it.ride, it.cancelled, it.why) }
    val transit = navigation.transit
    val problem = transit?.problem?.takeIf { it.certain && transit.goneRide() != null }
    return problem?.let { navigation.connection?.legs?.getOrNull(it.leg) }?.let { GuidanceTop.Break(it, problem.cancelled, problem.why) }
}

/** The offer the last search makes: the replacement the guidance leads along, or the first connection found. */
internal fun offerOf(navigation: Navigation, now: Instant): OfferView? {
    val search = navigation.replan?.takeIf { !it.searching && it.failure == null }
    val followed = navigation.connection
    if (search == null || followed == null) return null
    val replaced = search.replaced
    val riding = (navigation.transit?.stage as? TransitStage.Ride)?.ride?.trip
    return if (search.pending && replaced != null) {
        val base = OfferBase(replaced.trips, replaced.arrival, replaced.ride.departure)
        offerView(
            followed,
            base,
            OfferRider(now, walkLeft(navigation, followed, replaced.trips), riding, navigation.liveArrivals),
            search.options.map { choice(it, replaced.arrival) },
            keepOld = false
        )
    } else {
        search.options.firstOrNull()?.takeIf { !search.switched }?.let { option ->
            val arrival = navigation.transit?.arrival
            val broken = navigation.transit?.problem?.let { followed.legs.getOrNull(it.leg) }
            val base = OfferBase(followed.rides.mapNotNull { it.trip }.toSet(), arrival, broken?.departure)
            val rider = OfferRider(now, walkLeft(navigation, option, base.trips), riding, navigation.liveArrivals)
            offerView(option, base, rider, search.options.drop(1).map { choice(it, arrival) }, keepOld = true)
        }
    }
}

/**
 * The rest of the walk under way to the ride [offered] boards first after [trips], as the ride card counts it: one walk has one
 * time on screen. Null where the rider is not on foot to that stop.
 */
private fun walkLeft(navigation: Navigation, offered: TransitConnection, trips: Set<String>): Long? {
    val legs = navigation.connection?.legs.orEmpty()
    val stage = navigation.transit?.stage as? TransitStage.Walk ?: return null
    val next = (stage.leg until legs.size).firstOrNull { !legs[it].onStreet }
    val boards = offered.firstNewRide(trips)?.let { offered.legs[it] }
    val same = next != null && boards != null && (boards == legs[next] || boards.leavesWhere(legs[next]))
    return next?.let { stage.walkSeconds(legs, it) }?.takeIf { same }
}

/** The seconds left on foot to the ride at [rideLeg]: the live walk, else the planned ways on foot up to the ride. */
internal fun TransitStage.Walk.walkSeconds(legs: List<TransitLeg>, rideLeg: Int): Long {
    val planned = (leg until rideLeg).sumOf { Duration.between(legs[it].departure, legs[it].arrival).seconds }
    return progress?.remainingSeconds?.roundToLong() ?: planned
}

/** The connection the offer arrives with and the time it replaces. */
internal class OfferedArrival(val connection: TransitConnection, val instead: Instant?, val name: String)

internal fun offeredArrival(navigation: Navigation): OfferedArrival? {
    val search = navigation.replan
    val followed = navigation.connection
    if (search == null || followed == null) return null
    val replaced = search.replaced
    val (connection, trips, instead) = if (search.pending && replaced != null) {
        Triple(followed, replaced.trips, replaced.arrival)
    } else {
        Triple(search.options.firstOrNull(), followed.rides.mapNotNull { it.trip }.toSet(), navigation.transit?.arrival)
    }
    return connection?.let { c ->
        OfferedArrival(c, instead, c.firstNewRide(trips)?.let { c.legs[it] }?.let(::takeName) ?: "Fußweg")
    }
}

/** The foot while an offer is not taken: its arrival muted, named "mit Linie 3 · statt 10:54", short "statt 10:54". */
internal fun offeredFoot(offered: OfferedArrival, arrived: Boolean): GuidanceFoot {
    val phrase = "mit ${offered.name}"
    return GuidanceFoot(
        arrival = offered.connection.arrival.atZone(PlanningZone),
        remaining = listOfNotNull(phrase, offered.instead?.let { "statt ${clock(it)}" }).joinToString(SEP),
        // Shortened it keeps what the change costs; the line stands in the button and the offer already.
        remainingShort = offered.instead?.let { "statt ${clock(it)}" } ?: phrase,
        replan = !arrived,
        replanEnabled = true,
        finish = if (arrived) DONE else FINISH,
        offered = true
    )
}

internal fun message(navigation: Navigation, now: Instant): GuidanceMessage? {
    val transit = navigation.transit
    return when {
        navigation.arrived -> null
        transit?.problem == null && navigation.replan == null ->
            navigation.connection?.let { transit?.lateAtDestination(it) }?.let(GuidanceMessage::Delay)
        else -> offerOf(navigation, now)?.let(GuidanceMessage::Offer) ?: stranded(navigation) ?: replanMessage(navigation)
    }
}

/** A break with nothing to replace it still ends in a next step: search again or end. */
private fun stranded(navigation: Navigation): GuidanceMessage.Stranded? = navigation.replan
    ?.takeIf { !it.searching && navigation.transit?.problem?.certain == true }
    ?.failure?.let(GuidanceMessage::Stranded)

/** A problem not yet searched for, a search running, or one that found nothing for a problem only foreseen or asked by hand. */
private fun replanMessage(navigation: Navigation): GuidanceMessage.Replan {
    val transit = navigation.transit
    val search = navigation.replan
    val problem = transit?.problem
    val manual = search?.manual == true
    val headline = when {
        manual -> search?.from?.let { from -> "Neue Verbindungen ab ${from.stop?.name ?: "hier"}" } ?: "Neue Verbindungen"
        // A break stands in the head; the message below it only says that a replacement is searched.
        problem?.certain == true && transit.goneRide() != null -> null
        else -> search?.reason ?: problem?.text
    }
    return GuidanceMessage.Replan(
        headline = headline,
        certain = problem?.certain == true && !manual,
        offerReplan = search == null,
        searching = search?.searching == true,
        failure = search?.failure?.takeIf { !search.searching }
    )
}

internal fun choice(option: TransitConnection, followed: Instant?): ReplanChoice {
    val later = followed?.let { Duration.between(it, option.arrival).seconds }
    val compared = later?.let { "$SEP${compareText(it)}" }.orEmpty()
    val ride = option.firstRideText() ?: "Zu Fuß"
    return ReplanChoice(
        option,
        ride,
        "an ${clock(option.arrival)}$compared${if (option.transfers > 0) "$SEP${option.transfers}× umsteigen" else ""}",
        "Übernehmen: $ride, Ankunft ${clock(option.arrival)}"
    )
}
