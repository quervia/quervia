package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.RoutePill
import de.quervia.app.planner.everyAlong
import de.quervia.app.transit.LineState

/**
 * The pills the map shows as it stands, with [screen] placing a point on it: a pill only on its own leg, where that leg is at
 * least [PillRoom.least] long on the screen or the longest of the legs; the band in the list carries the line otherwise. A
 * cancelled ride's pill stands where its thin stroke shows by itself, [PillRoom.clear] from every ride of the [legs] still to be
 * taken or offered, the nearer the better to where it was meant to stand; where such a ride covers all of it, it has no pill. A
 * pill, apart from one hanging at a stop, stands whole inside [PillRoom.within] with [PillRoom.half] of room around it: one that
 * would stand cut under the status bar or at the map's edge is left out, and a cancelled ride's moves to a spot that is whole.
 */
internal fun pillsOnScreen(pills: List<RoutePill>, legs: List<MapLeg>, screen: (MapPoint) -> Offset, room: PillRoom): List<RoutePill> {
    val (least, clear) = room
    val inside = room.within?.deflate2(room.half)
    fun whole(at: Offset) = inside == null || inside.contains(at)
    val covering by lazy {
        legs.filter { it.look == RouteLook.RIDE || it.look == RouteLook.OFFERED }.flatMap { leg ->
            leg.points.map(
                screen
            ).zipWithNext(::Segment)
        }
    }
    val lengths = pills.map { pill -> pill.leg.map(screen).zipWithNext { a, b -> (b - a).getDistance() }.sum() }
    val longest = lengths.indices.maxByOrNull { lengths[it] }?.takeIf { lengths[it] > 0f }
    return pills.mapIndexedNotNull { i, pill ->
        val length = lengths[i]
        when {
            length < least && i != longest -> null
            pill.atStop -> pill
            pill.state != LineState.CANCELLED -> pill.takeIf { whole(screen(it.at)) }
            else -> {
                // Spots along the leg about half the clearance apart, the one closest to the pill's own place first.
                val meters = pill.leg.zipWithNext(::metersBetween).sum()
                val spots = everyAlong(pill.leg, meters * clear / 2 / length)
                val meant = screen(pill.at)
                spots.map { it to screen(it) }.sortedBy { (it.second - meant).getDistanceSquared() }
                    .firstOrNull { (_, at) -> whole(at) && covering.none { it.distanceTo(at) < clear } }
                    ?.let { pill.copy(at = it.first) }
            }
        }
    }
}

/** The least distance between [point] and this piece of line. */
internal fun Segment.distanceTo(point: Offset): Float {
    val along = to - from
    val squared = along.getDistanceSquared()
    val share = if (squared == 0f) 0f else (((point - from).x * along.x + (point - from).y * along.y) / squared).coerceIn(0f, 1f)
    return (from + along * share - point).getDistance()
}

private fun Rect.deflate2(by: Size) = Rect(left + by.width, top + by.height, right - by.width, bottom - by.height)
