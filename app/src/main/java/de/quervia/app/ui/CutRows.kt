package de.quervia.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced

/**
 * The rows of a list that scrolls under a fixed footer, so the row its end cuts shows at least half its first line or nothing:
 * never a sliver of its edge, its mark or its padding. [whole]: a row the end cuts at all is not drawn until scrolled to, so no
 * line is cut through its letters; a row higher than the viewport is left to the fade.
 */
internal class CutRows(private val whole: Boolean = false) {
    private class Row(var at: LayoutCoordinates? = null, var firstLine: LayoutCoordinates? = null, var control: Boolean = false)

    private val rows = mutableMapOf<Any, Row>()
    private var viewport: LayoutCoordinates? = null
    private val bounds = mutableMapOf<Any, Pair<Float, Int>>()
    private var moved by mutableIntStateOf(0)

    private fun row(key: Any) = rows.getOrPut(key, ::Row)

    /** On a row, with its own [key]: the row as a whole. */
    fun Modifier.cutRow(key: Any) = onPlaced { placed(key, it) }

    /**
     * On a link or button, with its own [key]: it stands whole above the fade or is covered whole, never half faded, so nothing
     * reads as there but not to be tapped.
     */
    fun Modifier.cutControl(key: Any) = onPlaced {
        row(key).control = true
        placed(key, it)
    }

    /** Where the row with [key] as a whole is placed. */
    fun placed(key: Any, at: LayoutCoordinates) {
        val row = row(key)
        row.at = at
        if (!whole && !row.control) return
        // A row can move or wrap after the last scroll without changing the viewport.
        val view = viewport?.takeIf { it.isAttached && at.isAttached } ?: return
        val extent = view.localPositionOf(at, Offset.Zero).y to at.size.height
        if (bounds.put(key, extent) != extent) moved++
    }

    /** Where the first line of the row with [key] is placed. */
    fun firstLinePlaced(key: Any, at: LayoutCoordinates) {
        row(key).firstLine = at
    }

    fun left(key: Any) {
        rows.remove(key)
        if (bounds.remove(key) != null) moved++
    }

    /**
     * Where the end of a viewport [height] high is covered from: the top of the row the end cuts where less than half its first
     * line lies above [fade]'s middle, or of a control that reaches into the fade; null where no row is cut so.
     */
    private fun coverFrom(height: Float, fade: Float): Float? {
        val viewport = viewport?.takeIf { it.isAttached } ?: return null
        return rows.values.mapNotNull { row ->
            val at = row.at?.takeIf { it.isAttached } ?: return@mapNotNull null
            val top = viewport.localPositionOf(at, Offset.Zero).y
            val bottom = top + at.size.height
            if (row.control) return@mapNotNull top.takeIf { it > 0f && it < height && bottom > height - fade && at.size.height < height }
            if (whole) return@mapNotNull top.takeIf { it > 0f && it < height && bottom > height + 1f && at.size.height < height }
            val line = row.firstLine?.takeIf { it.isAttached } ?: return@mapNotNull null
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
        // Read so every step of the scroll, and a row placed anew, draws the end anew.
        scroll.value
        moved
        if (!scroll.canScrollForward) return@drawWithContent
        val fade = MORE_BELOW.toPx()
        val cover = coverFrom(size.height, fade)?.coerceAtLeast(0f)
        if (cover != null) {
            drawRect(
                color,
                Offset(0f, cover),
                Size(size.width, size.height - cover)
            )
        } else {
            fadeBelow(color, size.height - fade)
        }
    }
}

/** The rows of the list around, where it keeps its cut rows whole to the first line; null elsewhere. */
internal val LocalCutRows = compositionLocalOf<CutRows?> { null }

/** [content] as one row of [LocalCutRows] where there are any. */
@Composable
internal fun CutRow(content: @Composable () -> Unit) {
    val rows = LocalCutRows.current
    if (rows == null) {
        content()
        return
    }
    val key = cutRowKey()
    Box(with(rows) { Modifier.cutRow(key) }) { content() }
}

/** A key for one row in [rows], by default [LocalCutRows], given up as the row leaves. */
@Composable
internal fun cutRowKey(rows: CutRows? = LocalCutRows.current): Any {
    val key = remember { Any() }
    DisposableEffect(rows) { onDispose { rows?.left(key) } }
    return key
}
