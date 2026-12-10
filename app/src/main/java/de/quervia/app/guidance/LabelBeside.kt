package de.quervia.app.guidance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * [label] beside [content] on one line. Where the label [labelMayGo], it is left out if the content would not stand on one line
 * beside it: the offered pill already says what the line is.
 */
@Composable
internal fun LabelBeside(labelMayGo: Boolean, label: @Composable () -> Unit, content: @Composable () -> Unit) {
    if (!labelMayGo) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LABEL_GAP)) {
            label()
            content()
        }
        return
    }
    Layout(contents = listOf(label, content)) { (labels, contents), constraints ->
        val width = constraints.maxWidth
        val gap = LABEL_GAP.roundToPx()
        val labelWidth = labels.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        val oneLine = contents.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        val beside = labelWidth + gap + oneLine <= width
        val shownLabels = if (beside) labels.map { it.measure(Constraints(maxWidth = labelWidth)) } else emptyList()
        val start = if (beside) labelWidth + gap else 0
        val shown = contents.map { it.measure(Constraints(minWidth = width - start, maxWidth = width - start)) }
        val height = (shownLabels + shown).maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            shownLabels.forEach { it.place(0, (height - it.height) / 2) }
            shown.forEach { it.place(start, (height - it.height) / 2) }
        }
    }
}

private val LABEL_GAP = 10.dp
