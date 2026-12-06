package de.quervia.app.transit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Quervia
import java.util.Locale
import kotlin.math.pow

/**
 * The colours a ride is drawn in, as 0xRRGGBB: [background] for its line number, its rail in the timeline and its course on
 * the map, [content] for the line number on it. Rides only; walking stays dotted grey and cycling stays ink.
 */
internal data class LineColors(val background: Int, val content: Int) {
    /**
     * A line colour that would vanish in the surface gets a fine edge: on white a light one such as yellow (below 3:1), in the dark
     * design only a nearly black one (below 1.5:1 to its surface), so the colours of the vehicle types stay without one.
     */
    fun edged(dark: Boolean) = if (dark) contrast(background, DARK_SURFACE) < DARK_EDGE_BELOW else contrast(background, WHITE) < EDGE_BELOW
}

/** The colour of the operator's timetable data where it has one, else that of the vehicle type; the text on it always readable. */
internal fun TransitLeg.lineColors(): LineColors {
    val background = color ?: modeColor(mode, service)
    val content = textColor?.takeIf { contrast(it, background) >= TEXT_CONTRAST } ?: readableOn(background)
    return LineColors(background, content)
}

/** One colour per vehicle type for lines whose data has none; each takes white text at 4.5:1 or more. */
@Suppress("MagicNumber") // The colours themselves.
internal fun modeColor(mode: String, service: String? = null): Int = when (mode) {
    "RAIL" -> when (service) {
        "LONG_DISTANCE" -> 0xA3122A
        "SUBURBAN" -> 0x1F7A3A
        else -> 0x006E7A
    }
    "SUBWAY" -> 0x1456B8
    "TRAM" -> 0xD4007A
    "BUS", "COACH" -> 0x7A3FA0
    "FERRY" -> 0x0A75A3
    else -> 0x5A6068
}

/** White or ink, whichever stands out more on [background]; pure black on mid greys such as #777777, where neither reaches 4.5:1. */
internal fun readableOn(background: Int): Int {
    val better = if (contrast(WHITE, background) >= contrast(INK, background)) WHITE else INK
    return if (contrast(better, background) >= TEXT_CONTRAST) better else BLACK
}

/** WCAG contrast ratio of two 0xRRGGBB colours, from 1 to 21. */
@Suppress("MagicNumber") // The numbers are the WCAG formula.
internal fun contrast(a: Int, b: Int): Double {
    val la = luminance(a)
    val lb = luminance(b)
    return (maxOf(la, lb) + .05) / (minOf(la, lb) + .05)
}

/** WCAG relative luminance of a 0xRRGGBB colour. */
@Suppress("MagicNumber") // The numbers are the WCAG formula.
private fun luminance(rgb: Int): Double {
    fun channel(shift: Int): Double {
        val c = (rgb shr shift and 0xff) / 255.0
        return if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4)
    }
    return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
}

/** "#rrggbb" for map styles and the website; the alpha of an ARGB colour is dropped. */
internal fun Int.cssHex(): String = String.format(Locale.ROOT, "#%06x", this and RGB_MASK)

/** "#rrggbb" as the gateway sends it; anything else is no colour. */
internal fun parseLineColor(value: String?): Int? = value?.trim()?.takeIf { LINE_COLOR.matches(it) }?.substring(1)?.toInt(radix = 16)

private val LINE_COLOR = Regex("#[0-9a-fA-F]{6}")
private const val WHITE = 0xFFFFFF
private const val RGB_MASK = 0xFFFFFF
private const val BLACK = 0x000000

/** The ink of the light design, also on line colours in the dark one. */
private const val INK = 0x111418
private const val TEXT_CONTRAST = 4.5

/** Below this a line colour is hard to tell from white ground (WCAG's 3:1 for shapes). */
private const val EDGE_BELOW = 3.0

/** The surface of the dark design (Theme.kt); its vehicle type colours lie at 2.0 to 3.0:1 to it and need no edge. */
private const val DARK_SURFACE = 0x20252B
private const val DARK_EDGE_BELOW = 1.5

internal fun Int.asColor() = Color(0xff000000.toInt() or this)

/** A line number on its line colour, as on the signs of a network diagram; [edge] outlines a light colour on white. */
@Composable
internal fun LineBadge(label: String, background: Color, content: Color, edge: Color? = null) {
    val shape = RoundedCornerShape(6.dp)
    // The tag comes first so that its bounds are the whole badge with its edge, not only the padded number.
    Box(
        Modifier.testTag(
            "lineBadge"
        ).heightIn(min = 24.dp).background(background, shape).then(if (edge != null) Modifier.border(1.dp, edge, shape) else Modifier)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = content, style = Quervia.type.lineBadge)
    }
}

/** The badge of a ride, in its line colours. */
@Composable
internal fun LineBadge(ride: TransitLeg) {
    val colors = Quervia.colors
    val line = ride.lineColors()
    LineBadge(ride.lineLabel, line.background.asColor(), line.content.asColor(), colors.edge.takeIf { line.edged(colors.dark) })
}
