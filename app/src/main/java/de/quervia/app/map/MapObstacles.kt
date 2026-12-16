package de.quervia.app.map

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement

/**
 * The controls laid over the map that the route's stop names and pills keep clear of, such as the north needle and "Zur
 * Position": where each stands in the window, in pixels, while it is shown.
 */
@Stable
internal class MapObstacles {
    private val boxes = mutableStateMapOf<Any, Rect>()

    /** The controls' boxes on a map whose top left corner lies at [origin] in the window. */
    fun on(origin: Offset): List<Rect> = boxes.values.map { it.translate(-origin) }

    fun put(key: Any, box: Rect) {
        if (boxes[key] != box) boxes[key] = box
    }

    fun remove(key: Any) {
        boxes.remove(key)
    }
}

/** The controls over the screen's map; none where no screen keeps them. */
internal val LocalMapObstacles = staticCompositionLocalOf<MapObstacles?> { null }

/** Counts the control this is put on as one of the [obstacles] on the map, for as long as it is shown. */
internal fun Modifier.mapObstacle(obstacles: MapObstacles?): Modifier =
    if (obstacles == null) this else this then ObstacleElement(obstacles)

private data class ObstacleElement(val obstacles: MapObstacles) : ModifierNodeElement<ObstacleNode>() {
    override fun create() = ObstacleNode(obstacles)

    override fun update(node: ObstacleNode) {
        if (node.obstacles !== obstacles) {
            node.obstacles.remove(node)
            node.obstacles = obstacles
        }
    }
}

private class ObstacleNode(var obstacles: MapObstacles) :
    Modifier.Node(),
    GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) = obstacles.put(this, coordinates.boundsInWindow())

    override fun onDetach() = obstacles.remove(this)
}
