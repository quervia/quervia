package de.quervia.app.map

import de.quervia.app.data.MapPoint
import org.maplibre.android.maps.MapLibreMap

/**
 * The part of the map in view as the camera stands: the four [corners] of the screen on the ground, in order around it. A tilted
 * camera has ground behind it too, and the projection puts a point there on the screen mirrored, far off and on the wrong side;
 * only what lies inside these corners may be placed on the screen.
 */
internal class SeenArea(val corners: List<MapPoint>) {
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
        val turn = if (signedArea() < 0) -1.0 else 1.0
        var enter = 0.0
        var leave = 1.0
        for (i in corners.indices) {
            val p = corners[i]
            val q = corners[(i + 1) % corners.size]
            fun inside(x: MapPoint) =
                turn * ((q.longitude - p.longitude) * (x.latitude - p.latitude) - (q.latitude - p.latitude) * (x.longitude - p.longitude))
            val fa = inside(a)
            val fb = inside(b)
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
        else -> MapPoint(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t)
    }

    private fun signedArea() = corners.indices.sumOf { i ->
        val p = corners[i]
        val q = corners[(i + 1) % corners.size]
        p.longitude * q.latitude - q.longitude * p.latitude
    }
}

/** What [map] shows of the ground as its camera stands now. */
internal fun MapLibreMap.seenArea(): SeenArea = projection.visibleRegion.let { region ->
    SeenArea(
        listOf(region.farLeft, region.farRight, region.nearRight, region.nearLeft).map { MapPoint(it!!.latitude, it.longitude) }
    )
}
