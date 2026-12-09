package de.quervia.app.map

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR
import de.quervia.app.data.MapPoint
import kotlin.math.cos
import kotlin.math.hypot

/** One stop feature of the tiles: in OSM often one of several masts or platforms of the same stop. */
internal data class StopMast(val name: String?, val label: String?, val point: MapPoint)

/** A stop as the map shows it: one H with its name for all masts of the same name close together. */
internal data class ShownStop(val name: String?, val label: String?, val point: MapPoint, val near: Boolean)

/** Masts with the same name this close belong to one stop (Neumarkt in Köln spreads over about 200 m). */
internal const val STOP_GROUP_METERS = 250.0

/** Five decimals of a degree, about a metre: masts closer than that are one. */
private const val SAME_SPOT = 1e5

/**
 * Masts of the same name within [STOP_GROUP_METERS] of each other become one stop, shown at the mast nearest to their middle, so
 * the name is written once; with an [area] on screen, at the mast in it nearest to their middle. A stop is [ShownStop.near] when
 * one of its masts is within [radius] of [center]. Masts without a name stay apart; the same mast from two tiles counts once.
 */
internal fun groupStops(masts: List<StopMast>, center: MapPoint?, radius: Double = WALK_METERS, area: MapArea? = null): List<ShownStop> {
    val groups = mutableListOf<MutableList<StopMast>>()
    masts.distinctBy { Triple(it.label, Math.round(it.point.latitude * SAME_SPOT), Math.round(it.point.longitude * SAME_SPOT)) }
        .sortedWith(compareBy<StopMast>({ it.label ?: "" }, { it.point.latitude }, { it.point.longitude }))
        .forEach { mast ->
            val group = mast.label?.let { label ->
                val stop = stopName(label)
                groups.firstOrNull { group ->
                    group[0].label?.let(::stopName) == stop &&
                        group.any {
                            metersBetween(it.point, mast.point) <= STOP_GROUP_METERS
                        }
                }
            }
            if (group != null) group += mast else groups += mutableListOf(mast)
        }
    return groups.map { group ->
        val middle = MapPoint(group.map { it.point.latitude }.average(), group.map { it.point.longitude }.average())
        // A stop reaching beyond the screen is shown at one of its masts on it, so it does not vanish off the edge.
        val shown = group.filter { area?.contains(it.point) != false }.ifEmpty { group }.minBy { metersBetween(it.point, middle) }
        // Masts named by their platform stand for the stop without it, under the name they share.
        val platforms = group.mapNotNull { it.label }.toSet().size > 1
        ShownStop(
            if (platforms) shown.name?.let(::stopName) else shown.name,
            if (platforms) shown.label?.let(::stopName) else shown.label,
            shown.point,
            center != null && group.any { metersBetween(it.point, center) <= radius }
        )
    }
}

/**
 * The stop a mast belongs to, without the platform its name may end in: at Bonn's bus station each mast has its own name,
 * „Bonn Hauptbahnhof A1“ to „F2“ and „D1 Ausstieg“ (tiles of 2.12.2026); also „Steig 3“, „Gleis 2“, „Bstg. B“.
 */
internal fun stopName(name: String): String = name.replace(PLATFORM, "").trim().ifEmpty { name }

private val PLATFORM =
    Regex(
        """\s+(?:(?:Steig|Bussteig|Bstg\.?|Gleis|Bahnsteig|Platform)\s+\S+|[A-Z](?:\d{1,2}[a-z]?)?|\d{1,2}[a-z]?)""" +
            """(?:\s+(?:Ausstieg|Einstieg))?$"""
    )

/** The part of the map on screen. */
internal data class MapArea(val south: Double, val west: Double, val north: Double, val east: Double) {
    fun contains(point: MapPoint) = point.latitude in south..north && point.longitude in west..east
}

internal fun metersBetween(a: MapPoint, b: MapPoint): Double {
    val north = (b.latitude - a.latitude) * METERS_PER_DEGREE_LATITUDE
    val east = (b.longitude - a.longitude) * METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR * cos(Math.toRadians(a.latitude))
    return hypot(north, east)
}

/** Of [stops], the one a stop selected [at] stands for: the nearest within one stop's spread, or none. */
internal fun selectedStop(stops: List<ShownStop>, at: MapPoint?): ShownStop? = at?.let { point ->
    stops.filter { metersBetween(it.point, point) <= STOP_GROUP_METERS }.minByOrNull { metersBetween(it.point, point) }
}
