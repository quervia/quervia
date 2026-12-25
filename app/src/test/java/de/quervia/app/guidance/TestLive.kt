package de.quervia.app.guidance

import de.quervia.app.data.LocationSource
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import de.quervia.app.transit.plannedArrival
import de.quervia.app.transit.plannedDeparture

/** A guide on [connection] with a record of its own, which knows only what the connection says itself. */
internal fun TransitGuide(connection: TransitConnection, pace: WalkPace? = null) =
    TransitGuide(connection, LiveRides().also { it.hear(listOf(connection)) }, pace)

/** The ride as an answer with live data has it in this [status]. */
internal fun TransitLeg.told(status: TripStatus) = copy(
    departure = plannedDeparture.plusSeconds(status.departureDelay ?: 0),
    arrival = plannedArrival.plusSeconds(status.arrivalDelay ?: 0),
    departureDelay = status.departureDelay,
    arrivalDelay = status.arrivalDelay,
    cancelled = status.cancelled
)

/** The service just told how the rides of these legs run. */
internal fun TransitGuide.live(statuses: Map<Int, TripStatus>) {
    val legs = statuses.map { (leg, status) -> connection.legs[leg].told(status) }
    rides.hear(listOf(TransitConnection(legs.first().departure, legs.last().arrival, legs, live = true)))
}

/** The rides the guide wants asked about, with the index of their leg. */
internal val TransitGuide.trips: List<Pair<Int, TripRef>>
    get() = urgentFirst.mapNotNull { ride -> ride.tripRef?.let { connection.legs.indexOf(ride) to it } }

/** Accompanies [connection] without a way to search again; its rides run as [status] says. */
internal fun NavigationSession.startTransit(
    connection: TransitConnection,
    destination: String,
    source: LocationSource,
    status: (List<TripRef>) -> List<TripStatus>
) = startTransit(connection, destination, source, LiveFeed(LiveRides()) { status(it) })
