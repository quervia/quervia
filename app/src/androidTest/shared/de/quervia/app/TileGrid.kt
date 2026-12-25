package de.quervia.app

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

private const val EQUATOR_METERS = 40_075_017.0

// MapLibre cuts a GeoJSON source into tiles of 8192 units each, 2^zoom of them around the earth, and rounds every point to them.
// A map this far out is the coarsest the guidance has been seen to read its walks from: 3 m a step in Germany.
private const val COARSEST_UNITS_AROUND = 8192.0 * (1 shl 10)

// The way through latitude and longitude and back is not exact.
private const val SLACK = 1.01

/**
 * Whether [read], a point `querySourceFeatures` gave back, can be [other] as the map's tiles store it: within [steps] of their
 * grid east and north. Half a step is the rounding of one point; two points read back may differ by a whole one.
 */
internal fun inTiles(read: MapPoint, other: MapPoint, steps: Double = 0.5): Boolean {
    val within = steps * SLACK * EQUATOR_METERS * cos(other.latitude * PI / 180) / COARSEST_UNITS_AROUND
    return abs(read.latitude - other.latitude) * METERS_PER_DEGREE_LATITUDE <= within &&
        abs(read.longitude - other.longitude) * metersPerDegreeLongitude(other.latitude) <= within
}

/**
 * Whether [walks], each its look and its points as read back from the map, lead from [from] to [to] with a first walk drawn as
 * [look]: that one ends at [to], or on a walk that ends there.
 */
internal fun walkJoins(walks: List<Pair<String, List<MapPoint>>>, from: MapPoint, to: MapPoint, look: String): Boolean {
    val link = walks.firstOrNull { (_, points) -> inTiles(points.first(), from) } ?: return false
    val end = link.second.last()
    return link.first == look &&
        (inTiles(end, to) || walks.any { (_, points) -> inTiles(points.last(), to) && points.any { inTiles(it, end, steps = 1.0) } })
}
