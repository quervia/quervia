package de.quervia.app.planner

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * The time controls scroll with the connections. Keep them in view unless moving them above the viewport
 * makes room for a whole first connection or, at large type, a whole second one.
 */
internal class FirstRowInView(private val large: Boolean) {
    /** Top and bottom of the list's viewport and of its first connection, in window pixels as laid out at the list's top. */
    private var view by mutableStateOf<ClosedFloatingPointRange<Float>?>(null)
    private var row by mutableStateOf<ClosedFloatingPointRange<Float>?>(null)
    private var secondBottom by mutableStateOf<Float?>(null)

    /** On the scrolling column, before its scroll modifier. */
    val viewport = Modifier.onGloballyPositioned { view = it.span() }

    /** Window bounds would be clipped to the viewport, so measure the rows from their positions and sizes. */
    fun Modifier.track(index: Int): Modifier = when {
        index == 0 -> onGloballyPositioned { row = it.span() }
        large && index == 1 -> onGloballyPositioned { secondBottom = it.span().endInclusive }
        else -> this
    }

    /**
     * Once for each search (what was searched, not each answer to it, so a refresh never moves a list the rider has scrolled),
     * only while the list stands at its top.
     */
    @Composable
    fun Keep(state: PlannerState, anchor: DepartureAnchor, count: Int) {
        val request = listOf(state.start, state.destination, state.time, state.regionalOnly)
        LaunchedEffect(request, large) {
            // The places measured for the list before: a frame later they are those of the list now shown.
            withFrameNanos {}
            val (view, row) = snapshotFlow { view?.let { v -> row?.let { v to it } } }.filterNotNull().first()
            val shift = firstRowShift(view, row, secondBottom.takeIf { count > 1 })
            if (shift > 0 && anchor.scroll.value == 0) {
                anchor.scroll.scrollTo(shift)
                anchor.startsHere()
            }
        }
    }
}

private fun androidx.compose.ui.layout.LayoutCoordinates.span(): ClosedFloatingPointRange<Float> =
    positionInWindow().y.let { it..it + size.height }

/** The second row matters only where the list measures it for large type. */
internal fun firstRowShift(view: ClosedFloatingPointRange<Float>, row: ClosedFloatingPointRange<Float>, secondBottom: Float? = null): Int {
    val bottom = if (row.endInclusive > view.endInclusive) row.endInclusive else secondBottom ?: return 0
    val shift = (row.start - view.start).toInt().coerceAtLeast(0)
    return if (bottom > view.endInclusive && bottom - shift <= view.endInclusive) shift else 0
}
