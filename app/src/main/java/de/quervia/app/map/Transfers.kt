package de.quervia.app.map

import de.quervia.app.planner.MapStop
import kotlin.math.floor

/**
 * Whether the transfer at [stop] is drawn as one capsule at [zoom]: while its two stops lie at most [CAPSULE_MAX_DP] apart on the
 * screen they read as one place. Farther apart the capsule would become a broad white bar across the streets, so each stop keeps
 * its own dot and the dotted walk joins them.
 */
internal fun drawnAsCapsule(stop: MapStop, zoom: Double): Boolean {
    val to = stop.transfer?.point ?: return false
    val latitude = (stop.point.latitude + to.latitude) / 2
    return metersBetween(stop.point, to) * pixelsPerMeter(zoom, latitude, 1f) <= CAPSULE_MAX_DP
}

/**
 * Whether the capsule at [stop] is drawn at [zoom] as a ring of its size: one and the same stop, or two stops so close that the
 * map's tiles, cut at whole zoom levels, would drop the line between them and leave the transfer unmarked.
 */
internal fun capsuleAsRing(stop: MapStop, zoom: Double): Boolean {
    val to = stop.transfer?.point ?: return false
    val latitude = (stop.point.latitude + to.latitude) / 2
    return metersBetween(stop.point, to) * pixelsPerMeter(floor(zoom), latitude, 1f) < CAPSULE_LEAST_DP
}

/** The stops drawn as dots at [zoom]: each one boarded or left, and both stops of a transfer too far apart for a capsule. */
internal fun dotStops(stops: List<MapStop>, zoom: Double): List<MapStop> = stops.flatMap { stop ->
    val boarded = stop.transfer
    when {
        boarded == null -> listOf(stop)
        drawnAsCapsule(stop, zoom) -> emptyList()
        else -> listOf(stop.copy(transfer = null), boarded)
    }
}.filter { it.line != null }

/** The transfers drawn as a capsule at [zoom]. */
internal fun capsuleStops(stops: List<MapStop>, zoom: Double): List<MapStop> = stops.filter { drawnAsCapsule(it, zoom) }

/** Two stops this close on the screen, in dp, read as one place. */
internal const val CAPSULE_MAX_DP = 16.0

/** A capsule shorter than this on the screen, in dp, is a ring: it would look the same, and the tiles keep a point. */
internal const val CAPSULE_LEAST_DP = 1.0
