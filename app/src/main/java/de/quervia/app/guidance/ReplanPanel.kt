package de.quervia.app.guidance

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.LinePill
import de.quervia.app.transit.LineState
import de.quervia.app.transit.TransitConnection
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia

/**
 * What went wrong with the connection, or that it arrives later, and what to do about it; [compact] spacing across where it
 * would be cut short, and what an offer gives up ([giveWay]) where even that is not enough.
 */
@Composable
internal fun GuidanceMessageBlock(guidance: GuidanceScreen, compact: Boolean, giveWay: OfferGiveWay = OfferGiveWay.NONE) {
    val actions = guidance.actions
    val shown = guidance.guide.message
    val layout = guidance.layout
    val adopt = { connection: TransitConnection ->
        layout.closeOthers()
        actions.adopt(connection)
    }
    when (shown) {
        is GuidanceMessage.Replan -> ReplanPanel(shown, actions.replan, actions.dismissReplan, actions.searchAgain, compact = compact)
        is GuidanceMessage.Delay -> DelayRow(shown.seconds, searching = false, replan = actions.replan)
        is GuidanceMessage.Offer -> OfferPanel(
            shown.offer,
            layout.othersOpen(shown.offer),
            adopt,
            actions.dismissReplan,
            compact,
            giveWay
        )
        is GuidanceMessage.Stranded -> StrandedPanel(shown.failure, compact)
        null -> Unit
    }
}

/**
 * A connection that no longer works and the new search for the rest of the way: what went wrong, the search running, and what
 * to do when nothing was found. What it says is the
 * [GuidanceView]'s.
 */
@Composable
internal fun ReplanPanel(
    shown: GuidanceMessage.Replan,
    replan: () -> Unit,
    dismiss: () -> Unit,
    searchAgain: () -> Unit,
    compact: Boolean = false
) {
    val colors = Quervia.colors
    // A break stands in the head on the banner; below it, on the surface, only the search for its replacement.
    GuidanceBlock {
        // [compact]: across in a short column the spacing tightens, so the message stands whole below the head.
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = if (compact) 6.dp else 10.dp, bottom = if (compact) 0.dp else 4.dp)) {
            if (shown.headline != null || shown.closable || shown.offerReplan) ReplanHeadline(shown, replan, dismiss)
            when {
                shown.searching -> Text(
                    "Neue Verbindung wird gesucht …",
                    style = Quervia.type.bodySmall,
                    color = if (shown.certain) colors.text else colors.muted,
                    modifier = Modifier.padding(vertical = 8.dp).testTag("replanSearching")
                )
                shown.failure != null -> ReplanFailure(shown.failure, replan, searchAgain, compact)
            }
        }
    }
}

/**
 * A problem stands in a row of its own below the head, never in it, with "Andere Verbindungen" beside it. Nothing found: the block
 * closes with a cross at its top right.
 */
@Composable
private fun ReplanHeadline(shown: GuidanceMessage.Replan, replan: () -> Unit, dismiss: () -> Unit) {
    val failed = shown.closable
    val end = if (failed) 0.dp else 10.dp
    val bottom = if (shown.offerReplan) 6.dp else 0.dp
    if (shown.offerReplan && LocalDensity.current.fontScale > LARGE_FONT) {
        // Beside the button the problem would break inside its words.
        SideBySideOrStacked(Modifier.fillMaxWidth().padding(end = end, bottom = bottom), stretch = false, lastAtEnd = true) {
            ProblemText(shown)
            EdgeButton(REPLAN, "replanConnection", onClick = replan)
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(end = end, bottom = bottom)
        ) {
            ProblemText(shown, Modifier.weight(1f))
            if (shown.offerReplan) EdgeButton(REPLAN, "replanConnection", onClick = replan)
            if (failed) {
                IconButton(onClick = dismiss, modifier = Modifier.size(48.dp).testTag("dismissReplan")) {
                    Icon(Glyphs.Close, contentDescription = "Schließen", tint = Quervia.colors.text)
                }
            }
        }
    }
}

@Composable
private fun ProblemText(shown: GuidanceMessage.Replan, modifier: Modifier = Modifier) {
    Text(
        shown.headline.orEmpty(),
        style = if (shown.certain) Quervia.type.title else Quervia.type.body,
        fontWeight = FontWeight.SemiBold,
        color = Quervia.colors.text,
        modifier = modifier.testTag("transitProblem")
    )
}

/**
 * Why the search found nothing, and its two ways on: side by side from the left where both fit, else one below the other over the
 * full width. Across, where the column is short, they are scrolled into view when the search ends without a connection.
 */
@Composable
private fun ReplanFailure(failure: String, replan: () -> Unit, searchAgain: () -> Unit, compact: Boolean) {
    Text(
        failure,
        style = Quervia.type.bodySmall,
        color = Quervia.colors.text,
        modifier = Modifier.padding(end = 10.dp).testTag("replanFailure")
    )
    val gap = if (compact) 4.dp else 8.dp
    SideBySideOrStacked(Modifier.fillMaxWidth().padding(top = gap, end = 10.dp, bottom = gap).inViewWhenPlaced(failure)) {
        EdgeButton("Erneut suchen", "replanConnection", onClick = replan)
        EdgeButton("In der Planung suchen", "searchAgain", onClick = searchAgain)
    }
}

/**
 * One connection found: its first ride, its pill in the state of an offer since it is not taken yet, its arrival and how it compares
 * with the one followed now.
 */
@Composable
internal fun ReplanOption(option: ReplanChoice, adopt: (TransitConnection) -> Unit) {
    val colors = Quervia.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).testTag("replanOption").semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // The text beside it names the line already; the pill is only seen.
        option.connection.rides.firstOrNull()?.let { Box(Modifier.clearAndSetSemantics {}) { LinePill(it, state = LineState.OFFERED) } }
        Column(Modifier.weight(1f)) {
            JoinedText(option.ride, style = Quervia.type.bodySmall, fontWeight = FontWeight.Medium)
            JoinedText(option.detail, style = Quervia.type.note, color = colors.muted)
        }
        TextButton(
            onClick = { adopt(option.connection) },
            modifier = Modifier.testTag("adoptConnection")
                .semantics { contentDescription = option.spoken }
        ) { Text("Übernehmen", color = colors.accent) }
    }
}
