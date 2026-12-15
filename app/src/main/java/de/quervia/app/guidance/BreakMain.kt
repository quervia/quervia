package de.quervia.app.guidance

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PillGround
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import kotlin.math.roundToInt

/**
 * A break: the warning sign, the ride's pill as cancelled or lost, and the two words; sign and pill on their first line. [alone],
 * where the head keeps only this line across, the pill keeps its own size, so the sign and the words keep their room. At font
 * scale 1.0 the words step down to [breakLineStyles] before one of them is left alone on a second line.
 */
@Composable
internal fun RowScope.BreakMain(head: GuidanceTop.Break, large: List<TextStyle>, words: FirstLine, alone: Boolean) {
    Icon(
        Glyphs.Alert,
        contentDescription = WARNING,
        tint = Quervia.colors.alarmOnBanner,
        modifier = Modifier.size(32.dp).alignBy(FirstLine.Beside)
    )
    RidePill(
        head.ride,
        if (head.cancelled) LineState.CANCELLED else LineState.LOST,
        Modifier.alignBy(FirstLine.Beside).then(if (alone) Modifier else Modifier.grown(BREAK_PILL)),
        PillGround.BANNER
    )
    val styles = if (LocalDensity.current.fontScale <= 1f) breakLineStyles(large) else large
    FirstLineText(head.words, styles, words, Modifier.testTag("maneuverDistance"))
}

/**
 * [large], then its last size in steps of 2 sp down to 24 sp, each with the same line height to size: "schaffst du nicht" stays
 * whole on one line beside sign and pill where a smaller size holds it. Above font scale 1.0 two lines are allowed instead.
 */
internal fun breakLineStyles(large: List<TextStyle>): List<TextStyle> {
    val last = large.lastOrNull()?.takeIf { it.fontSize.isSp } ?: return large
    val size = last.fontSize.value
    val ratio = last.lineHeight.takeIf { it.isSp }?.value?.div(size)
    val steps = generateSequence(size - BREAK_STEP_SP) { it - BREAK_STEP_SP }.takeWhile { it >= BREAK_SMALLEST_SP }
    return large + steps.map { sp -> last.copy(fontSize = sp.sp, lineHeight = ratio?.let { (sp * it).sp } ?: last.lineHeight) }
}

private const val BREAK_PILL = 1.5f
private const val BREAK_STEP_SP = 2f
private const val BREAK_SMALLEST_SP = 24f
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
