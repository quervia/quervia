package de.quervia.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced

/**
 * The rows of a list that scrolls under a fixed footer, so the row its end cuts shows at least half its first line or nothing:
 * never a sliver of its edge, its mark or its padding.
 */
internal class CutRows {
    private class Row(var at: LayoutCoordinates? = null, var firstLine: LayoutCoordinates? = null)

    private val rows = mutableMapOf<Any, Row>()
    private var viewport: LayoutCoordinates? = null

    /** On a row, with its own [key]: the row as a whole. */
    fun Modifier.cutRow(key: Any) = onPlaced { rows.getOrPut(key) { Row() }.at = it }

    /** Where the first line of the row with [key] is placed. */
    fun firstLinePlaced(key: Any, at: LayoutCoordinates) {
        rows.getOrPut(key) { Row() }.firstLine = at
    }

    fun left(key: Any) {
        rows.remove(key)
    }

    /**
     * Where the end of a viewport [height] high is covered from: the top of the row the end cuts where less than half its first
     * line lies above [fade]'s middle; null where no row is cut so.
     */
    fun coverFrom(height: Float, fade: Float): Float? {
        val viewport = viewport?.takeIf { it.isAttached } ?: return null
        return rows.values.mapNotNull { row ->
            val at = row.at?.takeIf { it.isAttached } ?: return@mapNotNull null
            val line = row.firstLine?.takeIf { it.isAttached } ?: return@mapNotNull null
            val top = viewport.localPositionOf(at, Offset.Zero).y
            val middle = viewport.localPositionOf(line, Offset(0f, line.size.height / 2f)).y
            top.takeIf { it < height && middle > height - fade / 2f }
        }.minOrNull()
    }

    /**
     * Over the end of the viewport, while more lies below: the fade of [moreBelow], and where a row is cut to a sliver, [color]
     * over all of it from its top. Goes before the scroll modifier.
     */
    fun Modifier.moreBelowWholeLines(scroll: ScrollState, color: Color) = onPlaced { viewport = it }.drawWithContent {
        drawContent()
        // Read so every step of the scroll draws the end anew.
        scroll.value
        if (!scroll.canScrollForward) return@drawWithContent
        val fade = MORE_BELOW.toPx()
        val cover = coverFrom(size.height, fade)?.coerceAtLeast(0f)
        if (cover != null) {
            drawRect(color, Offset(0f, cover), Size(size.width, size.height - cover))
        } else {
            drawRect(
                Brush.verticalGradient(listOf(color.copy(alpha = 0f), color), startY = size.height - fade, endY = size.height),
                Offset(0f, size.height - fade),
                Size(size.width, fade)
            )
        }
    }
}

/** The rows of the list around, where it keeps its cut rows whole to the first line; null elsewhere. */
internal val LocalCutRows = compositionLocalOf<CutRows?> { null }

/** A key for one row in [LocalCutRows], given up as the row leaves. */
@Composable
internal fun cutRowKey(): Any {
    val rows = LocalCutRows.current
    val key = remember { Any() }
    DisposableEffect(rows) { onDispose { rows?.left(key) } }
    return key
}
