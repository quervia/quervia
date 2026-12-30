package de.quervia.app.planner

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.stepDistanceLabel
import de.quervia.app.guidance.withJunction
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia

/**
 * "Zuerst, ab Start": the first two steps of the route, each with how far from the start, its arrow and what to do. With large
 * type they give way first. They stand in the [room] pixels left in view below their top with their label and at least one
 * whole step, or not at all: never as a label over a row cut by what lies below. [onFoot] the start reads „Losgehen“.
 */
@Composable
internal fun FirstSteps(steps: List<RouteStep>, room: Int = Int.MAX_VALUE, onFoot: Boolean = false) {
    if (steps.isEmpty() || LocalDensity.current.fontScale > LARGE_TYPE) return
    val colors = Quervia.colors
    val at = firstStepPlaces(steps)
    Layout(
        {
            Text("Zuerst, ab Start", style = Quervia.type.label, color = colors.muted, modifier = Modifier.padding(bottom = 4.dp))
            steps.take(FIRST_STEPS).forEachIndexed { i, step ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        at[i],
                        style = Quervia.type.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.widthIn(min = 48.dp)
                    )
                    Icon(Glyphs.turn(step.turn), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(step.withJunction(onFoot), style = Quervia.type.bodySmall, modifier = Modifier.weight(1f))
                }
            }
        },
        Modifier.padding(top = 8.dp).testTag("firstSteps")
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val top = 8.dp.roundToPx()
        val shown = wholeRows(placeables.map { it.height }, room - top)
        val placed = placeables.take(shown)
        layout(constraints.maxWidth, placed.sumOf { it.height }) {
            var y = 0
            placed.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

/**
 * Of a label and its rows, [heights] from the top, how many stand whole in [room]: the label and the rows that fit, or none where
 * not even the label and one row do.
 */
internal fun wholeRows(heights: List<Int>, room: Int): Int {
    val fit = heights.runningFold(0) { sum, height -> sum + height }.drop(1).count { it <= room }
    return if (fit >= 2) fit else 0
}

private const val FIRST_STEPS = 2

/**
 * Where the first steps stand on the way: "Start", then how far from the start. A step's meters lead on from it, so each stands
 * at the meters of the steps before it; one that would stand at "0 m" says nothing.
 */
internal fun firstStepPlaces(steps: List<RouteStep>): List<String> {
    val from = steps.runningFold(0.0) { meters, step -> meters + step.meters }
    return steps.take(FIRST_STEPS).mapIndexed { i, step ->
        if (step.turn == Turn.DEPART) "Start" else stepDistanceLabel(from[i]).orEmpty()
    }
}
