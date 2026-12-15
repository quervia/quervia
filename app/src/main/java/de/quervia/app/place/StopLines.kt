package de.quervia.app.place

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.planner.StopBoard
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PILL_MIN_WIDTH
import de.quervia.app.transit.PILL_PADDING
import de.quervia.app.transit.StopLine
import de.quervia.app.ui.Quervia

/**
 * The stop's lines as neutral pills: line colour is for the trip one takes. The row wraps where it may ([wrap]); in the short
 * column across it keeps one line of whole pills and ends in "+3" for the rest, in the style of the search hit, so the departures
 * keep their room and no pill reads as cut.
 */
@Composable
internal fun StopLines(board: StopBoard, wrap: Boolean = true) {
    val lines = when (board) {
        is StopBoard.Shown -> board.departures.lines
        is StopBoard.Failed -> board.lines
        StopBoard.Loading -> emptyList()
    }
    if (lines.isEmpty()) return
    val modifier = Modifier.padding(top = 10.dp).testTag("stopLines")
    if (wrap) {
        FlowRow(
            modifier,
            horizontalArrangement = Arrangement.spacedBy(LINE_GAP),
            verticalArrangement = Arrangement.spacedBy(LINE_GAP)
        ) { lines.forEach { NeutralPill(it, LineState.NEUTRAL) } }
    } else {
        LinesInOneRow(lines, modifier.fillMaxWidth())
    }
}

/**
 * As many whole pills of [lines] as fit the width, then "+n" for the n left out, which speaks their lines. Widths are measured
 * from the labels before anything is composed, so the pills left out are not in the semantics tree at all.
 */
@Composable
private fun LinesInOneRow(lines: List<StopLine>, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val pillStyle = Quervia.type.lineNumber
    val moreStyle = MORE_STYLE
    val density = LocalDensity.current
    val pillWidths = remember(lines, pillStyle, density) { lines.map { pillWidth(it.label, measurer, pillStyle, density) } }
    // "+n" for every n that can stand there is at most as wide as for all the lines.
    val moreWidth = remember(lines.size, moreStyle, density) {
        measurer.measure("+${lines.size}", moreStyle, maxLines = 1, density = density).size.width
    }
    SubcomposeLayout(modifier) { constraints ->
        val free = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = LINE_GAP.roundToPx()
        val shown = shownWholeLines(pillWidths, gap, constraints.maxWidth, moreWidth)
        val placed = subcompose(Unit) {
            lines.take(shown).forEach { NeutralPill(it, LineState.NEUTRAL) }
            if (shown < lines.size) MoreLines(lines.drop(shown), Modifier.testTag("stopLinesMore"))
        }.map { it.measure(free) }
        val height = placed.maxOf { it.height }
        layout(constraints.maxWidth, height) {
            var x = 0
            placed.forEach {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width + gap
            }
        }
    }
}

/**
 * How many of the pills of these [widths] stand whole in [room] with [gap] between them; when not all, the label "+n" for the rest,
 * [moreWidth] wide, has to fit after them too.
 */
internal fun shownWholeLines(widths: List<Int>, gap: Int, room: Int, moreWidth: Int): Int {
    if (widths.sum() + gap * maxOf(0, widths.size - 1) <= room) return widths.size
    var span = 0
    var shown = 0
    for (width in widths) {
        val next = span + (if (shown > 0) gap else 0) + width
        if (next + gap + moreWidth > room) break
        span = next
        shown++
    }
    return shown
}

/** How wide [Pill] draws [label], for laying out pills before they are composed. */
private fun pillWidth(label: String, measurer: TextMeasurer, style: TextStyle, density: Density): Int = with(density) {
    val number = measurer.measure(label, style, maxLines = 1, softWrap = false, density = density).size.width
    maxOf(PILL_MIN_WIDTH.roundToPx(), number + 2 * PILL_PADDING.roundToPx())
}

private val LINE_GAP = 6.dp
