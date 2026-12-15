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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
 * [large], then the smaller type steps down to `headlineSmall` (24 sp) that it does not hold yet: "schaffst du nicht" stays whole
 * on one line beside sign and pill where a smaller step holds it. Above font scale 1.0 two lines are allowed instead.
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
