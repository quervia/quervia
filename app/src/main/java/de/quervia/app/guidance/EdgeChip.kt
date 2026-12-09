package de.quervia.app.guidance

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.LineState
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * Where a chip at the map's edge stands, in pixels of the map, and the angle its arrow points at on screen, in degrees clockwise
 * from up: the direction from the middle of the free map to the stop, so a rotated camera turns it as well.
 */
internal data class EdgeSpot(val x: Float, val y: Float, val angle: Float)

/** The map an edge chip stands on: [width] by [height] pixels, covered by [top] and [bottom], the chip kept [margin] inside. */
internal data class EdgeArea(val width: Float, val height: Float, val top: Float, val bottom: Float, val margin: Float)

/**
 * The spot for a target at [x], [y] on screen: null while the target is in view of the free part of [area]; else on its edge,
 * [half] the chip's size inside, along the line from its middle to the target.
 */
internal fun edgeSpot(x: Float, y: Float, area: EdgeArea, half: IntSize): EdgeSpot? {
    val width = area.width
    val height = area.height
    val top = area.top
    val bottom = area.bottom
    val margin = area.margin
    val inside = x in margin..(width - margin) && y in (top + margin)..(height - bottom - margin)
    if (inside) return null
    val cx = width / 2
    val cy = (top + height - bottom) / 2
    val dx = x - cx
    val dy = y - cy
    val reachX = (cx - margin - half.width).coerceAtLeast(0f)
    val reachY = ((height - bottom - top) / 2 - margin - half.height).coerceAtLeast(0f)
    // How far along the line to the target the free part's inner rectangle ends.
    val scale = minOf(if (dx == 0f) Float.MAX_VALUE else reachX / abs(dx), if (dy == 0f) Float.MAX_VALUE else reachY / abs(dy))
    val angle = Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())).toFloat()
    return EdgeSpot(cx + dx * scale, cy + dy * scale, angle)
}

/**
 * The chip at the edge of the [map] naming where the offered ride leaves while that stop is out of view: the offered pill, "ab
 * ‹Haltestelle›", how to get there, and an arrow pointing there. [top] and [bottom]: the map covered by head and foot, in pixels.
 */
@Composable
internal fun EdgeChip(map: MapLibreMap?, chip: EdgeChipView?, top: Float, bottom: Float) {
    map ?: return
    chip ?: return
    var moved by remember { mutableIntStateOf(0) }
    DisposableEffect(map) {
        val listener = MapLibreMap.OnCameraMoveListener { moved++ }
        val idle = MapLibreMap.OnCameraIdleListener { moved++ }
        map.addOnCameraMoveListener(listener)
        map.addOnCameraIdleListener(idle)
        onDispose {
            map.removeOnCameraMoveListener(listener)
            map.removeOnCameraIdleListener(idle)
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    BoxWithConstraints {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        // Every move of the camera places the chip anew.
        val target = remember(moved, chip, width, height) { map.projection.toScreenLocation(LatLng(chip.at.latitude, chip.at.longitude)) }
        val half = IntSize(size.width / 2, size.height / 2)
        val area = EdgeArea(width, height, top, bottom, with(density) { 12.dp.toPx() })
        val spot = edgeSpot(target.x, target.y, area, half) ?: return@BoxWithConstraints
        ChipBody(
            chip,
            spot.angle,
            Modifier.offset { IntOffset((spot.x - half.width).roundToInt(), (spot.y - half.height).roundToInt()) }
                .onSizeChanged { size = it }
        )
    }
}

@Composable
private fun ChipBody(chip: EdgeChipView, angle: Float, modifier: Modifier) {
    val colors = Quervia.colors
    Row(
        modifier.background(colors.surface, RoundedCornerShape(20.dp)).border(1.dp, colors.edge, RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp).testTag("offerChip")
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull("${lineOf(chip.ride)} ${chip.stop}", chip.how).joinToString(", ")
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        RidePill(chip.ride, LineState.OFFERED)
        Text(chip.stop, style = Quervia.type.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
        chip.how?.let { Text(it, style = Quervia.type.bodySmall, color = colors.muted, maxLines = 1) }
        Icon(Glyphs.ChevronUp, contentDescription = null, modifier = Modifier.size(18.dp).rotate(angle).testTag("offerChipArrow"))
    }
}
