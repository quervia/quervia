package de.quervia.app.transit

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.NBSP
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import java.time.Instant

/**
 * The bar over the chosen trip: only the way back to the list, with where the trip goes and from where, in the place and
 * height of the route's header.
 */
@Composable
internal fun TripBar(destination: String, start: String, back: () -> Unit) {
    val colors = OpenMaps.colors
    Surface(Modifier.fillMaxWidth().testTag("tripBar"), color = colors.surface, contentColor = colors.text) {
        Column {
            Row(
                Modifier.statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = back, modifier = Modifier.testTag("closeConnection")) {
                    Icon(Glyphs.Back, contentDescription = "Zurück zu den Verbindungen", tint = colors.text)
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 8.dp)) {
                    Text(
                        destination,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("tripTitle").semantics { heading() }
                    )
                    Text(
                        "von $start",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/**
 * The chosen trip below the map: a head in the colours of its first line with the times, the duration and that line, then
 * the vertical line band of all its legs, and "Begleiten" fixed at the bottom edge as in the panel for bicycle and car.
 * A cancelled trip says so and cannot be accompanied.
 */
@Composable
internal fun TripSheet(
    connection: TransitConnection,
    day: Instant?,
    guide: () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    headScrolls: Boolean? = null
) {
    val colors = OpenMaps.colors
    // Across, or with large fonts, a fixed head would leave the band a sliver; there it scrolls away with the band. In the column
    // beside the map head and band always scroll together.
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    // In the column the head keeps the direction to two lines; the band below names it in full beside the line.
    val directionLines = if (headScrolls == true) 2 else 3
    val headScrolls = headScrolls
        ?: (config.screenWidthDp > config.screenHeightDp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f)
    Surface(modifier.fillMaxWidth().testTag("tripView"), color = colors.surface, contentColor = colors.text) {
        Column {
            if (!headScrolls) TripHead(connection, day, directionLines)
            Column(Modifier.weight(1f).verticalScroll(scroll)) {
                if (headScrolls) TripHead(connection, day, directionLines)
                Column(Modifier.padding(horizontal = 16.dp)) { ConnectionWarnings(connection) }
                // The times line up with the head's text.
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp).testTag("legDetails")) {
                    ConnectionTimeline(connection)
                }
            }
            if (!connection.cancelled) {
                Column {
                    HorizontalDivider(color = colors.line)
                    Button(
                        onClick = guide,
                        shape = RoundedCornerShape(26.dp),
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 52.dp).testTag("guideConnection")
                    ) {
                        Icon(Glyphs.Go, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Begleiten", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }
}

/**
 * The head of the trip, in the colours of its first line (pairs from LineColors): a light line colour gets a fine edge, its text
 * is dark. Without a ride, a walk only, it is in the colour of the banner.
 */
@Composable
private fun TripHead(connection: TransitConnection, day: Instant?, directionLines: Int) {
    val colors = OpenMaps.colors
    val first = connection.rides.firstOrNull()
    val line = first?.lineColors()
    val background = line?.background?.asColor() ?: colors.banner
    val content = line?.content?.asColor() ?: Color.White
    val edge = colors.edge.takeIf { line?.edged(colors.dark) == true }
    val struck = if (connection.cancelled) TextDecoration.LineThrough else null
    Column(
        Modifier.fillMaxWidth().background(background).then(if (edge != null) Modifier.border(1.dp, edge) else Modifier)
            .padding(
                horizontal = 16.dp
            ).padding(top = 12.dp, bottom = 14.dp).testTag("tripHead").semantics(mergeDescendants = true) { heading() }
    ) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Marks relate to the requested day, as in the list.
            Text(
                "${clock(connection.departure, day)} – ${clock(connection.arrival, day ?: connection.departure)}",
                color = content,
                style = OpenMaps.type.headlineSmall,
                fontWeight = FontWeight.Bold,
                textDecoration = struck,
                modifier = Modifier.weight(1f).testTag("tripTimes")
            )
            Text(
                minutes(connection.seconds),
                color = content,
                style = OpenMaps.type.time,
                fontWeight = FontWeight.Bold,
                textDecoration = struck,
                modifier = Modifier.testTag("tripDuration")
            )
        }
        // The first line with where it goes; without a ride, how the way is made. Where it leaves from begins the next line, before
        // the transfers and how punctual it runs, so no line of the head begins with a separating dot.
        val ride = first?.let { leg ->
            val vehicle = modeLabel(leg.mode)
            listOfNotNull(
                if (leg.lineLabel == vehicle) vehicle else "$vehicle ${leg.lineLabel}",
                leg.headsign?.let {
                    "Richtung $it"
                }
            ).joinToString(" · ")
        } ?: connection.wayNote()
        // Upright three lines: a long direction ends whole or nearly so, also at large fonts.
        ride?.let {
            Text(
                it.keptBeforeDots(),
                color = content,
                style = OpenMaps.type.body,
                fontWeight = FontWeight.SemiBold,
                maxLines = directionLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp).testTag("tripFirstLine")
            )
        }
        val transfers = when (connection.transfers) {
            0 -> null
            1 -> "1 Umstieg"
            else -> "${connection.transfers} Umstiege"
        }
        // "ab Köln Neumarkt · 1 Umstieg · mit dem Rad", then how punctual it runs; a walk only already said "zu Fuß" above.
        val summary =
            listOfNotNull(
                first?.from?.let { "ab ${it.label(first.mode)}" },
                transfers,
                connection.wayNote().takeIf { first != null },
                connection.punctuality()?.text
            )
        // A delay stands out by its weight: on a line colour, red would be one more line colour.
        val late = connection.punctuality()?.late == true
        if (summary.isNotEmpty()) {
            Text(
                buildAnnotatedString {
                    summary.forEachIndexed { i, part ->
                        if (i > 0) append("$NBSP· ")
                        if (late && i == summary.lastIndex) {
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                append(part.keptBeforeDots())
                            }
                        } else {
                            append(part.keptBeforeDots())
                        }
                    }
                },
                color = content,
                style = OpenMaps.type.bodySmall,
                modifier = Modifier.padding(top = 2.dp).testTag("tripSummary")
            )
        }
    }
}

/**
 * A separating dot never begins a line: the space before it does not break; nor do the spaces in "Gleis 2", "1 Umstieg"
 * and "+26 Min.", so a line breaks only between the parts.
 */
private fun String.keptBeforeDots() = replace(" · ", "$NBSP· ").replace(Unbroken) { it.value.replace(' ', NBSP) }

private val Unbroken = Regex("""Gleis \S|\d+ (Min\.|Umstiege?)""")
