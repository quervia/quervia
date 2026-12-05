package de.quervia.app.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.data.coverageText
import de.quervia.app.data.label
import de.quervia.app.map.ROUGH_START_ATTRIBUTION
import de.quervia.app.place.ArrivalNote
import de.quervia.app.transit.ConnectionRow
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PendingRow
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.dayLabel
import de.quervia.app.transit.description
import de.quervia.app.transit.label
import de.quervia.app.transit.punctuality
import de.quervia.app.transit.timetableNotice
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import de.quervia.app.ui.inControl
import java.time.ZonedDateTime

/**
 * Bus and train: time, "Nur Nahverkehr" and "Früher", then the connections as rows with their line bands, Bike & Ride
 * and the rental bicycle at the end of them, "Später", then the notes. A tapped row opens the chosen trip; [scroll] outlives
 * the list meanwhile, so back from the trip finds the list where it was.
 */
@Composable
internal fun ConnectionList(
    state: PlannerState,
    model: PlannerViewModel,
    changeTime: () -> Unit,
    edit: () -> Unit,
    settings: () -> Unit,
    top: (@Composable () -> Unit)? = null,
    arrivalInLine: Boolean = false,
    scroll: ScrollState,
    divider: Boolean = true,
    oneLine: Boolean = false,
    modifier: Modifier
) {
    val colors = OpenMaps.colors
    Surface(modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
        Column {
            // Parts the list from the map strip above it; in the column beside the map the header's own line does.
            if (divider) HorizontalDivider(color = colors.line)
            // In the column the line with the time keeps close to the header, so the list shows a third connection.
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top = if (oneLine) 6.dp else 12.dp).testTag("connectionList")) {
                val connections = state.connections
                val listed = connections != null && !state.loading && state.error == null
                Column(Modifier.padding(horizontal = 16.dp)) {
                    top?.invoke()
                    TransitHeader(
                        state,
                        model.now(),
                        model::setRegionalOnly,
                        changeTime,
                        earlier = if (listed) {
                            { EarlierButton(state, model::loadMore) }
                        } else {
                            null
                        },
                        oneLine = oneLine
                    )
                }
                when {
                    state.loading -> Column(Modifier.padding(horizontal = 16.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.track)
                        Text(
                            "Verbindungen werden gesucht …",
                            Modifier.padding(vertical = 12.dp).testTag("routeLoading"),
                            color = colors.muted
                        )
                    }
                    state.error != null -> Box(Modifier.padding(horizontal = 16.dp)) {
                        PlanningFailure(state.error!!, retry = model::retry, changeTime = changeTime, edit = edit)
                    }
                    connections != null -> {
                        // The shown connection, the opened or else the first that runs: when one gets there.
                        state.shownConnection?.arrival?.takeIf {
                            !arrivalInLine
                        }?.let { Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) { ArrivalNote(state.destination, it) } }
                        val day = state.requestedAt?.toInstant()
                        val suggestions = listOfNotNull(state.suggestion, state.rentalSuggestion)
                        // The tint links the row to the map strip; with a single row there is nothing to tell apart.
                        val shown = state.shownConnection.takeIf { connections.size + suggestions.size > 1 }
                        val liveColumn = (connections + suggestions).any { it.punctuality() != null }
                        connections.forEachIndexed { index, connection ->
                            ConnectionRow(connection, day, shown == connection, liveColumn) { model.toggleConnection(index) }
                        }
                        // Bike & Ride and the rental bicycle are asked after the connections;
                        // at the end of them their late answers move nothing.
                        if (state.bikeAndRideLoading) {
                            PendingRow("Rad + Bahn wird gesucht …", "bikeAndRidePending", liveColumn)
                        } else {
                            state.suggestion?.let { suggestion ->
                                Box(Modifier.testTag("bikeAndRideSuggestion")) {
                                    ConnectionRow(suggestion, day, shown == suggestion, liveColumn) { model.toggleConnection(SUGGESTION) }
                                }
                            }
                        }
                        if (state.rentalLoading) {
                            PendingRow("Leihrad + Bahn wird gesucht …", "rentalPending", liveColumn)
                        } else {
                            state.rentalSuggestion?.let { suggestion ->
                                val systems = suggestion.legs.mapNotNull { it.rental?.system }.distinct().joinToString(", ")
                                Box(Modifier.testTag("rentalSuggestion")) {
                                    ConnectionRow(
                                        suggestion,
                                        day,
                                        shown == suggestion,
                                        liveColumn,
                                        note = systems.takeIf { it.isNotEmpty() }?.let { "Braucht ein Konto bei $it." },
                                        noteTag = "rentalSystems"
                                    ) {
                                        model.toggleConnection(RENTAL_SUGGESTION)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = colors.line)
                        PageButton(PageDirection.LATER, state, model::loadMore)
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(16.dp))
                    if (state.error?.recovery != Recovery.RETRY) {
                        OutlinedButton(
                            onClick = model::retry,
                            enabled = !state.loading,
                            shape = RoundedCornerShape(26.dp),
                            border = BorderStroke(1.dp, colors.control),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("planRoute")
                        ) {
                            Text("Verbindungen aktualisieren", color = colors.text)
                        }
                    }
                    SheetFooter(state, model.now(), settings)
                }
            }
        }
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
    val colors = OpenMaps.colors
    val chips: @Composable () -> Unit = {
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
                state.time.label(now.withZoneSameInstant(PlanningZone).toLocalDate()),
                fontWeight = FontWeight.SemiBold,
                color = colors.text,
                maxLines = 1,
                modifier = Modifier.semantics { contentDescription = description }
            )
            Spacer(Modifier.width(6.dp))
            Icon(Glyphs.ChevronDown, contentDescription = "ändern", tint = colors.text, modifier = Modifier.size(16.dp))
        }
        if (state.offersRegionalOnly) {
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
    if (oneLine) {
        Row(Modifier.fillMaxWidth().testTag("transitHeaderLine"), verticalAlignment = Alignment.CenterVertically) {
            val chipScroll = rememberScrollState()
            val fade = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
            // Cut at "Früher", the chips fade out, so the cut reads as more to scroll to, not as a broken edge.
            Row(
                Modifier.weight(1f).graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        if (chipScroll.canScrollForward) {
                            drawRect(
                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                    listOf(androidx.compose.ui.graphics.Color.Transparent, androidx.compose.ui.graphics.Color.Black),
                                    startX = size.width - fade,
                                    endX = size.width
                                ),
                                blendMode = androidx.compose.ui.graphics.BlendMode.DstOut
                            )
                        }
                    }
                    .horizontalScroll(chipScroll),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { chips() }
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
            chips()
            if (earlier != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { earlier() }
        }
    }
    state.pageNotice?.takeIf { earlier != null && it.direction == PageDirection.EARLIER }?.let {
        Text(
            it.text,
            style = OpenMaps.type.note,
            color = colors.muted,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("pageNotice"),
            textAlign = TextAlign.End
        )
    }
    if (state.regionalOnly) {
        Text(
            "Ohne Fernverkehr wie ICE, EC, FlixTrain und Nachtzüge – für das Deutschlandticket.",
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.padding(top = 6.dp).testTag("regionalOnlyNote")
        )
    }
    // An expired or not yet valid timetable explains missing connections, so it stays above them; the rest is in the footer.
    timetableNotice(state.dataStatus, now.withZoneSameInstant(PlanningZone).toLocalDate())?.takeIf { it.warning }?.let { notice ->
        Text(
            notice.text,
            style = OpenMaps.type.label,
            color = colors.warn,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp).testTag("timetableStatus")
        )
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun TransitNotes(state: PlannerState, now: ZonedDateTime) {
    val colors = OpenMaps.colors
    val live = state.connections?.let { connections -> connections.any { it.live } } ?: (state.dataStatus?.realtime == true)
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.padding(top = 5.dp, end = 8.dp).size(8.dp).background(if (live) colors.live else colors.walk, RoundedCornerShape(4.dp))
        )
        Text(
            if (live) {
                "Mit Live-Daten, wo Verkehrsbetriebe sie liefern. Ausgefallene Fahrten sind als solche markiert."
            } else {
                "Gerade keine Live-Daten – nach Sollfahrplan, Verspätungen sind nicht berücksichtigt."
            },
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("scheduleNotice")
        )
    }
    timetableNotice(state.dataStatus, now.withZoneSameInstant(PlanningZone).toLocalDate())?.takeIf { !it.warning }?.let { notice ->
        Text(notice.text, style = OpenMaps.type.label, color = colors.muted, modifier = Modifier.testTag("timetableStatus"))
    }
}

@Composable
internal fun SheetFooter(state: PlannerState, now: ZonedDateTime, settings: () -> Unit) {
    val colors = OpenMaps.colors
    Column(Modifier.padding(top = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.mode == TravelMode.TRANSIT) TransitNotes(state, now)
        Text(
            if (state.mode == TravelMode.BICYCLE) {
                "Entfernung und Fahrzeit sind Schätzungen."
            } else if (state.mode == TravelMode.CAR) {
                "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen."
            } else {
                val attribution = state.dataStatus?.transitAttribution ?: "Fahrplandaten: VRS, Datenlizenz Deutschland Zero 2.0"
                "$attribution${state.dataStatus?.feedVersion?.let { " · $it" }.orEmpty()}."
            },
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("transitAttribution")
        )
        if (state.mode == TravelMode.TRANSIT && state.rentalSuggestion != null) {
            state.dataStatus?.rentalAttribution?.let {
                Text("$it.", style = OpenMaps.type.label, color = colors.muted, modifier = Modifier.testTag("rentalAttribution"))
            }
        }
        Text(
            coverageText(state.dataStatus),
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("planningArea")
        )
        state.dataStatus?.let { status ->
            (status.mapDate ?: status.osmTimestamp?.atZone(PlanningZone)?.toLocalDate())?.let {
                Text(
                    "Kartendaten: © OpenMapTiles © OpenStreetMap contributors, Stand ${dayLabel(it, year = true)}",
                    style = OpenMaps.type.label,
                    color = colors.muted,
                    modifier = Modifier.testTag("mapDataStatus")
                )
            }
        }
        if (state.roughStart) {
            Text(
                "Ungefährer Ort beim Start: $ROUGH_START_ATTRIBUTION",
                style = OpenMaps.type.label,
                color = colors.muted,
                modifier = Modifier.testTag("roughStartAttribution")
            )
        }
        TextButton(onClick = settings, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("endpointSettings")) {
            Icon(Glyphs.Settings, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Dienst-Endpunkt", style = OpenMaps.type.label.inControl(), color = colors.muted)
        }
    }
}

/** The cause in words plus the one action that can make the next attempt succeed; start, destination, mode and time stay. */
@Composable
internal fun PlanningFailure(problem: PlanningProblem, retry: () -> Unit, changeTime: () -> Unit, edit: () -> Unit) {
    val colors = OpenMaps.colors
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.warnSurface) {
        Column(Modifier.padding(16.dp)) {
            Text(problem.message, color = colors.warn, modifier = Modifier.testTag("routeError"))
            when (problem.recovery) {
                Recovery.RETRY -> Button(
                    onClick = retry,
                    modifier = Modifier.padding(top = 8.dp).testTag("retryPlan")
                ) { Text("Erneut versuchen") }
                Recovery.CHANGE_TIME -> OutlinedButton(
                    onClick = changeTime,
                    modifier = Modifier.padding(top = 8.dp).testTag("changeTime")
                ) {
                    Text("Andere Zeit wählen", color = colors.text)
                }
                // The point outside the data is preselected: a map tap or the fields replace it.
                Recovery.CHANGE_START -> OutlinedButton(onClick = edit, modifier = Modifier.padding(top = 8.dp).testTag("changeStart")) {
                    Text("Start ändern", color = colors.text)
                }
                Recovery.CHANGE_DESTINATION -> OutlinedButton(
                    onClick = edit,
                    modifier = Modifier.padding(top = 8.dp).testTag("changeDestination")
                ) {
                    Text("Ziel ändern", color = colors.text)
                }
                Recovery.NONE -> Unit
            }
        }
    }
}

/** "Später" below the connections, like a timetable; a page that adds nothing says so here. */
@Composable
private fun PageButton(direction: PageDirection, state: PlannerState, load: (PageDirection) -> Unit) {
    val colors = OpenMaps.colors
    val busy = state.paging == direction
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(
            onClick = { load(direction) },
            enabled = state.paging == null,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.accent, disabledContentColor = colors.muted),
            modifier = Modifier.heightIn(min = 48.dp).testTag("laterConnections")
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), color = colors.accent, strokeWidth = 2.dp)
            } else {
                Icon(Glyphs.ChevronDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (busy) "Spätere Verbindungen werden gesucht …" else "Später",
                style = OpenMaps.type.title.inControl(),
                fontWeight = FontWeight.SemiBold
            )
        }
        state.pageNotice?.takeIf { it.direction == direction }?.let {
            Text(
                it.text,
                style = OpenMaps.type.note,
                color = colors.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("pageNotice")
            )
        }
    }
}

/**
 * "Früher" at the right end of the line above the connections, as a word only so it fits beside the time; while it loads, a
 * small wheel stands before it.
 */
@Composable
private fun EarlierButton(state: PlannerState, load: (PageDirection) -> Unit) {
    val colors = OpenMaps.colors
    val busy = state.paging == PageDirection.EARLIER
    TextButton(
        onClick = { load(PageDirection.EARLIER) },
        enabled = state.paging == null,
        colors = ButtonDefaults.textButtonColors(contentColor = colors.accent, disabledContentColor = colors.muted),
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = Modifier.heightIn(min = 44.dp).testTag("earlierConnections")
            .semantics { if (busy) stateDescription = "Frühere Verbindungen werden gesucht" }
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), color = colors.accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text("Früher", style = OpenMaps.type.title.inControl(), fontWeight = FontWeight.SemiBold)
    }
}
