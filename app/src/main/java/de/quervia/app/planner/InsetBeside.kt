package de.quervia.app.planner

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.quervia.app.data.MapPoint
import de.quervia.app.map.LABEL_OFFSET
import de.quervia.app.map.LabelSide
import de.quervia.app.map.PlacedName
import de.quervia.app.map.Segment
import de.quervia.app.map.endLabels
import de.quervia.app.map.labelSize

/**
 * The side of the free map the card takes, or null for any corner, the bounding box of the route on the screen, the [names]
 * of the trip's ends beside their rings, which keep a side of their own clear of the card and its line, and the route's [lines]
 * on the screen, which its line keeps clear of.
 */
internal class InsetBeside(
    val side: InsetSide?,
    val route: Rect?,
    val names: List<PlacedName> = emptyList(),
    val lines: List<Segment> = emptyList()
)

/**
 * Where the card of [spot] stands in the [free] map: in a corner on the side it takes [beside] the route (any corner where it
 * takes none), at its margin from the edges, the one farthest from the route's bounding box first. Of those the first that
 * keeps its room clear of every mark (the destination, the pills), leaves every end name a side ([keepsNames]) and does not
 * overlap the [frame]; else the first that keeps the marks and the names clear; else the first that only keeps the marks clear;
 * null where none does.
 */
internal fun insetCorner(
    free: Rect,
    spot: InsetSpot,
    marks: List<Offset>,
    frame: List<Offset>,
    beside: InsetBeside = InsetBeside(null, null)
): Offset? {
    val card = spot.card
    fun clearOfMarks(at: Offset) = Rect(at, card).inflate(spot.room).let { box -> marks.none { box.contains(it) } }
    val framed = frame.takeIf { it.isNotEmpty() }?.let { corners ->
        Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }
    fun clearOfFrame(at: Offset) = framed == null || !Rect(at, card).overlaps(framed)
    fun clearOfNames(at: Offset) =
        keepsNames(Rect(at, card), frame, free, beside.names, PointerAround(route = beside.lines, room = spot.room))
    val corners = cornersOf(free, spot, beside)
    return corners.firstOrNull { clearOfMarks(it) && clearOfNames(it) && clearOfFrame(it) }
        ?: corners.firstOrNull { clearOfMarks(it) && clearOfNames(it) }
        ?: corners.firstOrNull(::clearOfMarks)
}

/** The corners the card of [spot] may take in [free] on its side [beside] the route, the one farthest from the route first. */
private fun cornersOf(free: Rect, spot: InsetSpot, beside: InsetBeside): List<Offset> {
    val card = spot.card
    val left = free.left + spot.margin
    val right = free.right - spot.margin - card.width
    val top = free.top + spot.margin
    val bottom = free.bottom - spot.margin - card.height
    val sided = when (beside.side) {
        InsetSide.LEFT -> listOf(Offset(left, top), Offset(left, bottom))
        InsetSide.TOP -> listOf(Offset(left, top), Offset(right, top))
        null -> listOf(Offset(left, top), Offset(right, top), Offset(left, bottom), Offset(right, bottom))
    }
    val route = beside.route
    return sided.takeIf { right >= left && bottom >= top }.orEmpty()
        .sortedByDescending { at -> route?.let { (Rect(at, card).center - it.center).getDistanceSquared() } ?: 0f }
}

/**
 * Whether every one of [names] keeps a side whole on the [free] map that neither the [card] nor its line to the [frame] touches:
 * the route's names keep clear of both, and a name with no such side would be left out.
 */
internal fun keepsNames(
    card: Rect,
    frame: List<Offset>,
    free: Rect,
    names: List<PlacedName>,
    around: PointerAround = PointerAround()
): Boolean {
    val line = frame.takeIf { it.isNotEmpty() }?.let { pointerLine(it, card, around) }
    return names.all { name ->
        LabelSide.entries.any { side ->
            name.box(side).let { free.holds(it) && !card.overlaps(it) && line?.crosses(it) != true }
        }
    }
}

/** The names of the trip's ends beside their rings on the screen ([screen]), at [textPx], measured as the map sets them. */
internal fun endNames(route: MapRoute, textPx: Float, screen: (MapPoint) -> Offset): List<PlacedName> {
    val regular = Paint().apply { typeface = Typeface.DEFAULT }
    val bold = Paint().apply { typeface = Typeface.DEFAULT_BOLD }
    return route.endLabels.map { PlacedName(screen(it.at), labelSize(it, textPx, regular, bold), LABEL_OFFSET * textPx) }
}

private fun Rect.holds(box: Rect) = box.left >= left && box.top >= top && box.right <= right && box.bottom <= bottom
