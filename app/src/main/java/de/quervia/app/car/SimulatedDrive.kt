package de.quervia.app.car

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.map.metersBetween
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Positions along [route] once a second, at the route's own average speed, as if the car drove it: Android Auto's
 * simulated drive, which Google's review uses to see a navigation without driving. Never the device's position.
 */
internal class SimulatedDrive(private val route: BicycleRoute) : LocationSource {
    private val metersPerSecond =
        (route.meters / route.seconds).takeIf { it.isFinite() && it > 0 } ?: FALLBACK_METERS_PER_SECOND

    override fun access() = LocationAccess.PRECISE

    override suspend fun currentFix(): LocationOutcome = fix(route.points.first())

    override fun fixes(): Flow<LocationOutcome> = flow {
        var driven = 0.0
        while (true) {
            val at = pointAt(driven)
            emit(fix(at ?: route.points.last()))
            if (at == null) return@flow
            delay(TICK_MS)
            driven += metersPerSecond * TICK_MS / MILLIS_PER_SECOND
        }
    }

    /** The point [meters] along the route; null past its end. */
    private fun pointAt(meters: Double): MapPoint? {
        var left = meters
        route.points.zipWithNext().forEach { (from, to) ->
            val length = metersBetween(from, to)
            if (left <= length) {
                val share = if (length == 0.0) 0.0 else left / length
                return MapPoint(
                    from.latitude + (to.latitude - from.latitude) * share,
                    from.longitude + (to.longitude - from.longitude) * share
                )
            }
            left -= length
        }
        return null
    }

    private fun fix(point: MapPoint) = LocationOutcome.Fix(point, ACCURACY_METERS, approximate = false)

    private companion object {
        const val TICK_MS = 1_000L
        const val MILLIS_PER_SECOND = 1_000.0

        /** 50 km/h, when the route gives no duration. */
        const val FALLBACK_METERS_PER_SECOND = 13.9
        const val ACCURACY_METERS = 5f
    }
}
