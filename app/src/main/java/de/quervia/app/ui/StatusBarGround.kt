package de.quervia.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag

/**
 * Over a map that runs under the status bar: a ground in `surface` as high as the bar, so its clock and icons never stand on the
 * map's names, fading out over 16 dp below it like the scroll edges.
 */
@Composable
internal fun StatusBarGround(modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val bar = WindowInsets.statusBars.getTop(density).toFloat()
    if (bar <= 0f) return
    val color = Quervia.colors.surface
    val fade = with(density) { MORE_BELOW.toPx() }
    Canvas(modifier.fillMaxWidth().height(with(density) { (bar + fade).toDp() }).testTag("statusBarGround")) {
        drawRect(color, size = Size(size.width, bar))
        drawRect(
            Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)), startY = bar, endY = bar + fade),
            Offset(0f, bar),
            Size(size.width, fade)
        )
    }
}
