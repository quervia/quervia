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
     * Whether [pill] centred at [at] keeps [clear] from the marks and the halos, [KeepOff.walkClear] from the lines of the [walks],
     * and off the names and the controls.
     */
    fun clearOfMarks(pill: RoutePill, at: Offset, walks: List<Segment>): Boolean {
        val box = box(pill, at)
        return keepOff.marks.none { box.distanceTo(it) < clear } &&
            keepOff.halos.none { box.distanceTo(it) < clear } &&
            (keepOff.names + keepOff.controls).none { it.overlaps(box) } &&
            walks.none { it.distanceTo(box) < keepOff.walkClear }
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
 * the [names] of the stops set on the map, and the [controls] over the map, each grown by its clearance; and the line of every
 * walk, by [walkClear], so the walk's dots stay apart from a pill.
 */
internal class KeepOff(
    val marks: List<Offset> = emptyList(),
    val names: List<Rect> = emptyList(),
    val halos: List<Rect> = emptyList(),
    val controls: List<Rect> = emptyList(),
    val walkClear: Float = 0f,
    val pillsApart: Float = 0f
)
