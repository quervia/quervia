package de.quervia.app.map

import de.quervia.app.data.MapPoint
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.VisibleRegion
import org.maplibre.android.maps.MapLibreMap

/**
 * The part of the map in view as the camera stands: the four [corners] of the screen on the ground, in order around it. A tilted
 * camera has ground behind it too, and the projection puts a point there on the screen mirrored, far off and on the wrong side;
 * only what lies inside these corners may be placed on the screen.
 */
internal class SeenArea(val corners: List<LatLng>) {
    private val center = corners.map { it.longitude }.average()

    /** The pieces of the line through [points] that lie in view, each from where it comes in to where it leaves. */
    fun pieces(points: List<MapPoint>): List<List<MapPoint>> {
        val pieces = mutableListOf<MutableList<MapPoint>>()
        points.zipWithNext { a, b ->
            val (from, to) = clip(a, b) ?: return@zipWithNext
            val last = pieces.lastOrNull()
            if (last != null && last.last() == from) last += to else pieces += mutableListOf(from, to)
        }
        return pieces
    }

    /** Whether [point] lies in view. */
    fun contains(point: MapPoint) = clip(point, point) != null

    /** The part of the line from [a] to [b] inside the corners, or null where none is: Cyrus-Beck, on degrees as a plane. */
    private fun clip(a: MapPoint, b: MapPoint): Pair<MapPoint, MapPoint>? {
        if (corners.size < MIN_POLYGON_CORNERS) return a to b
        val end = longitudeNear(b.longitude, a.longitude)
        val middle = (a.longitude + end) / 2
        val shift = longitudeNear(middle, center) - middle
        val turn = if (signedArea() < 0) -1.0 else 1.0
        var enter = 0.0
        var leave = 1.0
        for (i in corners.indices) {
            val p = corners[i]
            val q = corners[(i + 1) % corners.size]
            fun inside(x: MapPoint, longitude: Double) =
                turn * ((q.longitude - p.longitude) * (x.latitude - p.latitude) - (q.latitude - p.latitude) * (longitude - p.longitude))
            val fa = inside(a, a.longitude + shift)
            val fb = inside(b, end + shift)
            // Wholly outside this edge: nothing is left, which an empty span says.
            if (fa < 0 && fb < 0) leave = -1.0
            if (fa < 0 && fb >= 0) enter = maxOf(enter, fa / (fa - fb))
            if (fb < 0 && fa >= 0) leave = minOf(leave, fa / (fa - fb))
        }
        return if (enter > leave) null else along(a, b, enter) to along(a, b, leave)
    }

    /** The point a share [t] of the way from [a] to [b]; the ends themselves where it is 0 or 1. */
    private fun along(a: MapPoint, b: MapPoint, t: Double) = when (t) {
        0.0 -> a
        1.0 -> b
        else -> MapPoint(
            a.latitude + (b.latitude - a.latitude) * t,
            requireNotNull(wrapLongitude(a.longitude + (longitudeNear(b.longitude, a.longitude) - a.longitude) * t))
        )
    }

    private fun signedArea() = corners.indices.sumOf { i ->
        val p = corners[i]
        val q = corners[(i + 1) % corners.size]
        p.longitude * q.latitude - q.longitude * p.latitude
    }
}

/** What [map] shows of the ground as its camera stands now. */
internal fun MapLibreMap.seenArea(): SeenArea = seenAreaOf(projection.visibleRegion)

/**
 * Builds a [SeenArea] from a MapLibre [VisibleRegion], preserving the span of the visible world and falling back to an
 * unclipped area when a tilted or unlaid-out camera yields null or non-finite corners.
 */
internal fun seenAreaOf(region: VisibleRegion?): SeenArea =
    if (region == null) SeenArea(emptyList()) else seenAreaOf(region.farLeft, region.farRight, region.nearRight, region.nearLeft)

internal fun seenAreaOf(farLeft: LatLng?, farRight: LatLng?, nearRight: LatLng?, nearLeft: LatLng?): SeenArea {
    val corners = listOf(farLeft, farRight, nearRight, nearLeft).mapNotNull { corner ->
        corner?.toMapPoint()?.let { LatLng(it.latitude, corner.longitude) }
    }
    return SeenArea(if (corners.size == QUAD_CORNERS) corners else emptyList())
}

private const val MIN_POLYGON_CORNERS = 3
private const val QUAD_CORNERS = 4
