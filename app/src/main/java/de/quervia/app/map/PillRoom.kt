package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.planner.RoutePill

/**
 * What a pill needs on the screen: [least] pixels of its leg besides it and from the stop where its ride is boarded, [clear]
 * pixels from the rides over a cancelled one's and from the [marks] such as the position and the start, and inside the free map
 * [within] room for its image of [size] with [edge] pixels to spare around it.
 */
internal class PillRoom(
    val least: Float,
    val clear: Float,
    val within: Rect? = null,
    val size: (RoutePill) -> Size = { Size.Zero },
    val edge: Float = 0f,
    val marks: List<Offset> = emptyList()
) {
    /** The box [pill] takes centred at [at]. */
    fun box(pill: RoutePill, at: Offset): Rect =
        size(pill).let { Rect(at.x - it.width / 2, at.y - it.height / 2, at.x + it.width / 2, at.y + it.height / 2) }

    /** Whether [pill] centred at [at] stands whole inside [within] with [edge] around it. */
    fun whole(pill: RoutePill, at: Offset): Boolean {
        val free = within ?: return true
        val size = size(pill)
        val x = size.width / 2 + edge
        val y = size.height / 2 + edge
        return Rect(free.left + x, free.top + y, free.right - x, free.bottom - y).contains(at)
    }
}
