package de.quervia.app.guidance

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PillGround
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import kotlin.math.roundToInt

/**
 * A break: the warning sign, the ride's pill as cancelled or lost, and its phrase ("schaffst du nicht", "fällt aus"); sign and
 * pill on the phrase's first line. [alone], where the head keeps only this line across, the pill keeps its own size, so the sign
 * and the words keep their room. The phrase stands whole: beside sign and pill in the first of the styles that holds it on one
 * line there (at font scale 1.0 stepping down to [breakLineStyles]), else on a line of its own below them, never with one of its
 * words left alone on a line.
 */
@Composable
internal fun BreakMain(head: GuidanceTop.Break, large: List<TextStyle>, alone: Boolean, modifier: Modifier = Modifier) {
    val styles = if (LocalDensity.current.fontScale <= 1f) breakLineStyles(large) else large
    val measurer = rememberTextMeasurer()
    val tint = Quervia.colors.alarmOnBanner
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (sign, pill) = subcompose(BreakPart.Marks) {
            Icon(Glyphs.Alert, contentDescription = WARNING, tint = tint, modifier = Modifier.size(32.dp))
            RidePill(
                head.ride,
                if (head.cancelled) LineState.CANCELLED else LineState.LOST,
                if (alone) Modifier else Modifier.grown(BREAK_PILL),
                PillGround.BANNER
            )
        }.map { it.measure(loose) }
        val gap = BREAK_GAP.roundToPx()
        val room = constraints.maxWidth - sign.width - pill.width - 2 * gap
        fun oneLine(style: TextStyle, width: Int) =
            measurer.measure(head.words, style, constraints = Constraints(maxWidth = width.coerceAtLeast(0))).takeIf { it.lineCount == 1 }
        // The phrase's layout beside sign and pill, where one style holds it on one line there.
        val beside = if (room > 0) styles.firstNotNullOfOrNull { oneLine(it, room) } else null
        val style = beside?.layoutInput?.style ?: styles.firstOrNull { oneLine(it, constraints.maxWidth) != null } ?: styles.last()
        val words = subcompose(BreakPart.Words) {
            Text(head.words, style = style, modifier = Modifier.testTag("maneuverDistance"))
        }.single().measure(Constraints.fixedWidth(if (beside != null) room else constraints.maxWidth))
        val marks = maxOf(sign.height, pill.height)
        if (beside != null) {
            // Sign and pill on the middle of the phrase's line.
            val first = ((beside.getLineTop(0) + beside.getLineBottom(0)) / 2).roundToInt()
            val wordsTop = maxOf(0, marks / 2 - first)
            val centre = wordsTop + first
            val height = maxOf(wordsTop + words.height, centre + marks / 2)
            layout(constraints.maxWidth, height) {
                sign.place(0, centre - sign.height / 2)
                pill.place(sign.width + gap, centre - pill.height / 2)
                words.place(sign.width + pill.width + 2 * gap, wordsTop)
            }
        } else {
            layout(constraints.maxWidth, marks + words.height) {
                sign.place(0, (marks - sign.height) / 2)
                pill.place(sign.width + gap, (marks - pill.height) / 2)
                words.place(0, marks)
            }
        }
    }
}

private enum class BreakPart { Marks, Words }

/**
 * [large], then the smaller type steps down to `headlineSmall` (24 sp) that it does not hold yet: "schaffst du nicht" stays whole
 * on one line beside sign and pill where a smaller step holds it. Above font scale 1.0 it moves below them instead.
 */
@Composable
private fun breakLineStyles(large: List<TextStyle>): List<TextStyle> {
    val smallest = large.lastOrNull()?.fontSize ?: return large
    val type = Quervia.type
    return large + listOf(type.headline, type.headlineSmall)
        .filter { it.fontSize.value < smallest.value }
        .map { it.copy(fontWeight = FontWeight.Bold) }
}

private const val BREAK_PILL = 1.5f
private val BREAK_GAP = 12.dp
private const val WARNING = "Warnung"

/** Drawn [factor] times as large and taking that room, so the row around it makes way. */
private fun Modifier.grown(factor: Float) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val width = (placeable.width * factor).roundToInt()
    val height = (placeable.height * factor).roundToInt()
    layout(width, height) {
        placeable.placeWithLayer((width - placeable.width) / 2, (height - placeable.height) / 2) {
            scaleX = factor
            scaleY = factor
        }
    }
}
