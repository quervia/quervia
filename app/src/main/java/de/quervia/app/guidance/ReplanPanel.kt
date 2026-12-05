package de.quervia.app.guidance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.TransitConnection
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps

/**
 * A connection that no longer works and the new search for the rest of the way: what went wrong, the search running, the
 * connection taken by itself, or the ones found to take by hand, and what to do when nothing was found. What it says is the
 * [GuidanceView]'s.
 */
@Composable
internal fun ReplanPanel(
    shown: GuidanceMessage.Replan,
    replan: () -> Unit,
    adopt: (TransitConnection) -> Unit,
    dismiss: () -> Unit,
    searchAgain: () -> Unit,
    compact: Boolean = false
) {
    val colors = OpenMaps.colors
    // A problem that is certain, a ride gone or missed, is the heaviest message: on the tint of a warning over the full width, its
    // headline larger than a row; one only foreseen stays on the surface, a step below.
    val certain = shown.certain
    GuidanceBlock(background = if (certain) colors.warnSurface else null) {
        // [compact]: across in a short column the spacing tightens, so the message stands whole below the head.
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = if (compact) 6.dp else 10.dp, bottom = if (compact) 0.dp else 4.dp)) {
            // Nothing found: the block closes with a cross at its top right, its two ways on stand below the message.
            val failed = shown.closable
            // A problem stands in a row of its own below the head, never in it, with "Neu berechnen" beside it.
            if (shown.headline != null || failed) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(end = if (failed) 0.dp else 10.dp, bottom = if (shown.offerReplan) 6.dp else 0.dp)
                ) {
                    Text(
                        shown.headline.orEmpty(),
                        style = if (certain) OpenMaps.type.title else OpenMaps.type.body,
                        fontWeight = FontWeight.SemiBold,
                        color = if (shown.alarm) colors.warn else colors.text,
                        modifier = Modifier.weight(1f).testTag("transitProblem")
                    )
                    if (shown.offerReplan) EdgeButton("Neu berechnen", "replanConnection", onClick = replan)
                    if (failed) {
                        IconButton(onClick = dismiss, modifier = Modifier.size(48.dp).testTag("dismissReplan")) {
                            Icon(Glyphs.Close, contentDescription = "Schließen", tint = colors.text)
                        }
                    }
                }
            }
            when {
                shown.searching -> Text(
                    "Neue Verbindung wird gesucht …",
                    style = OpenMaps.type.bodySmall,
                    color = if (certain) colors.text else colors.muted,
                    modifier = Modifier.padding(vertical = 8.dp).testTag("replanSearching")
                )
                shown.failure != null -> {
                    Text(
                        shown.failure,
                        style = OpenMaps.type.bodySmall,
                        color = colors.text,
                        modifier = Modifier.padding(end = 10.dp).testTag("replanFailure")
                    )
                    // Side by side from the left where both fit, else one below the other over the full width.
                    // Across, where the column is short, they are scrolled into view when the search ends without a connection.
                    val gap = if (compact) 4.dp else 8.dp
                    SideBySideOrStacked(
                        Modifier.fillMaxWidth().padding(top = gap, end = 10.dp, bottom = gap).inViewWhenPlaced(shown.failure)
                    ) {
                        EdgeButton("Erneut suchen", "replanConnection", onClick = replan)
                        EdgeButton("In der Planung suchen", "searchAgain", onClick = searchAgain)
                    }
                }
                else -> {
                    if (shown.othersLabel) {
                        Text(
                            "Andere Verbindungen:",
                            style = OpenMaps.type.note,
                            color = colors.muted,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    shown.options.forEach { option -> ReplanOption(option, adopt) }
                }
            }
            shown.dismiss?.let { label ->
                Row {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = dismiss, modifier = Modifier.testTag("dismissReplan")) { Text(label, color = colors.accent) }
                }
            }
        }
    }
}

/** One connection found: its first ride, its arrival and how it compares with the one followed now. */
@Composable
private fun ReplanOption(option: ReplanChoice, adopt: (TransitConnection) -> Unit) {
    val colors = OpenMaps.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).testTag("replanOption").semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(option.ride, style = OpenMaps.type.bodySmall, fontWeight = FontWeight.Medium)
            Text(option.detail, style = OpenMaps.type.note, color = colors.muted)
        }
        TextButton(
            onClick = { adopt(option.connection) },
            modifier = Modifier.testTag("adoptConnection")
                .semantics { contentDescription = option.spoken }
        ) { Text("Übernehmen", color = colors.accent) }
    }
}
