package de.quervia.app.guidance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import de.quervia.app.planner.wholeRows

/**
 * [content] where it fits whole in [room] pixels, else nothing; [shown] learns the height it takes, and 0 once it leaves, so a
 * height measured before does not keep counting. [missing] learns, after each placement, how many pixels it lacked to stand.
 */
@Composable
internal fun WholeOrNothing(room: Int, shown: (Int) -> Unit, missing: (Int) -> Unit = {}, content: @Composable () -> Unit) {
    val leave by rememberUpdatedState(shown)
    DisposableEffect(Unit) { onDispose { leave(0) } }
    val lacked = remember { IntArray(1) }
    Layout(content, Modifier.onSizeChanged { shown(it.height) }.onPlaced { missing(lacked[0]) }) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = placeables.sumOf { it.height }
        val fits = height <= room
        lacked[0] = if (fits) 0 else height - room
        layout(constraints.maxWidth, if (fits) height else 0) {
            if (fits) {
                var y = 0
                placeables.forEach {
                    it.placeRelative(0, y)
                    y += it.height
                }
            }
        }
    }
}

/**
 * A label and its rows, the children of [content] one below the other: the label with as many whole rows from the first as fit in
 * [room] pixels, never one cut, and nothing where not even the label and one row fit. [shown] learns the height taken, and 0 once
 * it leaves.
 */
@Composable
internal fun WholeRows(room: Int, shown: (Int) -> Unit, content: @Composable () -> Unit) {
    val leave by rememberUpdatedState(shown)
    DisposableEffect(Unit) { onDispose { leave(0) } }
    Layout(content, Modifier.onSizeChanged { shown(it.height) }) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val placed = placeables.take(wholeRows(placeables.map { it.height }, room))
        layout(constraints.maxWidth, placed.sumOf { it.height }) {
            var y = 0
            placed.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}
