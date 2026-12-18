package de.quervia.app.planner

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.quervia.app.map.Segment
import de.quervia.app.map.distanceTo
import kotlin.math.sign

/**
 * What the inset's hairline runs to and around: the position's [halo], where it ends, and the lines of the [route], with its
 * pills on them, it keeps [room] from but near its end, so it reads as no line of the route and crosses no pill.
 */
internal data class PointerAround(val halo: Offset? = null, val route: List<Segment> = emptyList(), val room: Float = 0f) {
    /** Whether [line] keeps [room] from the route, but over its last two [room]s, where it comes to the route it points at. */
    fun clear(line: Segment): Boolean {
        val length = (line.to - line.from).getDistance()
        if (length <= 2 * room) return true
        val part = Segment(line.from, line.from + (line.to - line.from) * ((length - 2 * room) / length))
        return route.none { it.distanceTo(part) < room }
    }
}

/** The least distance between two pieces of line; none where they cross. */
private fun Segment.distanceTo(other: Segment): Float {
    fun side(a: Offset, b: Offset, c: Offset) = sign((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x))
    val crossing = side(from, to, other.from) * side(from, to, other.to) < 0 &&
        side(other.from, other.to, from) * side(other.from, other.to, to) < 0
    return if (crossing) {
        0f
    } else {
        minOf(
            minOf(distanceTo(other.from), distanceTo(other.to)),
            minOf(other.distanceTo(from), other.distanceTo(to))
        )
    }
}

/**
 * The hairline to an area whose frame is not drawn: from the [card]'s corner nearest the position's halo centre that keeps clear
 * of the route [around] it to the halo's edge, [radius] from its centre; without a position in the area to its [middle] on the map.
 */
internal fun pointerTo(middle: Offset, radius: Float, card: Rect, around: PointerAround): Segment {
    val halo = around.halo
    return card.pointerFrom(halo ?: middle, around) { from ->
        if (halo == null) return@pointerFrom Segment(from, middle)
        val away = from - halo
        val length = away.getDistance()
        Segment(from, if (length <= radius) halo else halo + away * (radius / length))
    }
}

/**
 * The hairline from the [card]'s corner nearest the [frame]'s middle that keeps clear of the route [around] it to the frame's
 * corner nearest that.
 */
internal fun pointerLine(frame: List<Offset>, card: Rect, around: PointerAround = PointerAround()): Segment =
    card.pointerFrom(frame.middle(), around) { from -> Segment(from, frame.minBy { (it - from).getDistanceSquared() }) }

/**
 * The hairline [to] its end from this card's corner nearest [target] whose line keeps clear of the route [around] it and does
 * not run back across the card; from the nearest corner where none does.
 */
private fun Rect.pointerFrom(target: Offset, around: PointerAround, to: (Offset) -> Segment): Segment {
    val lines = listOf(topLeft, topRight, bottomLeft, bottomRight).sortedBy { (it - target).getDistanceSquared() }.map(to)
    val inside = deflate(1f)
    return lines.firstOrNull { line -> !line.crosses(inside) && around.clear(line) } ?: lines.first()
}

private fun List<Offset>.middle() = Offset(map { it.x }.average().toFloat(), map { it.y }.average().toFloat())
