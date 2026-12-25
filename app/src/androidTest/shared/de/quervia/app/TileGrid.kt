package de.quervia.app

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.round
import kotlin.math.sin

private const val EQUATOR_METERS = 40_075_017.0

// MapLibre cuts a GeoJSON source into tiles of 8192 units each, 2^zoom of them around the earth, and rounds every point to them.
private const val UNITS_PER_TILE = 8192

// Below zoom 9 a step grows past 6 m and no longer tells these walks' points apart: such a point is held to zoom 9 and fails.
private val TILE_ZOOMS = 9..22

// How far from a whole unit a point read back may be, through latitude and longitude and back.
private const val ON_GRID = 0.001

private const val SLACK = 1.01

/**
 * How far rounding moved [read], a point `querySourceFeatures` gave back, at most east and north: half a step of the coarsest
 * grid it lies on. The zoom of its tile is not told, but a point lies on its own tile's grid and no coarser one, except by
 * chance, which only widens the result.
 */
private fun rounding(read: MapPoint): Double {
    val x = (read.longitude + 180) / 360
    val s = sin(read.latitude * PI / 180)
    val y = 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
    fun whole(units: Double) = abs(units - round(units)) < ON_GRID
    val around = TILE_ZOOMS.map { UNITS_PER_TILE.toDouble() * (1 shl it) }.let { grids ->
        grids.firstOrNull { whole(x * it) && whole(y * it) } ?: grids.last()
    }
    return EQUATOR_METERS * cos(read.latitude * PI / 180) / around / 2
}

private fun near(a: MapPoint, b: MapPoint, meters: Double): Boolean =
    abs(a.latitude - b.latitude) * METERS_PER_DEGREE_LATITUDE <= meters * SLACK &&
        abs(a.longitude - b.longitude) * metersPerDegreeLongitude(b.latitude) <= meters * SLACK

/** Whether [read], a point `querySourceFeatures` gave back, can be [truth] as the map's tiles store it. */
internal fun inTiles(read: MapPoint, truth: MapPoint): Boolean = near(read, truth, rounding(read))

/** Whether two points read back from the map, each rounded by its own tile, can be one. */
private fun oneInTiles(a: MapPoint, b: MapPoint): Boolean = near(a, b, rounding(a) + rounding(b))

/**
 * Whether [walks], each its look and its points as read back from the map, lead from [from] to [to] with a first walk drawn as
 * [look]: that one ends at [to], or on a walk that ends there.
 */
internal fun walkJoins(walks: List<Pair<String, List<MapPoint>>>, from: MapPoint, to: MapPoint, look: String): Boolean {
    val link = walks.firstOrNull { (_, points) -> inTiles(points.first(), from) } ?: return false
    val end = link.second.last()
    return link.first == look &&
        (inTiles(end, to) || walks.any { (_, points) -> inTiles(points.last(), to) && points.any { oneInTiles(it, end) } })
}
