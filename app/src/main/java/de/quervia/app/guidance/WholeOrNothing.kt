package de.quervia.app.guidance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged

/**
 * [content] where it fits whole in [room] pixels, else nothing; [shown] learns the height it takes, and 0 once it leaves, so a
 * height measured before does not keep counting.
 */
@Composable
internal fun WholeOrNothing(room: Int, shown: (Int) -> Unit, content: @Composable () -> Unit) {
    WholeRows(room, shown, leading = 0, content)
}

/**
 * The children of [content] one below the other, as many whole ones from the first as fit in [room] pixels; never one cut. The
 * first [leading] children (a title) stand only with at least one child after them, and all of them only together. [shown] learns
 * the height taken, and 0 once it leaves.
 */
@Composable
internal fun WholeRows(room: Int, shown: (Int) -> Unit, leading: Int, content: @Composable () -> Unit) {
    val leave by rememberUpdatedState(shown)
    DisposableEffect(Unit) { onDispose { leave(0) } }
    Layout(content, Modifier.onSizeChanged { shown(it.height) }) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val count = wholeRows(placeables.map { it.height }, room, leading)
        val placed = placeables.take(count)
        layout(constraints.maxWidth, placed.sumOf { it.height }) {
            var y = 0
            placed.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

/**
 * How many of the rows [heights], from the first, stand whole in [room]: none where the first [leading] would stand without a row
 * after them; with no [leading] all or none.
 */
internal fun wholeRows(heights: List<Int>, room: Int, leading: Int): Int {
    if (leading == 0) return if (heights.sum() <= room) heights.size else 0
    var used = 0
    var count = 0
    for (height in heights) {
        if (used + height > room) break
        used += height
        count++
    }
    return if (count > leading) count else 0
}
