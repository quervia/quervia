package de.quervia.app.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import de.quervia.app.guidance.NBSP
import de.quervia.app.map.STOP_DISC
import de.quervia.app.map.STOP_GLYPH
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.LineState
import de.quervia.app.transit.NearStop
import de.quervia.app.transit.Pill
import de.quervia.app.transit.StopLine
import de.quervia.app.transit.modeColor
import de.quervia.app.transit.pillLook
import de.quervia.app.transit.pillSpoken
import de.quervia.app.transit.readableOn
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import kotlin.math.ceil

/** A line of a stop as a pill: neutral, since line colour is for the trip one takes, or struck through when [state] says so. */
@Composable
internal fun NeutralPill(line: StopLine, state: LineState) {
    val background = line.color ?: modeColor(line.mode, line.service)
    val colors = LineColors(background, line.textColor ?: readableOn(background))
    Pill(line.label, pillLook(colors, state, Quervia.colors), pillSpoken(line.label, state))
}

/** At most [most] lines of a stop as neutral pills in a row that wraps, then "+3" for the rest. */
@Composable
internal fun StopLinePills(lines: List<StopLine>, modifier: Modifier = Modifier, most: Int = SHOWN_LINES) {
    if (lines.isEmpty()) return
    FlowRow(
        modifier.testTag("stopLinePills"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        lines.take(most).forEach { NeutralPill(it, LineState.NEUTRAL) }
        if (lines.size > most) {
            MoreLines(lines.drop(most))
        }
    }
}

/** "+3" for the [rest] of a stop's lines left out of a row of pills; it speaks their lines. */
@Composable
internal fun MoreLines(rest: List<StopLine>, modifier: Modifier = Modifier) {
    Text(
        "+${rest.size}",
        style = MORE_STYLE,
        maxLines = 1,
        color = Quervia.colors.muted,
        modifier = modifier.semantics {
            contentDescription = "weitere: " + rest.joinToString(", ") { pillSpoken(it.label, LineState.NEUTRAL) }
        }
    )
}

internal val MORE_STYLE @Composable get() = Quervia.type.note.copy(fontWeight = FontWeight.SemiBold)

/** The sign of a stop as it stands at the street: a green H on a yellow disc with a green edge, as on the map. */
@Composable
internal fun StopSign(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val green = Color(STOP_GLYPH.toColorInt())
    val yellow = Color(STOP_DISC.toColorInt())
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        drawCircle(green, r)
        drawCircle(yellow, r * DISC_SHARE)
        val stroke = r * H_STROKE_SHARE
        val half = r * H_HALF_SHARE
        val c = center
        drawLine(green, Offset(c.x - half * H_WIDTH_SHARE, c.y - half), Offset(c.x - half * H_WIDTH_SHARE, c.y + half), stroke)
        drawLine(green, Offset(c.x + half * H_WIDTH_SHARE, c.y - half), Offset(c.x + half * H_WIDTH_SHARE, c.y + half), stroke)
        drawLine(green, Offset(c.x - half * H_WIDTH_SHARE, c.y), Offset(c.x + half * H_WIDTH_SHARE, c.y), stroke)
    }
}

/** A place's nearest stop: its sign, „Neumarkt · 3 Min. zu Fuß“ and its lines; a tap opens the stop with its departures. */
@Composable
internal fun NearStopRow(stop: NearStop, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "Haltestelle ansehen", role = Role.Button, onClick = open)
            .testTag("nearStop").semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        StopSign()
        Column(Modifier.weight(1f)) {
            JoinedText(
                "${stop.name}$SEP${walkMinutes(stop.meters)}${NBSP}Min. zu Fuß",
                style = Quervia.type.body,
                color = Quervia.colors.text
            )
            StopLinePills(stop.lines, Modifier.padding(top = 4.dp))
        }
        Icon(Glyphs.ChevronRight, contentDescription = null, tint = Quervia.colors.muted, modifier = Modifier.size(18.dp))
    }
}

/** Minutes on foot for [meters] as the crow flies: the way is a little longer, at an easy pace. */
internal fun walkMinutes(meters: Int): Int = ceil(meters * WAY_SHARE / WALK_METERS_PER_MINUTE).toInt().coerceAtLeast(1)

private const val SHOWN_LINES = 4
private const val WAY_SHARE = 1.3
private const val WALK_METERS_PER_MINUTE = 80.0

// The sign of the design in shares of its radius: the yellow disc inside the green edge, the letter's half height, its width
// against that, and its strokes.
private const val DISC_SHARE = .87f
private const val H_HALF_SHARE = .43f
private const val H_WIDTH_SHARE = .67f
private const val H_STROKE_SHARE = .22f
