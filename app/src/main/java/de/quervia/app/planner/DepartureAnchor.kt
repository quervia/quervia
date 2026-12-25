package de.quervia.app.planner

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.planned

/**
 * Where the list of connections is scrolled to, kept while the chosen trip stands in its place, and the departure that stays put
 * when a row joins above it. The column scrolls as a whole. Track row offsets in its content, independent of the current scroll.
 */
internal class DepartureAnchor(val scroll: ScrollState, private val start: MutableIntState) {
    private lateinit var content: LayoutCoordinates
    val origin = Modifier.onPlaced { content = it }

    /** By the connection as it was planned: a row stays the same one while its live state changes. */
    private val bounds = mutableMapOf<TransitConnection, IntRange>()

    /** The list itself scrolled the time controls away to show the first rows whole: this still counts as its top. */
    fun startsHere() {
        start.intValue = scroll.value
    }

    /** At the top a new first departure must stay visible. */
    private fun atTop() = scroll.value == 0 || scroll.value == start.intValue

    /** "Früher" was asked for with the first row in view: its rows are to be seen, not kept above the view. */
    private fun showsEarlier(rows: List<IndexedValue<TransitConnection>>) =
        bounds.values.all { it.first >= scroll.value } && rows.takeWhile { it.value.planned !in bounds }.any { it.index >= 0 }

    /** Below the last row, the footer keeps its place with it. */
    private fun firstInView() = (
        bounds.entries.filter { it.value.last >= scroll.value }.minByOrNull { it.value.first }
            ?: bounds.maxByOrNull { it.value.last }
        )?.key

    /** Rows with a negative index are suggestions, the others connections of a page. */
    fun follow(rows: List<IndexedValue<TransitConnection>>): (TransitConnection) -> Modifier {
        bounds.keys.retainAll(rows.map { it.value.planned }.toSet())
        var anchor = if (atTop() || showsEarlier(rows)) null else firstInView()
        return { connection ->
            Modifier.onPlaced { position ->
                val top = content.localPositionOf(position, Offset.Zero).y.toInt()
                val old = bounds.put(connection.planned, top until top + position.size.height)
                if (connection.planned == anchor && old != null) {
                    anchor = null
                    scroll.dispatchRawDelta((top - old.first).toFloat())
                }
            }
        }
    }
}

@Composable
internal fun rememberDepartureAnchor(): DepartureAnchor {
    val scroll = rememberScrollState()
    val start = rememberSaveable { mutableIntStateOf(0) }
    return remember(scroll, start) { DepartureAnchor(scroll, start) }
}

/** Whether a finger is down on the list, known before a row handles the same touch. */
internal fun Modifier.reportPress(pressed: MutableState<Boolean>) = pointerInput(pressed) {
    awaitPointerEventScope {
        while (true) pressed.value = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
    }
}

/** The last [value] from before the finger went down: a row that moved away under it would lose the tap. */
@Composable
internal fun <T> heldWhile(pressed: State<Boolean>, value: T): T {
    val held = remember { mutableListOf(value) }
    if (!pressed.value) held[0] = value
    return held[0]
}
