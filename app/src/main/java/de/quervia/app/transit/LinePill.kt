package de.quervia.app.transit

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Palette
import de.quervia.app.ui.Quervia

/** What a line's pill says about its ride besides the line, and how TalkBack says it where outline, dash or strike show it. */
internal enum class LineState(val spoken: String?) {
    /** A ride of your trip that is still ahead or running: the only state in line colour. */
    AHEAD(null),

    /** A ride of your trip that is done. */
    BEHIND(null),

    /** A ride the app proposes and you have not taken yet. */
    OFFERED("Vorschlag"),

    /** A ride of your trip you can no longer reach. */
    LOST("nicht mehr erreichbar"),

    /** A cancelled ride. */
    CANCELLED("fällt aus"),

    /** A line named outside your trip: departures, search hits, the place view. */
    NEUTRAL(null)
}

/** What a pill stands on; on the dark grounds of a head the outline states turn light. */
internal enum class PillGround { SURFACE, BANNER, LINE }

/**
 * How a pill is drawn: [fill] and [outline] (none where null), the [outline] [dashed] for an offer, the [number] in its colour and,
 * for a cancelled ride, a [strike] over the number.
 */
internal data class PillLook(
    val fill: Color?,
    val outline: Color?,
    val outlineWidth: Dp,
    val dashed: Boolean,
    val number: Color,
    val strike: Color?
)

/** The state a ride's own data gives it, before the guidance knows where the rider is. */
internal fun TransitLeg.ownState() = if (cancelled) LineState.CANCELLED else LineState.AHEAD

/** A ride the rider will not take: struck as cancelled when the timetable or the live data ([cancelledLive]) say so, else lost. */
internal fun TransitLeg.goneState(cancelledLive: Boolean = false) = if (cancelled || cancelledLive) LineState.CANCELLED else LineState.LOST

/** The pill's look for a line in [colors] in [state] on [ground], in the light or dark design of [palette]. */
internal fun pillLook(colors: LineColors, state: LineState, palette: Palette, ground: PillGround = PillGround.SURFACE): PillLook =
    when (state) {
        LineState.AHEAD -> aheadLook(colors, palette, ground)
        LineState.BEHIND -> PillLook(palette.edge, null, 0.dp, false, palette.text, null)
        LineState.OFFERED -> PillLook(
            mix(palette.surface, colors.background.asColor(), if (palette.dark) OFFER_TINT_DARK else OFFER_TINT_LIGHT),
            offerOutline(colors.background, palette),
            OFFER_OUTLINE,
            dashed = true,
            number = palette.text,
            strike = null
        )
        LineState.LOST, LineState.CANCELLED, LineState.NEUTRAL -> outlinedLook(state, palette, ground)
    }

private fun aheadLook(colors: LineColors, palette: Palette, ground: PillGround): PillLook {
    val line = colors.background.asColor()
    val content = colors.content.asColor()
    return when (ground) {
        // In the head of its own colour the colours swap, so the pill stands out from the head.
        PillGround.LINE -> PillLook(content, null, 0.dp, false, line, null)
        PillGround.BANNER -> PillLook(line, palette.onBannerOutline.takeIf { colors.edgedOn(palette.banner) }, EDGE, false, content, null)
        PillGround.SURFACE -> PillLook(line, palette.edge.takeIf { colors.edged(palette.dark) }, EDGE, false, content, null)
    }
}

/** Lost, cancelled and neutral: no fill, an outline; on a dark head a light outline and a white number. */
private fun outlinedLook(state: LineState, palette: Palette, ground: PillGround): PillLook {
    val onDark = ground != PillGround.SURFACE
    val number = when {
        onDark -> Color.White
        state == LineState.LOST -> palette.muted
        else -> palette.text
    }
    val look = PillLook(null, if (onDark) palette.onBannerOutline else palette.control, OUTLINE, false, number, null)
    return if (state == LineState.CANCELLED) look.copy(strike = number) else look
}

/** What TalkBack says for a pill: the line, and its state where the look carries one. */
internal fun pillSpoken(label: String, state: LineState) = listOfNotNull("Linie $label", state.spoken).joinToString(", ")

/**
 * The one pill for a line wherever a line is named: band, list, trip view, guidance. Fully rounded, at least 30 dp wide, the line's
 * number in the narrow bold cut. A cycled stretch is the ink pill "Rad", grey once it lies behind.
 */
@Composable
internal fun LinePill(
    leg: TransitLeg,
    modifier: Modifier = Modifier,
    state: LineState = leg.ownState(),
    ground: PillGround = PillGround.SURFACE
) {
    val palette = Quervia.colors
    if (leg.cycling) {
        val look = if (state == LineState.BEHIND) {
            pillLook(leg.lineColors(), LineState.BEHIND, palette)
        } else {
            PillLook(palette.text, null, 0.dp, false, palette.surface, null)
        }
        Pill("Rad", look, null, modifier)
    } else {
        Pill(leg.lineLabel, pillLook(leg.lineColors(), state, palette, ground), pillSpoken(leg.lineLabel, state), modifier)
    }
}

/** A pill of [look] with [label]; the tag lets tests read its colours. [spoken] replaces the bare number for TalkBack. */
@Composable
internal fun Pill(label: String, look: PillLook, spoken: String?, modifier: Modifier = Modifier) {
    PillFrame(look, modifier.testTag("lineBadge")) {
        val described = if (spoken != null) Modifier.semantics { contentDescription = spoken } else Modifier
        Text(
            label,
            color = look.number,
            style = Quervia.type.lineNumber,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = described
        )
    }
}

/** The shape of a pill without its number; also the quiet stand-in of a row still being searched. */
@Composable
internal fun PillFrame(look: PillLook, modifier: Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.heightIn(min = 22.dp).widthIn(min = PILL_MIN_WIDTH).drawBehind { drawPill(look) }
            .drawWithContent {
                drawContent()
                // Level over the number, squarely ending 5 dp inside each end of the pill: drawn, not a text decoration,
                // so it sits alike for every label and never leaves the pill.
                look.strike?.let {
                    val inset = STRIKE_INSET.toPx()
                    drawLine(it, Offset(inset, center.y), Offset(size.width - inset, center.y), STRIKE_WIDTH.toPx(), StrokeCap.Butt)
                }
            }
            .padding(horizontal = PILL_PADDING, vertical = 1.dp),
        contentAlignment = Alignment.Center
    ) { content() }
}

private fun DrawScope.drawPill(look: PillLook) {
    val radius = CornerRadius(size.height / 2)
    look.fill?.let { drawRoundRect(it, cornerRadius = radius) }
    look.outline?.let { color ->
        val width = look.outlineWidth.toPx()
        val dash = if (look.dashed) PathEffect.dashPathEffect(floatArrayOf(DASH.toPx(), GAP.toPx())) else null
        drawRoundRect(
            color,
            topLeft = Offset(width / 2, width / 2),
            size = Size(size.width - width, size.height - width),
            cornerRadius = CornerRadius((size.height - width) / 2),
            style = Stroke(width, pathEffect = dash)
        )
    }
}

internal val PILL_MIN_WIDTH = 30.dp
internal val PILL_PADDING = 8.dp
private val EDGE = 1.dp
private val OUTLINE = 1.5.dp
private val OFFER_OUTLINE = 2.dp
private val DASH = 4.dp
private val GAP = 3.dp
private val STRIKE_INSET = 5.dp
private val STRIKE_WIDTH = 1.5.dp
private const val OFFER_TINT_LIGHT = .16f
private const val OFFER_TINT_DARK = .07f
