package de.quervia.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * Over the end of a scrolling column a fade of 24 dp to [color] while more lies below, so a row cut by the button or bar under
 * it reads as "more below", not as a broken layout. Goes before the scroll modifier, so it lies over the viewport.
 */
internal fun Modifier.moreBelow(scroll: ScrollState, color: Color) = moreBelowFrom(scroll, color) { 0f }

/**
 * [moreBelow] that never starts above [from], in pixels from the top of the content: what lies above it, such as a head's first
 * line of words, stays at full strength; the fade gets shorter instead, down to none.
 */
internal fun Modifier.moreBelowFrom(scroll: ScrollState, color: Color, from: () -> Float) = drawWithContent {
    drawContent()
    if (scroll.canScrollForward) {
        val usual = size.height - MORE_BELOW.toPx()
        // The scroll is read only where [from] can lie below the usual start, so other columns do not draw at every step.
        val least = from()
        fadeBelow(color, if (least <= usual) usual else maxOf(usual, least - scroll.value))
    }
}

/** A fade to [color] from [start] down to the end, where it is full. */
internal fun DrawScope.fadeBelow(color: Color, start: Float) {
    if (start >= size.height) return
    drawRect(
        Brush.verticalGradient(listOf(color.copy(alpha = 0f), color), startY = start, endY = size.height),
        Offset(0f, start),
        Size(size.width, size.height - start)
    )
}

/** The fade over content that scrolls on under a fixed footer, button or bar. */
internal val MORE_BELOW = 24.dp

/** The fade at the top of what has scrolled on, and under the status bar. */
internal val MORE_ABOVE = 16.dp

/** As wide as [MORE_BELOW]: a chip cut at the side has to read as "more this way" at a glance, at every font scale. */
internal val MORE_SIDEWAYS = 24.dp

/** Over both ends of a scrolling column a fade to [color] where more lies beyond that end. */
internal fun Modifier.moreBothWays(scroll: ScrollState, color: Color) = moreAbove(scroll, color).moreBelow(scroll, color)

/** Over the top of a scrolling column a fade of 16 dp to [color] where more lies above. Goes before the scroll modifier. */
internal fun Modifier.moreAbove(scroll: ScrollState, color: Color) = drawWithContent {
    drawContent()
    if (scroll.canScrollBackward) {
        val fade = MORE_ABOVE.toPx()
        drawRect(
            Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)), startY = 0f, endY = fade),
            Offset.Zero,
            Size(size.width, fade)
        )
    }
}

/**
 * The same fade for a row over a background that is not one colour, such as the map: the end of the row is made transparent while
 * more lies after it. Goes before the scroll modifier.
 */
internal fun Modifier.fadeAfter(scroll: ScrollState) = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
    drawContent()
    if (scroll.canScrollForward) {
        val fade = MORE_SIDEWAYS.toPx()
        drawRect(
            Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = size.width - fade, endX = size.width),
            blendMode = BlendMode.DstOut
        )
    }
}

/**
 * The same at the end of a row that scrolls sideways: a fade of 24 dp to [color] while more lies after it, so a field or pill cut
 * at the edge reads as "more", not as cut hard. Goes before the scroll modifier.
 */
internal fun Modifier.moreAfter(scroll: ScrollState, color: Color) = drawWithContent {
    drawContent()
    if (scroll.canScrollForward) {
        val fade = MORE_SIDEWAYS.toPx()
        drawRect(
            Brush.horizontalGradient(listOf(color.copy(alpha = 0f), color), startX = size.width - fade, endX = size.width),
            Offset(size.width - fade, 0f),
            Size(fade, size.height)
        )
    }
}
