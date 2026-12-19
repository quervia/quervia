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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MINUTES_PER_HOUR
import de.quervia.app.data.Recovery
import de.quervia.app.guidance.spokenDuration
import de.quervia.app.guidance.switchDuration
import de.quervia.app.guidance.switchMinutes
import de.quervia.app.guidance.upToLargeFont
import de.quervia.app.planner.LARGE_TYPE
import de.quervia.app.planner.PlannerState
import de.quervia.app.transit.TravelMode

/** One field: its mode, its name, its test tag, and whether name and duration stand side by side ([flat]). */
private data class ModeFieldSpec(val mode: TravelMode, val name: String, val tag: String, val flat: Boolean, val column: Boolean)

/** The fields of the switch in their fixed order: the mode, its name, and the test tag the device tests use. */
private val ModeFields = listOf(
    Triple(TravelMode.TRANSIT, "Öffis", "modeTransit"),
    Triple(TravelMode.BICYCLE, "Rad", "modeBicycle"),
    Triple(TravelMode.CAR, "Auto", "modeCar")
)

/**
 * The three modes at the thumb, fixed above the system's bottom edge. Each field shows its duration as soon as its answer
 * is there, "…" until then and the reason when unavailable; it stays tappable, and the view then explains why.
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
            val density = LocalDensity.current
            val flat = column && density.fontScale <= LARGE_TYPE
            // Large targets with two short words: in the column above 1.3 they would take a third of its height and leave the
            // list no whole connection, so there they stay at 1.3.
            val fields = if (column) density.upToLargeFont() else density
            CompositionLocalProvider(LocalDensity provides fields) {
                for ((mode, name, tag) in ModeFields) ModeField(state, ModeFieldSpec(mode, name, tag, flat, column), select)
            }
        }
    }
}

/**
 * One field of the switch: the mode's name and its duration, "…" while its answer is on its way and the reason when unavailable. The
 * duration keeps its number with its unit; the row grows with the tallest field.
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
        else -> state.missingDuration(mode)
    }
    FlowRow(
        Modifier.weight(1f).fillMaxHeight().heightIn(min = if (spec.flat) 44.dp else 48.dp).fieldLook(selected, colors)
            .selectable(selected = selected, role = Role.Tab) { select(mode) }.testTag(tag)
            // The thick bottom edge of the selected field takes its room from the padding: both are as high.
            .padding(start = 4.dp, end = 4.dp, top = if (selected) 4.dp else 6.dp, bottom = if (selected) 8.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
        maxItemsInEachRow = if (spec.flat) 2 else 1
    ) {
        // "Öffis" stands for bus and train; TalkBack says so.
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            color = if (selected) colors.text else colors.muted,
            modifier = if (mode == TravelMode.TRANSIT) Modifier.semantics { contentDescription = "Bus und Bahn" } else Modifier
        )
        Text(
            duration,
            style = spec.durationStyle(seconds),
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            textAlign = TextAlign.Center,
            color = colors.text,
            modifier = Modifier.testTag("${tag}Duration").semantics {
                if (loading) {
                    contentDescription = "wird berechnet"
                } else if (seconds == null) {
                    contentDescription = duration
                } else {
                    contentDescription = spokenDuration(switchMinutes(seconds, mode == TravelMode.TRANSIT))
                }
            }
        )
    }
}

// Keep both units on one line in the narrow landscape column, even at the capped font scale.
@Composable
private fun ModeFieldSpec.durationStyle(seconds: Double?): TextStyle {
    val minutes = seconds?.let { switchMinutes(it, mode == TravelMode.TRANSIT) } ?: 0
    val bothUnits = minutes >= MINUTES_PER_HOUR && minutes % MINUTES_PER_HOUR != 0
    return if (column && bothUnits) Quervia.type.label else MaterialTheme.typography.titleSmall
}

private fun PlannerState.missingDuration(mode: TravelMode): String {
    val problem = error(mode)
    return when {
        start == null -> "Start fehlt"
        destination == null -> "Ziel fehlt"
        problem?.recovery == Recovery.RETRY -> "Fehler"
        problem?.recovery == Recovery.CHANGE_MODE -> "entfällt"
        mode == TravelMode.TRANSIT -> "keine Fahrt"
        else -> "keine Route"
    }
}

/** A field's shape: the [selected] one framed in ink, the others on the surface with a thin edge. */
private fun Modifier.fieldLook(selected: Boolean, colors: Palette): Modifier {
    val shape = RoundedCornerShape(FIELD_CORNER)
    return clip(shape).then(
        if (selected) {
            Modifier.selectedFrame(
                colors.ground,
                colors.text
            )
        } else {
            Modifier.background(colors.surface).border(1.dp, colors.control, shape)
        }
    )
}

/**
 * The selected field as a frame in ink, not a second filled black part beside the one filled button of the screen: on [ground],
 * edged 2 dp in [ink] with the bottom edge 5 dp, inside the field's clip.
 */
private fun Modifier.selectedFrame(ground: Color, ink: Color) = background(ground).drawWithContent {
    drawContent()
    val edge = SELECTED_EDGE.toPx()
    val corner = CornerRadius(FIELD_CORNER.toPx() - edge / 2)
    drawRoundRect(ink, Offset(edge / 2, edge / 2), Size(size.width - edge, size.height - edge), corner, Stroke(edge))
    val bottom = SELECTED_BOTTOM.toPx()
    drawRect(ink, Offset(0f, size.height - bottom), Size(size.width, bottom))
}

private val FIELD_CORNER = 12.dp
private val SELECTED_EDGE = 2.dp
private val SELECTED_BOTTOM = 5.dp
