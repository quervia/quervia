package de.quervia.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.quervia.app.data.Recovery
import de.quervia.app.data.WALK_TOO_FAR
import de.quervia.app.guidance.spokenDuration
import de.quervia.app.guidance.switchDuration
import de.quervia.app.guidance.switchMinutes
import de.quervia.app.guidance.upToLargeFont
import de.quervia.app.planner.PlannerState
import de.quervia.app.transit.TravelMode

/** What a field stands for: its name and the test tag the device tests use. "Öffis" stands for bus and train; TalkBack says so. */
private enum class ModeName(val shown: String, val spoken: String, val tag: String) {
    TRANSIT("Öffis", "Bus und Bahn", "modeTransit"),
    BICYCLE("Rad", "Rad", "modeBicycle"),
    WALK("Zu Fuß", "Zu Fuß", "modeWalk"),
    CAR("Auto", "Auto", "modeCar")
}

private val TravelMode.fieldName get() = when (this) {
    TravelMode.TRANSIT -> ModeName.TRANSIT
    TravelMode.BICYCLE -> ModeName.BICYCLE
    TravelMode.WALK -> ModeName.WALK
    TravelMode.CAR -> ModeName.CAR
}

/**
 * The modes at the thumb, fixed above the system's bottom edge, all as wide: four, or three where the service plans no ways on foot. Each
 * field shows its duration as soon as its answer is there, "…" until then and the reason when unavailable; it stays tappable, and the
 * view then explains why.
 */
@Composable
internal fun ModeSwitch(state: PlannerState, select: (TravelMode) -> Unit, column: Boolean = false) {
    // In the low column the bar keeps close to its fields, and the gesture bar below already gives it its air: the list, and the
    // first steps of a route, keep the height.
    val gestureBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() > 0.dp
    BottomBar {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).navigationBarsPadding()
                .padding(start = 10.dp, end = 10.dp, top = if (column) 4.dp else 8.dp, bottom = if (column && gestureBar) 4.dp else 12.dp)
                .selectableGroup().testTag("modeSwitch"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Short words in a bar stop growing at 1.3, as the system's own bars do: beyond it four durations do not fit side by side.
            CompositionLocalProvider(LocalDensity provides LocalDensity.current.upToLargeFont()) {
                for (mode in state.modes) ModeField(state, mode, select)
            }
        }
    }
}

/**
 * One field of the switch: the mode's name and below it its duration, "…" while its answer is on its way and the reason when
 * unavailable. Always two lines: a reason longer than the field is wide is set smaller instead of taking a third.
 */
@Composable
private fun RowScope.ModeField(state: PlannerState, mode: TravelMode, select: (TravelMode) -> Unit) {
    val name = mode.fieldName
    val colors = Quervia.colors
    val selected = state.mode == mode
    val seconds = state.seconds(mode)
    val loading = state.complete && state.loading(mode)
    val transit = mode == TravelMode.TRANSIT
    val (duration, spoken) = when {
        loading -> "…" to "wird berechnet"
        seconds != null -> switchDuration(seconds, transit) to spokenDuration(switchMinutes(seconds, transit))
        else -> state.missingDuration(mode).let { it to it }
    }
    Column(
        Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).fieldLook(selected, colors)
            .selectable(selected = selected, role = Role.Tab) { select(mode) }.testTag(name.tag)
            // The thick bottom edge of the selected field takes its room from the padding: both are as high.
            .padding(start = 3.dp, end = 3.dp, top = if (selected) 4.dp else 6.dp, bottom = if (selected) 8.dp else 6.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            name.shown,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            color = if (selected) colors.text else colors.muted,
            // Said beside the duration's own words, so a screen reader hears one sentence: „Zu Fuß, 2 Stunden 35 Minuten“.
            modifier = Modifier.semantics { contentDescription = name.spoken }
        )
        val style = MaterialTheme.typography.titleSmall
        Text(
            duration,
            style = style,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(LEAST_REASON.asSp(), style.fontSize, stepSize = REASON_STEP.asSp()),
            textAlign = TextAlign.Center,
            color = colors.text,
            modifier = Modifier.testTag("${name.tag}Duration").semantics { contentDescription = spoken }
        )
    }
}

/** A size that does not grow with the font, for the least a text may shrink to. */
@Composable
private fun Dp.asSp() = with(LocalDensity.current) { toSp() }

private fun PlannerState.missingDuration(mode: TravelMode): String {
    val problem = error(mode)
    return when {
        start == null -> "Start fehlt"
        destination == null -> "Ziel fehlt"
        problem?.message == WALK_TOO_FAR -> "zu weit"
        problem?.recovery == Recovery.RETRY -> "Fehler"
        problem?.recovery == Recovery.CHANGE_MODE -> "entfällt"
        problem?.recovery in setOf(Recovery.CHANGE_START, Recovery.CHANGE_DESTINATION) -> "außerhalb"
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

// "keine Route" in one of four fields on a narrow phone with a large font: still the size of the smallest text of the app.
private val LEAST_REASON = 12.dp
private val REASON_STEP = 0.5.dp

private val FIELD_CORNER = 12.dp
private val SELECTED_EDGE = 2.dp
private val SELECTED_BOTTOM = 5.dp
