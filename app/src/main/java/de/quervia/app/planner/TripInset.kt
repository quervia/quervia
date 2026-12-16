package de.quervia.app.planner

import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.map.FIXED_VIEW_PADDING_DP
import de.quervia.app.map.FixedView
import de.quervia.app.map.metersBetween
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import kotlin.math.cos
import kotlin.math.hypot

/**
 * A part of a trip too small to read on the map of the whole trip, shown enlarged in a card labelled „[label]“; at the trip's
 * start with the [walk] to its first stop, which the card shows long enough to read.
 */
internal data class TripInset(val label: String, val points: List<MapPoint>, val walk: List<MapPoint> = emptyList())

/**
 * The legs before the first long ride, or else those after the last one, when together they span less than a twentieth of the
 * longer side of the whole trip, which sets the map's scale; null where no ride is that long or the parts are as large as the rest.
 * A ride counts as long when it alone spans at least that twentieth.
 */
internal fun TransitConnection.inset(): TripInset? {
    val small = longerSide(legs.flatMap { it.points }) * INSET_SHARE
    if (small <= 0.0) return null
    val long = legs.indices.filter { !legs[it].walking && diagonal(legs[it].points) >= small }.takeIf { it.isNotEmpty() }
    val parts = long?.let { listOf(legs.take(it.first()) to "Am Start", legs.drop(it.last() + 1) to "Am Ziel") }.orEmpty()
    return parts.firstNotNullOfOrNull { (part, end) ->
        val points = part.flatMap { it.points }
        val walk = part.firstOrNull()?.takeIf { it.walking && part === parts.first().first }?.points.orEmpty()
        points.takeIf { it.toSet().size > 1 && diagonal(it) < small }?.let { TripInset(placeOf(part) ?: end, it, walk) }
    }
}

/**
 * „In Köln“ where the named stops of [part] all begin with the same town, as German stop names do; a word such as „Am“ in
 * „Am Hof“ is no town, nor is a name of one word.
 */
private fun placeOf(part: List<TransitLeg>): String? {
    val names = part.flatMap { listOfNotNull(it.from?.name, it.to?.name) }.takeIf { it.isNotEmpty() }
    val town = names?.map { it.substringBefore(' ', missingDelimiterValue = "") }?.toSet()?.singleOrNull()
    return town?.takeIf { it.length >= MIN_TOWN && it.first().isUpperCase() && it !in NOT_TOWNS }?.let { "In $it" }
}

/** The longer side of the box around [points], in metres; 0 for fewer than two places. */
private fun longerSide(points: List<MapPoint>): Double = sides(points)?.let { (height, width) -> maxOf(height, width) } ?: 0.0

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

private const val INSET_SHARE = 0.05
private const val MIN_TOWN = 3
private val NOT_TOWNS = setOf("Alte", "Alter", "Altes", "Am", "An", "Auf", "Bei", "Im", "In", "Neue", "Neuer", "Neues", "Zum", "Zur")
private const val METERS_PER_DEGREE = 111_320.0

/**
 * [fixed] in a card of [view] dp, its [walk] from the position to the first stop at least [LEAST_WALK_DP] long: where all its
 * points fitted in leave the walk shorter, the area shrinks around the walk until it is that long, as near their middle as keeps
 * the walk whole in it, and the rides may leave the card at its edge. None where the card leaves its map less than
 * [LEAST_MAP_DP] beside or between title and bottom.
 */
internal fun readable(fixed: FixedView, view: Size, walk: List<MapPoint>): FixedView? {
    val wide = view.width - 2 * FIXED_VIEW_PADDING_DP
    val high = view.height - fixed.top - fixed.bottom
    val walked = if (walk.size >= 2) metersBetween(walk.first(), walk.last()) / METERS_PER_DEGREE else 0.0
    val points = fixed.points
    val south = points.minOf { it.latitude }
    val north = points.maxOf { it.latitude }
    val west = points.minOf { it.longitude }
    val east = points.maxOf { it.longitude }
    val across = cos(Math.toRadians((south + north) / 2))
    // Degrees of latitude per dp of the card, east-west distances counted as on the ground, as the fixed map frames them.
    val perDp = maxOf((east - west) * across / wide, (north - south) / high)
    return when {
        wide < LEAST_MAP_DP || high < LEAST_MAP_DP -> null
        walked <= 0.0 || walked / perDp >= LEAST_WALK_DP -> fixed
        else -> closeIn(fixed, walk, walked / LEAST_WALK_DP, Size(wide, high))
    }
}

/**
 * [fixed] with its area closed in around the [walk] at [target] degrees of latitude per dp, in a map of [room] dp, as near the
 * middle of all its points as keeps the walk whole in it.
 */
private fun closeIn(fixed: FixedView, walk: List<MapPoint>, target: Double, room: Size): FixedView {
    val points = fixed.points
    val south = points.minOf { it.latitude }
    val north = points.maxOf { it.latitude }
    val west = points.minOf { it.longitude }
    val east = points.maxOf { it.longitude }
    val across = cos(Math.toRadians((south + north) / 2))
    val high = room.height
    val wide = room.width
    val halfHigh = target * high / 2
    val halfWide = target * wide / 2 / across

    // The area's middle: the points' own where the walk stays inside, else the nearest that keeps it, else the walk's.
    fun middle(from: Double, to: Double, first: Double, last: Double, half: Double): Double =
        if (last - half <= first + half) ((from + to) / 2).coerceIn(last - half, first + half) else (first + last) / 2
    val lat = middle(south, north, walk.minOf { it.latitude }, walk.maxOf { it.latitude }, halfHigh)
    val lon = middle(west, east, walk.minOf { it.longitude }, walk.maxOf { it.longitude }, halfWide)
    return fixed.copy(points = listOf(MapPoint(lat - halfHigh, lon - halfWide), MapPoint(lat + halfHigh, lon + halfWide)))
}

/**
 * The least length of the first walk in the card, in dp: its stop then stands clear of the position's halo of 20 dp with its ring,
 * and has room for its name.
 */
private const val LEAST_WALK_DP = 28.0

/** The least room the card's map keeps for its points beside and between its title and its bottom, in dp. */
private const val LEAST_MAP_DP = 48f
