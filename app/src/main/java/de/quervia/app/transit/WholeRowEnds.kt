package de.quervia.app.transit

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import de.quervia.app.ui.MORE_BELOW

/**
 * The rows of a course scrolling in a viewport, so the fade over its end starts below the last row that stands whole in it, not
 * through the letters of a row the end cuts.
 */
internal class WholeRowEnds : CourseRows {
    /** Called whenever the viewport or a row is placed. */
    var onLayout: () -> Unit = {}

    private val rows = mutableMapOf<Any, LayoutCoordinates>()
    private var viewport: LayoutCoordinates? = null

    override fun placed(row: Any, at: LayoutCoordinates) {
        rows[row] = at
        onLayout()
    }

    override fun left(row: Any) {
        rows.remove(row)
        onLayout()
    }

    override fun here(at: LayoutCoordinates, below: Float) = Unit

    /** Where the last row whole in the viewport, [height] high, ends; null where none does. */
    fun lastWholeEnd(height: Float): Float? {
        val viewport = viewport?.takeIf { it.isAttached } ?: return null
        return rows.values.filter { it.isAttached }
            .map { viewport.localPositionOf(it, Offset(0f, it.size.height.toFloat())).y }
            .filter { it > 0f && it <= height + 1f }
            .maxOrNull()
    }

    /**
     * How much height the viewport has beyond the end of its first [count] rows, from the top of the course, negative where they
     * do not fit whole; null before the rows stand. With fewer rows, the last one counts.
     */
    fun spareAfter(count: Int, scrolled: Int): Float? {
        val viewport = viewport?.takeIf { it.isAttached } ?: return null
        val ends = rows.values.filter { it.isAttached }
            .map { viewport.localPositionOf(it, Offset(0f, it.size.height.toFloat())).y + scrolled }
            .sorted()
        return ends.getOrNull(minOf(count, ends.size) - 1)?.let { viewport.size.height - it }
    }

    /**
     * Over the end of the viewport, while more lies below: a fade of 16 dp to [color] from the end of the last whole row, and
     * [color] below it, so a row the end cuts never shows cut through its letters. Goes before the scroll modifier.
     */
    fun Modifier.fadeBelowWholeRows(scroll: ScrollState, color: Color) = onPlaced {
        viewport = it
        onLayout()
    }.drawWithContent {
        drawContent()
        if (scroll.canScrollForward) {
            val fade = MORE_BELOW.toPx()
            val start = lastWholeEnd(size.height)?.coerceAtMost(size.height - fade) ?: (size.height - fade)
            drawRect(
                Brush.verticalGradient(listOf(color.copy(alpha = 0f), color), startY = start, endY = start + fade),
                Offset(0f, start),
                Size(size.width, fade)
            )
            if (start + fade < size.height) drawRect(color, Offset(0f, start + fade), Size(size.width, size.height - start - fade))
        }
    }
}
