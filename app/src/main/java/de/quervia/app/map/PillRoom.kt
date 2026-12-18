package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.planner.RoutePill

/**
 * What a pill needs on the screen: [least] pixels of its leg besides it and from the stop where its ride is boarded, [clear]
 * pixels from the rides over a cancelled one's and from the marks and halos of [keepOff] such as the vehicle, the start and the
 * position with its halo, off the stops' names and the controls over the map, and inside the free map [within] room for its image
 * of [size] with [edge] pixels to spare around it; [apart] pixels between its box and another pill's.
 */
internal class PillRoom(
    val least: Float,
    val clear: Float,
    val within: Rect? = null,
    val size: (RoutePill) -> Size = { Size.Zero },
    val edge: Float = 0f,
    val keepOff: KeepOff = KeepOff()
) {
    /**
     * Whether [pill] centred at [at] keeps [clear] from the marks and the halos, [KeepOff.walkClear] from the lines of the [walks]
     * and the [KeepOff.lines] over the map, and off the names, controls and cards ([KeepOff.covers]).
     */
    fun clearOfMarks(pill: RoutePill, at: Offset, walks: List<Segment>): Boolean {
        val box = box(pill, at)
        fun tooClose(line: Segment) = line.distanceTo(box) < keepOff.walkClear
        return keepOff.marks.none { box.distanceTo(it) < clear } &&
            keepOff.halos.none { box.distanceTo(it) < clear } &&
            keepOff.covers.none { it.overlaps(box) } &&
            walks.none(::tooClose) &&
            keepOff.lines.none(::tooClose)
    }

    /** The box [pill] takes centred at [at]. */
    fun box(pill: RoutePill, at: Offset): Rect =
        size(pill).let { Rect(at.x - it.width / 2, at.y - it.height / 2, at.x + it.width / 2, at.y + it.height / 2) }

    /** Whether [pill] centred at [at] stands whole inside [within] with [edge] around it. */
    fun whole(pill: RoutePill, at: Offset): Boolean {
        val free = within ?: return true
        val box = box(pill, at).inflate(edge)
        return box.left >= free.left && box.top >= free.top && box.right <= free.right && box.bottom <= free.bottom
    }
}

/**
 * What no pill lies on, in pixels: the [marks] of "here" and "from here" and the [halos] around them, measured from their edge,
 * what [covers] the map, each grown by its clearance: the names of the stops set on it, the controls and a card laid over it;
 * and the line of every walk and the [lines] drawn over the map, such as a card's hairline, by [walkClear], so the walk's dots
 * stay apart from a pill and a hairline does not run across one.
 */
internal class KeepOff(
    val marks: List<Offset> = emptyList(),
    val halos: List<Rect> = emptyList(),
    val covers: List<Rect> = emptyList(),
    val walkClear: Float = 0f,
    val pillsApart: Float = 0f,
    val lines: List<Segment> = emptyList()
)
