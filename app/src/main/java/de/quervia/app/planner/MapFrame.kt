package de.quervia.app.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.map.MapCover
import de.quervia.app.map.ROUGH_START_ATTRIBUTION
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps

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
     * What of the map the controls cover; null until they are measured. Upright the quick choices cover its top while they are
     * shown, and "Zur Position" stands over the full map only, not over the strip above the connections.
     */
    fun cover(beside: BesideColumn?, listShown: Boolean, chipsShown: Boolean): MapCover? {
        val map = map
        val bottom = listOfNotNull(attributionTop, centerButtonTop.takeIf { beside != null || !listShown }).minOrNull()
        val top = if (beside == null && chipsShown) topControlsEnd else map?.top
        if (map == null || bottom == null || top == null) return null
        val under = maxOf(0f, map.bottom - bottom)
        return if (beside == null) {
            MapCover(maxOf(0f, top - map.top), under)
        } else {
            MapCover(maxOf(0f, beside.statusBar - map.top) + beside.air, under, right = beside.end)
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

/** The map's attribution in its corner, and DB-IP's name where the map shows the city found for the IP address (CC BY 4.0). */
@Composable
internal fun MapAttribution(roughStart: Boolean, modifier: Modifier) {
    val colors = OpenMaps.colors
    Surface(modifier, shape = RoundedCornerShape(6.dp), color = colors.surface.copy(alpha = .9f)) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
            Text(MAP_ATTRIBUTION, fontSize = ATTRIBUTION_SIZE, color = colors.muted)
            if (roughStart) {
                Text(
                    ROUGH_START_ATTRIBUTION,
                    fontSize = ATTRIBUTION_SIZE,
                    color = colors.muted,
                    modifier = Modifier.testTag("roughStartMapAttribution")
                )
            }
        }
    }
}

/** "Zur Position" in the lower corner of the map. */
@Composable
internal fun CenterButton(located: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = OpenMaps.colors
    Surface(
        onClick = onClick,
        modifier = modifier.size(52.dp).testTag("centerOnPosition"),
        shape = RoundedCornerShape(26.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.control)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Glyphs.Locate, contentDescription = "Karte auf meinen Standort", tint = if (located) colors.accent else colors.text)
        }
    }
}
