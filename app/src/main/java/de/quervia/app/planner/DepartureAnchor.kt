package de.quervia.app.planner

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import de.quervia.app.transit.TransitConnection

/** The column scrolls as a whole. Track row offsets in its content, independent of the current scroll. */
internal class DepartureAnchor(private val scroll: ScrollState) {
    private lateinit var content: LayoutCoordinates
    val origin = Modifier.onPlaced { content = it }
    private val bounds = mutableMapOf<TransitConnection, IntRange>()

    fun follow(rows: List<TransitConnection>): (TransitConnection) -> Modifier {
        bounds.keys.retainAll(rows.toSet())
        val offset = scroll.value
        // Below the last row, keep the footer in place with it. At the top a new first departure must stay visible.
        val visible = bounds.entries.filter { it.value.last >= offset }.minByOrNull { it.value.first }
        var anchor = if (offset == 0) null else (visible ?: bounds.maxByOrNull { it.value.last })?.key
        return { connection ->
            Modifier.onPlaced { position ->
                val top = content.localPositionOf(position, Offset.Zero).y.toInt()
                val old = bounds.put(connection, top until top + position.size.height)
                if (connection == anchor && old != null) {
                    anchor = null
                    scroll.dispatchRawDelta((top - old.first).toFloat())
                }
            }
        }
    }
}
