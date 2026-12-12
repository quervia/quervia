package de.quervia.app.planner

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.map.metersBetween
import kotlin.math.atan2
import kotlin.math.hypot

/** The point halfway along the length of [points], where a pill on a track stands clear of both its ends and their names. */
internal fun middle(points: List<MapPoint>): MapPoint = along(points) { it / 2 }

/**
 * Where a pill stands on a ride during the guidance: a little way along it from the stop it leaves, which the guidance keeps in
 * view on the way there; on a short ride halfway.
 */
internal fun nearStart(points: List<MapPoint>): MapPoint = along(points) { minOf(it / 2, PILL_ALONG_METERS) }

/** Points every [step] metres along [points], from their first to their last. */
internal fun everyAlong(points: List<MapPoint>, step: Double): List<MapPoint> {
    val length = points.zipWithNext(::metersBetween).sum()
    if (step <= 0.0 || length <= 0.0) return points.take(1)
    val count = (length / step).toInt()
    return (0..count).map { n -> along(points) { minOf(n * step, it) } } + points.last()
}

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

/** [points] split [meters] along them, with the heading there. */
internal fun splitAtMeters(points: List<MapPoint>, meters: Double): Triple<List<MapPoint>, List<MapPoint>, Double> {
    var left = meters
    for (i in 0 until points.size - 2) {
        val length = metersBetween(points[i], points[i + 1])
        if (left <= length) return cutAt(points, i, if (length == 0.0) 0.0 else left / length)
        left -= length
    }
    val last = points.size - 2
    val length = metersBetween(points[last], points[last + 1])
    return cutAt(points, last, if (length == 0.0) 0.0 else (left / length).coerceIn(0.0, 1.0))
}

/** [points] cut [share] of the way along their stretch [i], with the heading of that stretch. */
internal fun cutAt(points: List<MapPoint>, i: Int, share: Double): Triple<List<MapPoint>, List<MapPoint>, Double> {
    val a = points[i]
    val b = points[i + 1]
    val cut = MapPoint(a.latitude + (b.latitude - a.latitude) * share, a.longitude + (b.longitude - a.longitude) * share)
    val east = (b.longitude - a.longitude) * metersPerDegreeLongitude(a.latitude)
    val north = (b.latitude - a.latitude) * METERS_PER_DEGREE_LATITUDE
    val heading = (Math.toDegrees(atan2(east, north)) + FULL_TURN) % FULL_TURN
    return Triple(points.take(i + 1) + cut, listOf(cut) + points.drop(i + 1), heading)
}
