package de.quervia.app.car

import de.quervia.app.data.AREA_ACCURACY_METERS
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MAX_LATITUDE
import de.quervia.app.data.MAX_LONGITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.label
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.label
import de.quervia.app.transit.label
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException

/** Why the car cannot plan right now, as the car display says it: a short title and what to do. */
internal data class CarProblem(val title: String, val text: String, val retry: Boolean = true)

internal sealed interface CarPlan {
    data class Ready(val destination: Endpoint, val route: BicycleRoute) : CarPlan
    data class Failed(val problem: CarProblem) : CarPlan
}

/**
 * Plans a car route from the car display (stage 2): the destination from the phone's favourites and recent
 * destinations or from a search, the start is the current position. The same service, location and navigation as the
 * phone; the car only adds a way to choose. Saved destinations are only read here, the phone stays their one writer.
 */
internal class CarPlanner(
    private val service: () -> PlanningService,
    private val saved: () -> SavedDestinations,
    private val location: () -> LocationSource,
    private val navigation: NavigationSession
) {
    /** The last position found for planning; searches prefer places near it. */
    var position: MapPoint? = null
        private set

    /** Null when the own service plans car routes or cannot say; otherwise why the car display offers none. */
    suspend fun unavailable(): CarProblem? {
        val status = try {
            service().dataStatus()
        } catch (
            cancelled: CancellationException
        ) {
            throw cancelled
        } catch (
            // Without an answer the car display offers its routes anyway; planning one says what went wrong.
            @Suppress("TooGenericExceptionCaught", "SwallowedException")
            other: Exception
        ) {
            null
        }
        return if (status != null && status.carArea == null) UNAVAILABLE else null
    }

    fun destinations(): SavedDestinations = saved()

    /** Without a fresh position yet (a car park, the first seconds), the device's last one keeps results nearby. */
    suspend fun search(query: String): List<Place> = service().search(query, position ?: location().lastKnown())

    /** Finds the position once in advance, so search results nearby come first. Never asks for a permission. */
    suspend fun locate() {
        (location().currentFix() as? LocationOutcome.Fix)?.let { position = it.point }
    }

    /**
     * Where the car's map opens, as on the phone: with location granted the device's last position at once, then a
     * new fix; without a grant or a last position, the city the own service finds for the connection's IP address first.
     * Each better guess goes to [show] with its zoom. Never asks for a permission.
     */
    suspend fun startView(show: (MapPoint, Double) -> Unit) {
        val source = location()
        val access = source.access()
        val last = if (access == LocationAccess.NONE) null else source.lastPosition(START_LAST_KNOWN_MS)
        if (last != null) {
            show(last, if (access == LocationAccess.PRECISE) POSITION_ZOOM else AREA_ZOOM)
        } else {
            val city = try {
                service().roughLocation()
            } catch (
                cancelled: CancellationException
            ) {
                throw cancelled
            } catch (
                // Without the rough place the map stays where it is; nothing to tell the driver.
                @Suppress("TooGenericExceptionCaught", "SwallowedException")
                other: Exception
            ) {
                null
            }
            if (city != null) show(city, ROUGH_ZOOM)
        }
        if (access == LocationAccess.NONE) return
        val fix = source.currentFix() as? LocationOutcome.Fix ?: return
        position = fix.point
        val accuracy = fix.accuracyMeters?.takeIf { it.isFinite() } ?: 0f
        show(fix.point, if (fix.approximate || accuracy > AREA_ACCURACY_METERS) AREA_ZOOM else POSITION_ZOOM)
    }

    suspend fun plan(destination: Endpoint): CarPlan {
        val from = when (val outcome = location().currentFix()) {
            is LocationOutcome.Fix -> outcome.point.also { position = it }
            LocationOutcome.Denied -> return CarPlan.Failed(
                CarProblem(
                    "Standort nicht freigegeben",
                    "Erlaube Quervia am Handy den Standort, wenn du stehst. Ohne Standort gibt es keinen Start.",
                    retry = false
                )
            )
            LocationOutcome.Disabled -> return CarPlan.Failed(
                CarProblem("Standort ist ausgeschaltet", "Standort am Handy einschalten und erneut versuchen.")
            )
            LocationOutcome.NoFix -> return CarPlan.Failed(
                CarProblem("Gerade kein Standort", "Die Position ist noch nicht bekannt. Gleich erneut versuchen.")
            )
        }
        return try {
            CarPlan.Ready(destination, service().carRoute(from, destination.point))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: PlanningException) {
            CarPlan.Failed(CarProblem("Keine Autoroute", refused.userMessage))
        } catch (
            // Whatever else failed on the way to the own service, the driver gets the same plain answer.
            @Suppress("TooGenericExceptionCaught", "SwallowedException")
            other: Exception
        ) {
            CarPlan.Failed(CarProblem("Keine Autoroute", "Der eigene Dienst ist gerade nicht erreichbar. Erneut versuchen."))
        }
    }

    /** Starts the same car navigation as "Los" on the phone, replanning on the own service when the car leaves the route. */
    fun start(plan: CarPlan.Ready) {
        val destination = plan.destination
        navigation.start(plan.route, destination.label, location(), Pace.CAR) { from -> service().carRoute(from, destination.point) }
    }

    companion object {
        /** As on the phone: streets around a position, the part of town of an approximate one, the city of an IP address. */
        const val POSITION_ZOOM = 15.0
        const val AREA_ZOOM = 13.0
        const val ROUGH_ZOOM = 11.0
        private const val START_LAST_KNOWN_MS = 24 * 60 * 60_000L
        val UNAVAILABLE = CarProblem(
            "Autonavigation hier noch nicht verfügbar",
            "Der eigene Dienst plant noch keine Autorouten. Am Handy gehen Fahrrad und ÖPNV.",
            retry = false
        )
    }
}

/** What another app asks the car to navigate to: a point, or a place to search for. */
internal sealed interface CarTarget {
    data class Point(val endpoint: Endpoint) : CarTarget
    data class Search(val query: String) : CarTarget
}

/**
 * Reads a navigation request from Android Auto (voice, contacts, calendar): `geo:lat,lon`, `geo:0,0?q=lat,lon(Name)` or
 * `geo:0,0?q=Adresse`. Anything else is not a destination.
 */
internal fun carTarget(uri: String?): CarTarget? {
    if (uri == null || !uri.startsWith("geo:", ignoreCase = true)) return null
    val body = uri.substring("geo:".length)
    val path = body.substringBefore('?')
    val query = body.substringAfter('?', "").split('&').firstOrNull { it.startsWith("q=") }?.substring(2)
        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }?.trim()
    if (!query.isNullOrEmpty()) {
        val label = Regex("""\((.*)\)\s*$""").find(query)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        val coordinates = query.substringBefore('(').trim()
        return point(coordinates, label) ?: CarTarget.Search(query)
    }
    return point(path.substringBefore(';'), null)?.takeIf { (it.endpoint.point.latitude to it.endpoint.point.longitude) != (0.0 to 0.0) }
}

private fun point(text: String, label: String?): CarTarget.Point? {
    val parts = text.split(',').map { it.trim().toDoubleOrNull() }
    if (parts.size != 2 || parts.any { it == null }) return null
    val (lat, lon) = parts.map { it!! }
    if (lat !in -MAX_LATITUDE..MAX_LATITUDE || lon !in -MAX_LONGITUDE..MAX_LONGITUDE) return null
    return CarTarget.Point(Endpoint(MapPoint(lat, lon), label))
}
