package de.quervia.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.switchDuration
import de.quervia.app.planner.LARGE_TYPE
import de.quervia.app.planner.PlannerState
import de.quervia.app.transit.TravelMode

/** One field: its mode, its name, its test tag, and whether name and duration stand side by side ([flat]). */
private data class ModeFieldSpec(val mode: TravelMode, val name: String, val tag: String, val flat: Boolean)

/** The fields of the switch in their fixed order: the mode, its name, and the test tag the device tests use. */
private val ModeFields = listOf(
    Triple(TravelMode.TRANSIT, "Bahn", "modeTransit"),
    Triple(TravelMode.BICYCLE, "Rad", "modeBicycle"),
    Triple(TravelMode.CAR, "Auto", "modeCar")
)

/**
 * The three modes at the thumb, fixed above the system's bottom edge. Each field shows its duration as soon as its answer
 * is there, "…" until then and "–" without a route; it stays tappable, and the view then explains why.
 */
@Composable
internal fun ModeSwitch(state: PlannerState, select: (TravelMode) -> Unit, column: Boolean = false) {
    // In the column the gesture bar below already gives the switch its air; the list keeps the height.
    val gestureBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() > 0.dp
    BottomBar {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).navigationBarsPadding()
                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = if (column && gestureBar) 4.dp else 12.dp)
                .selectableGroup().testTag("modeSwitch"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // In the column at the usual font name and duration stand side by side, so the switch keeps the list its rows.
            val flat = column && LocalDensity.current.fontScale <= LARGE_TYPE
            for ((mode, name, tag) in ModeFields) ModeField(state, ModeFieldSpec(mode, name, tag, flat), select)
        }
    }
}

/**
 * One field of the switch: the mode's name and its duration, "…" while its answer is on its way and "–" without a route. Large
 * fonts wrap "1:32 Std." instead of cutting it; the row grows with the tallest field.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RowScope.ModeField(state: PlannerState, spec: ModeFieldSpec, select: (TravelMode) -> Unit) {
    val (mode, name, tag) = spec
    val colors = Quervia.colors
    val selected = state.mode == mode
    val seconds = state.seconds(mode)
    val loading = state.complete && state.loading(mode)
    val duration = when {
        loading -> "…"
        seconds != null -> switchDuration(seconds, transit = mode == TravelMode.TRANSIT)
        else -> "–"
    }
    val shape = RoundedCornerShape(12.dp)
    FlowRow(
        Modifier.weight(1f).fillMaxHeight().heightIn(min = if (spec.flat) 44.dp else 48.dp).clip(shape)
            .background(if (selected) colors.accent else colors.surface)
            .border(1.dp, if (selected) colors.accent else colors.control, shape)
            .selectable(selected = selected, role = Role.Tab) { select(mode) }.testTag(tag)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
        maxItemsInEachRow = if (spec.flat) 2 else 1
    ) {
        // "Bahn" stands for bus and train; TalkBack says so.
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            color = if (selected) colors.onAccent else colors.muted,
            modifier = if (mode == TravelMode.TRANSIT) Modifier.semantics { contentDescription = "Bus und Bahn" } else Modifier
        )
        Text(
            duration,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            textAlign = TextAlign.Center,
            color = if (selected) colors.onAccent else colors.text,
            modifier = Modifier.testTag("${tag}Duration").semantics {
                if (loading) {
                    contentDescription = "wird berechnet"
                } else if (seconds == null) {
                    contentDescription = "keine Route"
                }
            }
        )
    }
}
