package de.quervia.app.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Quervia
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap

/**
 * The north needle over a [map] that is turned: a disc with a needle that always points north, its north half in ink. It stands
 * while the map's bearing is more than [NEEDLE_LEAST_DEGREES] from north and fades over [NEEDLE_FADE_MS]. A tap turns the map
 * north-up after [onNorth], which ends following the rider, as a finger on the map does.
 */
@Composable
internal fun NorthNeedle(map: MapLibreMap?, onNorth: () -> Unit, modifier: Modifier = Modifier) {
    // The bearing of every frame is read only where the needle is drawn, so a turning map redraws it without composing it anew;
    // whether it stands changes only at the threshold, and what it tells TalkBack only when the camera rests.
    var bearing by remember(map) { mutableDoubleStateOf(map?.cameraPosition?.bearing ?: 0.0) }
    var rested by remember(map) { mutableDoubleStateOf(bearing) }
    val shown by remember(map) { derivedStateOf { turnedFromNorth(bearing) } }
    val latestOnNorth by rememberUpdatedState(onNorth)
    DisposableEffect(map) {
        val loaded = map ?: return@DisposableEffect onDispose {}
        val moved = MapLibreMap.OnCameraMoveListener { bearing = loaded.cameraPosition.bearing }
        val rests = MapLibreMap.OnCameraIdleListener {
            bearing = loaded.cameraPosition.bearing
            rested = bearing
        }
        loaded.addOnCameraMoveListener(moved)
        loaded.addOnCameraIdleListener(rests)
        bearing = loaded.cameraPosition.bearing
        rested = bearing
        onDispose {
            loaded.removeOnCameraMoveListener(moved)
            loaded.removeOnCameraIdleListener(rests)
        }
    }
    val colors = Quervia.colors
    AnimatedVisibility(
        shown,
        modifier,
        enter = fadeIn(tween(NEEDLE_FADE_MS)),
        exit = fadeOut(tween(NEEDLE_FADE_MS))
    ) {
        Surface(
            onClick = {
                latestOnNorth()
                map?.animateCamera(CameraUpdateFactory.bearingTo(0.0), NEEDLE_TURN_MS)
            },
            modifier = Modifier.size(NEEDLE_SIZE).mapObstacle(LocalMapObstacles.current).testTag("northNeedle").semantics {
                contentDescription = "Karte nach Norden drehen"
                role = Role.Button
                needleTurn = -rested.toFloat()
            },
            shape = CircleShape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.edge)
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val half = 12.dp.toPx()
                val wide = 4.dp.toPx()
                val c = center
                rotate(-bearing.toFloat(), c) {
                    drawPath(needleHalf(c, c.copy(y = c.y - half), wide), colors.text)
                    drawPath(needleHalf(c, c.copy(y = c.y + half), wide), colors.edge)
                }
            }
        }
    }
}

/**
 * The [NorthNeedle] in the upper corner of a map away from the column, 12 dp below the [top] and inside the [right] that cover
 * the map, in pixels, where they are known; below a [card] on the map that would cover it there.
 */
@Composable
internal fun NeedleInCorner(map: MapLibreMap?, top: Float?, right: Float?, card: Rect? = null, onNorth: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = constraints.maxWidth.toFloat()
        val box = needleBox(width, top ?: 0f, right ?: 0f, density)
        val below = card?.takeIf { it.overlaps(box) }?.bottom ?: top ?: 0f
        val padding = with(density) { Modifier.padding(top = below.toDp() + NEEDLE_MARGIN, end = (right ?: 0f).toDp() + NEEDLE_MARGIN) }
        NorthNeedle(map, onNorth, Modifier.align(Alignment.TopEnd).then(padding))
    }
}

/**
 * Where [NeedleInCorner] stands on a map [width] pixels wide, covered by [top] and [right], in pixels: what an edge chip keeps
 * clear of, whether the needle shows or not, so the chip does not jump when the map turns.
 */
internal fun needleBox(width: Float, top: Float, right: Float, density: Density): Rect = with(density) {
    val margin = NEEDLE_MARGIN.toPx()
    val size = NEEDLE_SIZE.toPx()
    Rect(width - right - margin - size, top + margin, width - right - margin, top + margin + size)
}

/** One half of the needle: a slim triangle from its middle at [center] to its [tip], [wide] across at the middle. */
private fun needleHalf(center: Offset, tip: Offset, wide: Float) = Path().apply {
    moveTo(tip.x, tip.y)
    lineTo(center.x - wide / 2, center.y)
    lineTo(center.x + wide / 2, center.y)
    close()
}

/** Whether a map at [bearing], in degrees, is turned far enough from north to show the needle. */
internal fun turnedFromNorth(bearing: Double): Boolean = degreesOffNorth(bearing) > NEEDLE_LEAST_DEGREES

/** How far [bearing], in degrees, is from north either way: 0 to 180. */
internal fun degreesOffNorth(bearing: Double): Double {
    val off = ((bearing % FULL_CIRCLE) + FULL_CIRCLE) % FULL_CIRCLE
    return minOf(off, FULL_CIRCLE - off)
}

/** How far the needle is turned on the screen, in degrees clockwise: minus the map's bearing, for tests. */
internal val NeedleTurn = SemanticsPropertyKey<Float>("NeedleTurn")
private var SemanticsPropertyReceiver.needleTurn by NeedleTurn

private val NEEDLE_MARGIN = 12.dp
private val NEEDLE_SIZE = 40.dp
private const val FULL_CIRCLE = 360.0
private const val NEEDLE_LEAST_DEGREES = 5.0
private const val NEEDLE_FADE_MS = 150
private const val NEEDLE_TURN_MS = 300
