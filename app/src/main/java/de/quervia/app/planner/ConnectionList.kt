package de.quervia.app.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.quervia.app.data.Recovery
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.data.coverageText
import de.quervia.app.data.label
import de.quervia.app.map.JAM_ATTRIBUTION
import de.quervia.app.map.ROUGH_START_ATTRIBUTION
import de.quervia.app.place.ArrivalNote
import de.quervia.app.transit.BIKE_WAY
import de.quervia.app.transit.ConnectionRow
import de.quervia.app.transit.LiveColumn
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PendingRow
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.RENTAL_WAY
import de.quervia.app.transit.RowTimes
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.dayLabel
import de.quervia.app.transit.label
import de.quervia.app.transit.leaveLabel
import de.quervia.app.transit.liveColumnOf
import de.quervia.app.transit.timetableNotice
import de.quervia.app.ui.CutRows
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.LocalCutRows
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import de.quervia.app.ui.cutRowKey
import de.quervia.app.ui.inControl
import de.quervia.app.ui.moreAbove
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
    scroll: ScrollState,
    oneLine: Boolean = false,
    modifier: Modifier
) {
    val colors = Quervia.colors
    val large = oneLine && LocalDensity.current.fontScale > LARGE_TYPE
    val firstRow = remember(large) { FirstRowInView(large) }
    val cut = remember(large) { CutRows(whole = large) }
    Surface(modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
        Column {
            if (!oneLine) MapConnectionHeader(state, column = false)
            // In the column the line with the time keeps close to the header, so the list shows a third connection.
            Column(
                Modifier.fillMaxSize()
                    .then(
                        with(cut) {
                            (if (oneLine) firstRow.viewport.moreAbove(scroll, colors.surface) else Modifier)
                                .moreBelowWholeLines(scroll, colors.surface)
                        }
                    )
                    .verticalScroll(scroll)
                    .padding(top = if (oneLine) 6.dp else 12.dp).testTag("connectionList")
            ) {
                val connections = state.connections
                Column(Modifier.padding(horizontal = 16.dp)) {
                    TransitHeader(
                        state,
                        model.now(),
                        model::setRegionalOnly,
                        changeTime,
                        earlier = if (state.listed) {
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
                        PlanningFailure(state, model, changeTime, edit)
                    }
                    connections != null -> {
                        CompositionLocalProvider(LocalCutRows provides cut) {
                            ConnectionRows(state, model, connections, firstRow)
                        }
                        if (oneLine) firstRow.Keep(state, scroll, connections.size)
                    }
                }
                ListFooter(state, model, settings)
            }
        }
    }
}

/**
 * The connections in order of departure, the one the transit field stands for marked; then under "Mit Rad" Bike & Ride and the
 * rental bicycle, which are asked after them, also in order of departure. At the end of the list their late answers move nothing.
 */
@Composable
private fun ConnectionRows(state: PlannerState, model: PlannerViewModel, connections: List<TransitConnection>, firstRow: FirstRowInView) {
    val colors = Quervia.colors
    // The marked connection, or the opened one: when it gets there.
    state.shownConnection?.arrival?.takeIf {
        !state.placeInHeader
    }?.let { Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) { ArrivalNote(state.destination, it) } }
    val times = RowTimes(state.requestedAt?.toInstant(), minuteNow { model.now().toInstant() })
    val suggestions = listOfNotNull(state.suggestion, state.rentalSuggestion)
    val liveColumn = liveColumnOf(connections + suggestions)
    connections.forEachIndexed { index, connection ->
        Box(with(firstRow) { Modifier.track(index) }) {
            ConnectionRow(connection, times, connection == state.fieldConnection, liveColumn) { model.toggleConnection(index) }
        }
    }
    BikeRows(state, model, times, liveColumn)
    HorizontalDivider(color = colors.line)
    PageButton(PageDirection.LATER, state, model::loadMore)
}

/** Bike & Ride and the rental bicycle under "Mit Rad": the answered ones in order of departure, then the ones still asked. */
@Composable
private fun BikeRows(state: PlannerState, model: PlannerViewModel, times: RowTimes, liveColumn: LiveColumn?) {
    val own = state.suggestion?.takeIf { !state.bikeAndRideLoading }
    val rental = state.rentalSuggestion?.takeIf { !state.rentalLoading }
    val asked = state.bikeAndRideLoading || state.rentalLoading
    if (own == null && rental == null && !asked) return
    Text(
        "Mit Rad",
        style = Quervia.type.label,
        color = Quervia.colors.muted,
        modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 2.dp).testTag("bikeRowsLabel")
    )
    listOfNotNull(own, rental).sortedBy { it.departure }.forEach { suggestion ->
        if (suggestion == own) {
            Box(Modifier.testTag("bikeAndRideSuggestion")) {
                ConnectionRow(suggestion, times, marked = false, liveColumn) { model.toggleConnection(SUGGESTION) }
            }
        } else {
            val systems = suggestion.legs.mapNotNull { it.rental?.system }.distinct().joinToString(", ")
            Box(Modifier.testTag("rentalSuggestion")) {
                ConnectionRow(
                    suggestion,
                    times,
                    marked = false,
                    liveColumn,
                    note = systems.takeIf { it.isNotEmpty() }?.let { "Braucht ein Konto bei $it." },
                    noteTag = "rentalSystems"
                ) {
                    model.toggleConnection(RENTAL_SUGGESTION)
                }
            }
        }
    }
    if (!asked) return
    // A suggestion leaves about when the first running connection does and is shown only when at least a minute faster
    // than all of them: its head is expected alike.
    val running = state.connections.orEmpty().filterNot { it.cancelled }
    val leave = running.minByOrNull { it.departure }?.let { leaveLabel(it.departure, times.now) }
    val minute = SECONDS_PER_MINUTE.toLong()
    val seconds = ((running.minOfOrNull { it.seconds } ?: 0L) - minute).coerceAtLeast(minute)
    if (state.bikeAndRideLoading) PendingRow("Rad + Öffis wird gesucht …", "bikeAndRidePending", liveColumn, leave, seconds, BIKE_WAY)
    if (state.rentalLoading) PendingRow("Leihrad + Öffis wird gesucht …", "rentalPending", liveColumn, leave, seconds, RENTAL_WAY)
}

/** "Verbindungen aktualisieren", where the failure does not offer its own retry, and the footer with the data's state. */
@Composable
private fun ListFooter(state: PlannerState, model: PlannerViewModel, settings: () -> Unit) {
    val colors = Quervia.colors
    Column(Modifier.padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        if (state.error?.recovery != Recovery.RETRY) {
            OutlinedButton(
                onClick = model::retry,
                enabled = !state.loading,
                shape = RoundedCornerShape(26.dp),
                border = BorderStroke(1.dp, colors.edgeOf(!state.loading)),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("planRoute")
            ) {
                Text("Verbindungen aktualisieren", color = colors.labelOf(!state.loading))
            }
        }
        SheetFooter(state, model.now(), settings, about = model::openAbout)
    }
}

@Composable
private fun TransitNotes(state: PlannerState, now: ZonedDateTime) {
    val colors = Quervia.colors
    val live = state.live
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.padding(
                top = 5.dp,
                end = 8.dp
            ).size(8.dp).background(if (live) colors.liveDot else colors.walk, RoundedCornerShape(4.dp))
        )
        Text(
            when {
                state.listed && live -> "Ausgefallene Fahrten sind als solche markiert."
                state.listed -> "Verspätungen sind nicht berücksichtigt."
                live -> "Mit Live-Daten, wo Verkehrsbetriebe sie liefern. Ausgefallene Fahrten sind als solche markiert."
                else -> "Gerade keine Live-Daten – nach Fahrplan, Verspätungen sind nicht berücksichtigt."
            },
            style = Quervia.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("scheduleNotice")
        )
    }
    timetableNotice(state.dataStatus, now.withZoneSameInstant(PlanningZone).toLocalDate())?.takeIf { !it.warning }?.let { notice ->
        Text(notice.text, style = Quervia.type.label, color = colors.muted, modifier = Modifier.testTag("timetableStatus"))
    }
}

private const val INCIDENT_ATTRIBUTION =
    "Verkehrsmeldungen für ganz Deutschland von der Verkehrsinformationszentrale NRW (VIZ.NRW), " +
        "dazu Baustellen und Sperrungen der Städte Bremen, Flensburg, Karlsruhe, Kassel, Köln, Leipzig und " +
        "Rüsselsheim am Main und des Landkreises Heidekreis (Mobilithek; Bremen, Kassel: DL-DE-BY 2.0). " +
        "Verortet mit der Location Code List der BASt (CC BY 4.0)."

/** Where the shown answer comes from and how far to trust it. */
private fun sourceText(state: PlannerState): String = when {
    state.mode == TravelMode.BICYCLE -> "Entfernung und Fahrzeit sind Schätzungen."
    state.mode == TravelMode.CAR && state.route?.let { it.incidents != null && it.jams != null } == true ->
        "Entfernung und Fahrzeit sind Schätzungen. Die Autobahn GmbH des Bundes meldet Staus auf Autobahnen. " +
            "$INCIDENT_ATTRIBUTION Verkehr in der Stadt fehlt."
    state.mode == TravelMode.CAR && state.route?.incidents != null ->
        "Entfernung und Fahrzeit sind Schätzungen ohne aktuelle Stauzeiten. $INCIDENT_ATTRIBUTION"
    state.mode == TravelMode.CAR && state.route?.jams != null ->
        "Entfernung und Fahrzeit sind Schätzungen. Staus auf Autobahnen: $JAM_ATTRIBUTION. Baustellen und Verkehr in der Stadt fehlen."
    state.mode == TravelMode.CAR -> "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen."
    else -> {
        val attribution = state.dataStatus?.transitAttribution ?: "Fahrplandaten: VRS, Datenlizenz Deutschland Zero 2.0"
        "$attribution${state.dataStatus?.feedVersion?.let { "$SEP$it" }.orEmpty()}."
    }
}

@Composable
internal fun SheetFooter(state: PlannerState, now: ZonedDateTime, settings: () -> Unit, about: () -> Unit) {
    val colors = Quervia.colors
    Column(Modifier.padding(top = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.mode == TravelMode.TRANSIT) TransitNotes(state, now)
        JoinedText(
            sourceText(state),
            style = Quervia.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("transitAttribution")
        )
        if (state.mode == TravelMode.TRANSIT && state.rentalSuggestion != null) {
            state.dataStatus?.rentalAttribution?.let {
                Text("$it.", style = Quervia.type.label, color = colors.muted, modifier = Modifier.testTag("rentalAttribution"))
            }
        }
        Text(
            coverageText(state.dataStatus),
            style = Quervia.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("planningArea")
        )
        state.dataStatus?.mapDay?.let {
            Text(
                "Kartendaten: © OpenMapTiles © OpenStreetMap contributors, Stand ${dayLabel(it, year = true)}",
                style = Quervia.type.label,
                color = colors.muted,
                modifier = Modifier.testTag("mapDataStatus")
            )
        }
        if (state.roughStart) {
            Text(
                "Ungefährer Ort beim Start: $ROUGH_START_ATTRIBUTION",
                style = Quervia.type.label,
                color = colors.muted,
                modifier = Modifier.testTag("roughStartAttribution")
            )
        }
        FooterLink("Über Quervia", Glyphs.Info, "aboutFromNotes", about)
        FooterLink("Server ändern", Glyphs.Settings, "endpointSettings", settings)
    }
}

@Composable
private fun FooterLink(text: String, glyph: ImageVector, tag: String, onClick: () -> Unit) {
    val colors = Quervia.colors
    TextButton(onClick = onClick, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag(tag)) {
        Icon(glyph, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = Quervia.type.label.inControl(), color = colors.muted)
    }
}

/** "Später" below the connections, like a timetable; a page that adds nothing says so here. */
@Composable
private fun PageButton(direction: PageDirection, state: PlannerState, load: (PageDirection) -> Unit) {
    val colors = Quervia.colors
    val busy = state.paging == direction
    val cut = LocalCutRows.current
    val key = cutRowKey(cut)
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(
            onClick = { load(direction) },
            enabled = state.paging == null,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.accent, disabledContentColor = colors.muted),
            modifier = (cut?.run { Modifier.cutControl(key) } ?: Modifier).heightIn(min = 48.dp).testTag("laterConnections")
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), color = colors.accent, strokeWidth = 2.dp)
            } else {
                Icon(Glyphs.ChevronDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (busy) "Spätere Verbindungen werden gesucht …" else "Später",
                style = Quervia.type.title.inControl(),
                fontWeight = FontWeight.SemiBold
            )
        }
        state.pageNotice?.takeIf { it.direction == direction }?.let {
            Text(
                it.text,
                style = Quervia.type.note,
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
    val colors = Quervia.colors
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
        Text("Früher", style = Quervia.type.title.inControl(), fontWeight = FontWeight.SemiBold)
    }
}
