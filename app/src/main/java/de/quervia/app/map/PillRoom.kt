package de.quervia.app.map

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.planner.RoutePill

/**
 * What a pill needs on the screen: a leg [least] pixels long, [clear] pixels from the rides over a cancelled one's, and inside
 * the free map [within] room for its image of [size] with [edge] pixels to spare around it.
 */
internal class PillRoom(
    val least: Float,
    val clear: Float,
    val within: Rect? = null,
    val size: (RoutePill) -> Size = { Size.Zero },
    val edge: Float = 0f
)
