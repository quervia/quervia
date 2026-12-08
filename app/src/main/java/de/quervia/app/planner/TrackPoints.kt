package de.quervia.app.planner

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import kotlin.math.hypot

/** The point halfway along the length of [points], where a pill on a track stands clear of both its ends and their names. */
internal fun middle(points: List<MapPoint>): MapPoint = along(points) { it / 2 }

/**
 * Where a pill stands on a ride during the guidance: a little way along it from the stop it leaves, which the guidance keeps in
 * view on the way there; on a short ride halfway.
 */
internal fun nearStart(points: List<MapPoint>): MapPoint = along(points) { minOf(it / 2, PILL_ALONG_METERS) }

/** The point on [points] at the distance [at] gives for their whole length. */
private fun along(points: List<MapPoint>, at: (Double) -> Double): MapPoint {
    val perLon = metersPerDegreeLongitude(points.first().latitude)
    val lengths = points.zipWithNext { a, b ->
        hypot((b.longitude - a.longitude) * perLon, (b.latitude - a.latitude) * METERS_PER_DEGREE_LATITUDE)
    }
    var left = at(lengths.sum())
    lengths.forEachIndexed { i, length ->
        if (left <= length && length > 0.0) {
            val share = left / length
            val a = points[i]
            val b = points[i + 1]
            return MapPoint(a.latitude + (b.latitude - a.latitude) * share, a.longitude + (b.longitude - a.longitude) * share)
        }
        left -= length
    }
    return points.first()
}

/** Clear of the stop's ring and name at the zoom of the way there. */
private const val PILL_ALONG_METERS = 80.0
