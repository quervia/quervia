package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.planner.RoutePill

/**
 * What a pill needs on the screen: [least] pixels of its leg besides it and from the stop where its ride is boarded, [clear]
 * pixels from the rides over a cancelled one's and from the marks of [keepOff] such as the position and the start, off the stops'
 * names, and inside the free map [within] room for its image of [size] with [edge] pixels to spare around it.
 */
internal class PillRoom(
    val least: Float,
    val clear: Float,
    val within: Rect? = null,
    val size: (RoutePill) -> Size = { Size.Zero },
    val edge: Float = 0f,
    val keepOff: KeepOff = KeepOff()
) {
    /** Whether [pill] centred at [at] keeps [clear] from the marks and off the names. */
    fun clearOfMarks(pill: RoutePill, at: Offset): Boolean {
        val box = box(pill, at)
        return keepOff.marks.none { box.distanceTo(it) < clear } && keepOff.names.none { it.overlaps(box) }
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

/** What no pill lies on: the [marks] of "here" and "from here", in pixels, and the [names] of the stops set on the map. */
internal class KeepOff(val marks: List<Offset> = emptyList(), val names: List<Rect> = emptyList())
