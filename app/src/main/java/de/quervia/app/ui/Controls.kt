package de.quervia.app.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.switchDuration
import de.quervia.app.planner.PlannerState
import de.quervia.app.transit.TravelMode

/** The column beside the map across: as wide as the phone upright. */
internal val COLUMN_WIDTH = 360.dp

/** Whether the window is wide enough for the column beside the map: the phone across, a tablet, an unfolded phone. */
@Composable
internal fun wideWindow() = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600

/** The height of the map above the list of connections; lower when the phone lies on its side, so the list keeps room. */
@Composable
internal fun mapStrip() = if (landscape()) 96.dp else 160.dp

/** The map over the chosen trip: about 40 % of the screen upright; across as low as the strip, so the trip keeps room. */
@Composable
internal fun tripMap() = if (landscape()) mapStrip() else androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.4f

/** Header, panel and switch share a low screen with the map; across, each of them must leave it room. */
@Composable
internal fun landscape() = androidx.compose.ui.platform.LocalConfiguration.current.run { screenWidthDp > screenHeightDp }

/** A surface fixed to the screen's edge: a hairline separates it from what lies above, no shadow. */
@Composable
internal fun BottomBar(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = OpenMaps.colors.surface, contentColor = OpenMaps.colors.text) {
        Column {
            HorizontalDivider(color = OpenMaps.colors.line)
            content()
        }
    }
}

/**
 * [text] in the first of [styles] it fits in one line with, else in the last: across, the head of the guidance is a size larger
 * where the column has the room, and keeps the size of the upright head where the larger one would break the line.
 */
@Composable
internal fun FittingText(text: String, styles: List<TextStyle>, modifier: Modifier = Modifier) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.layout.BoxWithConstraints {
        val style = styles.firstOrNull {
            measurer.measure(text, it, constraints = androidx.compose.ui.unit.Constraints(maxWidth = constraints.maxWidth)).lineCount == 1
        }
            ?: styles.last()
        Text(text, style = style, modifier = modifier)
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = OpenMaps.colors.surface,
        border = BorderStroke(1.dp, OpenMaps.colors.edge),
        content = content
    )
}

@Composable
internal fun QuickChip(label: String, glyph: ImageVector, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = OpenMaps.colors
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.control),
        modifier = Modifier.heightIn(min = 44.dp).testTag(tag)
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(glyph, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
            Text(label, style = OpenMaps.type.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, color = colors.text)
        }
    }
}

/** The fields of the switch in their fixed order: name, what is read out, and the test tag the device tests use. */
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
    val colors = OpenMaps.colors
    // In the column the gesture bar below already gives the switch its air; the list keeps the height.
    val gestureBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() > 0.dp
    BottomBar {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).navigationBarsPadding()
                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = if (column && gestureBar) 4.dp else 12.dp)
                .selectableGroup().testTag("modeSwitch"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((mode, name, tag) in ModeFields) {
                val selected = state.mode == mode
                val seconds = state.seconds(mode)
                val loading = state.complete && state.loading(mode)
                val duration = when {
                    loading -> "…"
                    seconds != null -> switchDuration(seconds, transit = mode == TravelMode.TRANSIT)
                    else -> "–"
                }
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).clip(shape)
                        .background(if (selected) colors.accent else colors.surface)
                        .border(1.dp, if (selected) colors.accent else colors.control, shape)
                        .selectable(selected = selected, role = Role.Tab) { select(mode) }.testTag(tag)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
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
                    // Large fonts wrap "1:32 Std." instead of cutting it; the row grows with the tallest field.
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
        }
    }
}

@Composable
internal fun FavoriteButton(favorite: Boolean, toggle: () -> Unit) {
    val colors = OpenMaps.colors
    IconButton(
        onClick = toggle,
        modifier = Modifier.testTag("toggleFavorite")
            .semantics { stateDescription = if (favorite) "als Favorit gespeichert" else "kein Favorit" }
    ) {
        Icon(
            if (favorite) Glyphs.StarFilled else Glyphs.Star,
            contentDescription = if (favorite) "Favorit entfernen" else "Ziel merken",
            tint = colors.text,
            modifier = Modifier.size(22.dp)
        )
    }
}
