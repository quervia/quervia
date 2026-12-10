package de.quervia.app.guidance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PillGround
import de.quervia.app.ui.FittingText
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import kotlin.math.roundToInt

/** A break: the warning sign ([sign]), the only one in the app, the ride's pill as cancelled or lost, and the two words. */
@Composable
internal fun BreakMain(head: GuidanceTop.Break, large: List<TextStyle>, sign: Boolean) {
    if (sign) Icon(Glyphs.Alert, contentDescription = WARNING, tint = Quervia.colors.alarmOnBanner, modifier = Modifier.size(32.dp))
    // Without the sign TalkBack still says it first, from around the pill: an empty part of its own would take the row's spacing.
    Box(if (sign) Modifier else Modifier.semantics { contentDescription = WARNING }) {
        RidePill(head.ride, if (head.cancelled) LineState.CANCELLED else LineState.LOST, Modifier.grown(BREAK_PILL), PillGround.BANNER)
    }
    FittingText(head.words, large, Modifier.testTag("maneuverDistance"))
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
