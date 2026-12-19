package de.quervia.app.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.quervia.app.data.label
import de.quervia.app.guidance.upToLargeFont
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.clock
import de.quervia.app.transit.description
import de.quervia.app.transit.label
import de.quervia.app.transit.timetableNotice
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.fadeAfter
import java.time.LocalDate
import java.time.ZonedDateTime

@Composable
internal fun MapConnectionHeader(state: PlannerState, column: Boolean) {
    if (!column) HorizontalDivider(color = Quervia.colors.line)
    // Like the mode fields, the fixed caption leaves room for a whole connection at double font size.
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides if (column) density.upToLargeFont() else density) {
        ConnectionSummary(state)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionSummary(state: PlannerState) {
    val connections = state.connections ?: return
    if (state.loading || state.error != null) return
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        state.shownConnection?.let { connection ->
            val day = state.requestedAt?.toInstant()
            val departure = clock(connection.departure, day)
            val arrival = clock(connection.arrival, day ?: connection.departure)
            Text(
                "Karte und Öffis: $departure – $arrival",
                style = Quervia.type.label,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("mapConnection")
            )
        }
        Text(
            if (connections.any { it.live }) "Mit Live-Daten, wo verfügbar" else "Ohne Live-Daten",
            style = Quervia.type.label,
            color = Quervia.colors.muted,
            modifier = Modifier.testTag("connectionStatus")
        )
    }
}

/**
 * The line above the connections: the time ("Ab jetzt"), "Nur Nahverkehr" and, once there are connections, [earlier] on the right.
 * [oneLine] in the column beside the map: the line never wraps, the two chips scroll sideways and "Früher" stays at the right.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransitHeader(
    state: PlannerState,
    now: ZonedDateTime,
    setRegionalOnly: (Boolean) -> Unit,
    changeTime: () -> Unit,
    earlier: (@Composable () -> Unit)? = null,
    oneLine: Boolean = false
) {
    val today = now.withZoneSameInstant(PlanningZone).toLocalDate()
    if (oneLine) {
        // With large type "Nur Nahverkehr" moves into the header's "⋮", so the line keeps the time and "Früher" whole.
        val regional = LocalDensity.current.fontScale <= LARGE_TYPE
        Row(Modifier.fillMaxWidth().testTag("transitHeaderLine"), verticalAlignment = Alignment.CenterVertically) {
            FadingChipLine(Modifier.weight(1f)) { TransitChips(state, today, setRegionalOnly, changeTime, regional) }
            if (earlier != null) {
                Spacer(Modifier.width(8.dp))
                earlier()
            }
        }
    } else {
        FlowRow(
            Modifier.fillMaxWidth().testTag("transitHeaderLine"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            TransitChips(state, today, setRegionalOnly, changeTime)
            if (earlier != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { earlier() }
        }
    }
    TransitHeaderNotes(state, today, earlier != null)
}

/** The time ("Ab jetzt") and "Nur Nahverkehr". */
@Composable
private fun TransitChips(
    state: PlannerState,
    today: LocalDate,
    setRegionalOnly: (Boolean) -> Unit,
    changeTime: () -> Unit,
    regional: Boolean = true
) {
    val colors = Quervia.colors
    // Mode, date and time stay visible in short; tapping opens the time dialog. Read out in full.
    OutlinedButton(
        onClick = changeTime,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, colors.control),
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = Modifier.heightIn(min = 44.dp).testTag("transitTime")
    ) {
        val description = state.time.description()
        Text(
            state.time.label(today),
            fontWeight = FontWeight.SemiBold,
            color = colors.text,
            maxLines = 1,
            modifier = Modifier.semantics { contentDescription = description }
        )
        Spacer(Modifier.width(6.dp))
        Icon(Glyphs.ChevronDown, contentDescription = "ändern", tint = colors.text, modifier = Modifier.size(16.dp))
    }
    if (regional && state.offersRegionalOnly) {
        FilterChip(
            selected = state.regionalOnly,
            onClick = { setRegionalOnly(!state.regionalOnly) },
            label = { Text("Nur Nahverkehr", maxLines = 1) },
            leadingIcon = if (state.regionalOnly) {
                { Icon(Glyphs.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
            } else {
                null
            },
            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = state.regionalOnly, borderColor = colors.control),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.heightIn(min = 44.dp).testTag("regionalOnly")
        )
    }
}

/** The notes below the line: where no earlier connections are, "Nur Nahverkehr" explained, and a timetable out of date. */
@Composable
private fun TransitHeaderNotes(state: PlannerState, today: LocalDate, withEarlier: Boolean) {
    val colors = Quervia.colors
    state.pageNotice?.takeIf { withEarlier && it.direction == PageDirection.EARLIER }?.let {
        Text(
            it.text,
            style = Quervia.type.note,
            color = colors.muted,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("pageNotice"),
            textAlign = TextAlign.End
        )
    }
    if (state.regionalOnly) {
        Text(
            "Ohne Fernverkehr wie ICE, EC, FlixTrain und Nachtzüge – für das Deutschlandticket.",
            style = Quervia.type.label,
            color = colors.muted,
            modifier = Modifier.padding(top = 6.dp).testTag("regionalOnlyNote")
        )
    }
    // An expired or not yet valid timetable explains missing connections, so it stays above them; the rest is in the footer.
    timetableNotice(state.dataStatus, today)?.takeIf { it.warning }?.let { notice ->
        Text(
            notice.text,
            style = Quervia.type.label,
            color = colors.warn,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp).testTag("timetableStatus")
        )
    }
    Spacer(Modifier.height(8.dp))
}

/** Chips in a line that scrolls sideways; cut at its end, they fade out, so the cut reads as more to scroll to, not as a broken edge. */
@Composable
private fun FadingChipLine(modifier: Modifier, chips: @Composable () -> Unit) {
    val chipScroll = rememberScrollState()
    Row(
        modifier.fadeAfter(chipScroll).horizontalScroll(chipScroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) { chips() }
}
