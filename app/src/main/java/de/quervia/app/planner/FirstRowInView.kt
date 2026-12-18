package de.quervia.app.planner

import androidx.compose.foundation.ScrollState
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
import de.quervia.app.ui.CutRows
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * In the column beside the map the line with the time scrolls as the first item of the list. At large fonts or when the
 * first connection would be cut, the list opens with the first connection at its top, the
 * time line above it, out of view.
 */
internal class FirstRowInView(private val large: Boolean) {
    val cut = CutRows(whole = large)

    /** Top and bottom of the list's viewport and of its first connection, in window pixels as laid out at the list's top. */
    private var view by mutableStateOf<ClosedFloatingPointRange<Float>?>(null)
    private var row by mutableStateOf<ClosedFloatingPointRange<Float>?>(null)

    /** On the scrolling column, before its scroll modifier. */
    val viewport = Modifier.onGloballyPositioned { view = it.span() }

    /** On the first connection. Measured from its position and size: the window bounds would be cut to the viewport. */
    val first = Modifier.onGloballyPositioned { row = it.span() }

    /**
     * Once for each [request] (what was searched, not each answer to it, so a refresh never moves a list the rider has scrolled),
     * only while the list stands at its top.
     */
    @Composable
    fun Keep(request: Any, scroll: ScrollState) {
        LaunchedEffect(request, large) {
            // The places measured for the list before: a frame later they are those of the list now shown.
            withFrameNanos {}
            val (view, row) = snapshotFlow { view?.let { v -> row?.let { v to it } } }.filterNotNull().first()
            val shift = firstRowShift(view, row, large)
            if (shift > 0 && scroll.value == 0) scroll.scrollTo(shift)
        }
    }
}

private fun androidx.compose.ui.layout.LayoutCoordinates.span(): ClosedFloatingPointRange<Float> =
    positionInWindow().y.let { it..it + size.height }

/** Scroll the time row away for large type or if it leaves the first connection cut. */
internal fun firstRowShift(view: ClosedFloatingPointRange<Float>, row: ClosedFloatingPointRange<Float>, large: Boolean = false): Int =
    if (!large && row.endInclusive <= view.endInclusive) 0 else (row.start - view.start).toInt().coerceAtLeast(0)
