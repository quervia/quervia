package de.quervia.app.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.guidance.upToLargeFont
import de.quervia.app.map.LocalMapObstacles
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.map.MapCover
import de.quervia.app.map.ROUGH_START_ATTRIBUTION
import de.quervia.app.map.mapObstacle
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia

/**
 * Where the map and the controls over it stand, measured in window pixels, so framing keeps start and destination clear of
 * the controls.
 */
@Stable
internal class MapFrame {
    var map by mutableStateOf<Rect?>(null)
    var topControlsEnd by mutableStateOf<Float?>(null)
    var attributionTop by mutableStateOf<Float?>(null)
    var centerButtonTop by mutableStateOf<Float?>(null)

    /** Where the place sheet begins, while it is open. */
    var placeSheetTop by mutableStateOf<Float?>(null)

    /**
     * What of the map the controls cover; null until they are measured. Upright the quick choices and the notice about walking cover
     * its top while they are shown ([topCovered]), and "Zur Position" stands over the full map only, not over the strip above the
     * connections.
     */
    fun cover(beside: BesideColumn?, listShown: Boolean, topCovered: Boolean): MapCover? {
        val map = map
        val bottom = listOfNotNull(attributionTop, centerButtonTop.takeIf { beside != null || !listShown }).minOrNull()
        val top = if (beside == null && topCovered) topControlsEnd else map?.top
        if (map == null || bottom == null || top == null) return null
        val under = maxOf(0f, map.bottom - bottom)
        return if (beside == null) {
            MapCover(maxOf(0f, top - map.top), under)
        } else {
            MapCover(maxOf(0f, beside.statusBar - map.top) + beside.air, under, right = beside.end, fade = beside.air)
        }
    }

    /**
     * The cover while the place view is open: the map frames the place once it has made room for the place sheet. Beside the
     * column the place view is the column, which never takes the map's room.
     */
    fun placeCover(cover: MapCover?, beside: Boolean): MapCover? =
        cover?.takeIf { beside || placeSheetTop?.let { top -> map?.let { it.bottom <= top + 1f } } == true }
}

/**
 * Across, the map beside the column runs under the status bar and, on its far side, under the navigation buttons: their sizes,
 * and the air framing keeps below the status bar, in pixels.
 */
internal class BesideColumn(val statusBar: Float, val end: Float, val air: Float)

/** The one size DESIGN.md names as set in place instead of a type step: the attribution on the map. */
private val ATTRIBUTION_SIZE = 10.sp

/**
 * The map's attribution in its corner, and DB-IP's name where the map shows the city found for the IP address (CC BY 4.0). Its
 * type grows with the system font only up to [LARGE_FONT], in one line each. Where those lines do not fit the room beside
 * the other controls, or would cover a tenth of the [map] (the strip above the connections), an "i" stands in their place and
 * opens the full text.
 */
@Composable
internal fun MapAttribution(roughStart: Boolean, map: Rect?, modifier: Modifier) {
    val colors = Quervia.colors
    val density = LocalDensity.current
    val capped = density.upToLargeFont()
    val lines = listOfNotNull(MAP_ATTRIBUTION, ROUGH_START_ATTRIBUTION.takeIf { roughStart })
    val measurer = rememberTextMeasurer()
    var open by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier) {
        // Until the map is measured it is not known whether the line covers too much of it: nothing, rather than a line that
        // turns into the "i" a frame later.
        if (map == null) return@BoxWithConstraints
        val style = LocalTextStyle.current.merge(fontSize = ATTRIBUTION_SIZE)
        val sizes = lines.map { measurer.measure(it, style, maxLines = 1, softWrap = false, density = capped).size }
        val (across, up) = with(density) { ATTRIBUTION_INSET.roundToPx() * 2 to ATTRIBUTION_EDGE.roundToPx() * 2 }
        val whole = attributionStands(sizes.maxOf { it.width } + across, sizes.sumOf { it.height } + up, constraints.maxWidth, map)
        CompositionLocalProvider(LocalDensity provides capped) {
            if (whole) {
                Surface(Modifier.testTag("mapAttribution"), shape = RoundedCornerShape(6.dp), color = colors.surface.copy(alpha = .9f)) {
                    Column(Modifier.padding(horizontal = ATTRIBUTION_INSET, vertical = ATTRIBUTION_EDGE)) {
                        Text(MAP_ATTRIBUTION, fontSize = ATTRIBUTION_SIZE, color = colors.muted, maxLines = 1, softWrap = false)
                        if (roughStart) {
                            Text(
                                ROUGH_START_ATTRIBUTION,
                                fontSize = ATTRIBUTION_SIZE,
                                color = colors.muted,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("roughStartMapAttribution")
                            )
                        }
                    }
                }
            } else {
                AttributionButton { open = true }
            }
        }
    }
    if (open) AttributionDialog(lines) { open = false }
}

/** Whether the attribution's lines, [width] by [height] in pixels, stand in one line each in [room] and cover under a tenth of [map]. */
internal fun attributionStands(width: Int, height: Int, room: Int, map: Rect?): Boolean =
    width <= room && (map == null || width.toFloat() * height * ATTRIBUTION_SHARE < map.width * map.height)

/** The "i" in the attribution's place: a small sign, 48 dp to touch. */
@Composable
private fun AttributionButton(onClick: () -> Unit) {
    val colors = Quervia.colors
    Surface(
        onClick = onClick,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("mapAttribution")
            .semantics {
                contentDescription = "Quellen der Karte"
                role = Role.Button
            },
        shape = CircleShape,
        color = colors.surface.copy(alpha = .9f),
        border = BorderStroke(1.dp, colors.edge)
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Text("i", style = Quervia.type.note, fontWeight = FontWeight.Bold, color = colors.muted)
        }
    }
}

@Composable
private fun AttributionDialog(lines: List<String>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quellen der Karte") },
        text = {
            Column(Modifier.testTag("mapAttributionText"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                lines.forEach { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } }
    )
}

private val ATTRIBUTION_INSET = 6.dp
private val ATTRIBUTION_EDGE = 2.dp

/** The attribution covers less than one part in this many of the map. */
private const val ATTRIBUTION_SHARE = 10

/** "Zur Position" in the lower corner of the map. */
@Composable
internal fun CenterButton(located: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = Quervia.colors
    Surface(
        onClick = onClick,
        modifier = modifier.size(52.dp).mapObstacle(LocalMapObstacles.current).testTag("centerOnPosition"),
        shape = RoundedCornerShape(26.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.control)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Glyphs.Locate, contentDescription = "Karte auf meinen Standort", tint = if (located) colors.accent else colors.text)
        }
    }
}
