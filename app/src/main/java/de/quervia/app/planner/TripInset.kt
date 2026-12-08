package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import kotlin.math.cos
import kotlin.math.hypot

/** A part of a trip too small to read on the map of the whole trip, shown enlarged in a card labelled „[label]“. */
internal data class TripInset(val label: String, val points: List<MapPoint>)

/**
 * The legs before the first long ride, or else those after the last one, when together they span less than a tenth of the
 * shorter side of the whole trip, which the map frames; null where no ride is that long or the parts are as large as the rest.
 * A ride counts as long when it alone spans at least that tenth.
 */
internal fun TransitConnection.inset(): TripInset? {
    val side = shorterSide(legs.flatMap { it.points }) ?: return null
    val small = side * INSET_SHARE
    val long = legs.indices.filter { !legs[it].walking && diagonal(legs[it].points) >= small }.takeIf { it.isNotEmpty() }
    val parts = long?.let { listOf(legs.take(it.first()) to "Am Start", legs.drop(it.last() + 1) to "Am Ziel") }.orEmpty()
    return parts.firstNotNullOfOrNull { (part, end) ->
        val points = part.flatMap { it.points }
        points.takeIf { it.toSet().size > 1 && diagonal(it) < small }?.let { TripInset(placeOf(part) ?: end, it) }
    }
}

/** „In Köln“ where every stop of [part] begins with the same town, as German stop names do. */
private fun placeOf(part: List<TransitLeg>): String? {
    val names = part.flatMap { listOfNotNull(it.from?.name, it.to?.name) }
    val towns = names.map { it.substringBefore(' ', missingDelimiterValue = "") }.toSet()
    return towns.singleOrNull()?.takeIf { it.isNotEmpty() }?.let { "In $it" }
}

/** The shorter side of the box around [points], in metres; null for fewer than two places. */
private fun shorterSide(points: List<MapPoint>): Double? {
    val (height, width) = sides(points) ?: return null
    return minOf(height, width).takeIf { it > 0.0 } ?: maxOf(height, width).takeIf { it > 0.0 }
}

private fun diagonal(points: List<MapPoint>): Double = sides(points)?.let { (height, width) -> hypot(height, width) } ?: 0.0

private fun sides(points: List<MapPoint>): Pair<Double, Double>? {
    if (points.isEmpty()) return null
    val south = points.minOf { it.latitude }
    val north = points.maxOf { it.latitude }
    val west = points.minOf { it.longitude }
    val east = points.maxOf { it.longitude }
    val middle = Math.toRadians((south + north) / 2)
    return (north - south) * METERS_PER_DEGREE to (east - west) * METERS_PER_DEGREE * cos(middle)
}

private const val INSET_SHARE = 0.1
private const val METERS_PER_DEGREE = 111_320.0
