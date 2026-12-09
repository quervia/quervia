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
    val leave by rememberUpdatedState(shown)
    DisposableEffect(Unit) { onDispose { leave(0) } }
    Layout(content, Modifier.onSizeChanged { shown(it.height) }) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = placeables.sumOf { it.height }
        val fits = height <= room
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
