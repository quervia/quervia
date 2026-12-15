package de.quervia.app.place

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.planner.StopBoard
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PILL_MIN_WIDTH
import de.quervia.app.transit.PILL_PADDING
import de.quervia.app.transit.StopLine
import de.quervia.app.transit.pillSpoken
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
    val moreStyle = Quervia.type.note.copy(fontWeight = FontWeight.SemiBold)
    SubcomposeLayout(modifier) { constraints ->
        val free = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = LINE_GAP.roundToPx()
        val widths = lines.map { pillWidth(it.label, measurer, pillStyle, this) }
        val shown = shownWholeLines(widths, gap, constraints.maxWidth) { rest ->
            measurer.measure("+$rest", moreStyle, maxLines = 1, density = this).size.width
        }
        val placed = subcompose(Unit) {
            lines.take(shown).forEach { NeutralPill(it, LineState.NEUTRAL) }
            if (shown < lines.size) MoreLines(lines.drop(shown), moreStyle)
        }.map { it.measure(free) }
        val height = placed.maxOf { it.height }
        layout(constraints.maxWidth, height) {
            var x = 0
            placed.forEach {
                it.place(x, (height - it.height) / 2)
                x += it.width + gap
            }
        }
    }
}

/**
 * How many of the pills of these [widths] stand whole in [room] with [gap] between them; when not all, the label "+n" for the rest,
 * as wide as [moreWidth] says, has to fit after them too.
 */
internal fun shownWholeLines(widths: List<Int>, gap: Int, room: Int, moreWidth: (Int) -> Int): Int {
    fun span(count: Int) = widths.take(count).sum() + gap * maxOf(0, count - 1)
    if (span(widths.size) <= room) return widths.size
    return (widths.size - 1 downTo 1).firstOrNull { count -> span(count) + gap + moreWidth(widths.size - count) <= room } ?: 0
}

/** How wide [Pill] draws [label], for laying out pills before they are composed. */
private fun pillWidth(label: String, measurer: TextMeasurer, style: TextStyle, density: Density): Int = with(density) {
    val number = measurer.measure(label, style, maxLines = 1, softWrap = false, density = density).size.width
    maxOf(PILL_MIN_WIDTH.roundToPx(), number + 2 * PILL_PADDING.roundToPx())
}

@Composable
private fun MoreLines(rest: List<StopLine>, style: TextStyle) {
    Text(
        "+${rest.size}",
        style = style,
        maxLines = 1,
        color = Quervia.colors.muted,
        modifier = Modifier.testTag("stopLinesMore").semantics {
            contentDescription = "weitere: " + rest.joinToString(", ") { pillSpoken(it.label, LineState.NEUTRAL) }
        }
    )
}

private val LINE_GAP = 6.dp
