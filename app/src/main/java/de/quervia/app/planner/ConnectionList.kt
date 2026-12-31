package de.quervia.app.planner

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
import de.quervia.app.data.coverageText
import de.quervia.app.data.label
import de.quervia.app.map.JAM_ATTRIBUTION
import de.quervia.app.map.ROUGH_START_ATTRIBUTION
import de.quervia.app.place.ArrivalNote
import de.quervia.app.transit.ConnectionRow
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.RowTimes
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.dayLabel
import de.quervia.app.transit.label
import de.quervia.app.transit.liveColumnOf
import de.quervia.app.transit.planned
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
 * and the rental bicycle in departure order, "Später", then the notes. A tapped row opens the chosen trip; [anchor] outlives
 * the list meanwhile, so back from the trip finds the list where it was.
 */
@Composable
internal fun ConnectionList(
    state: PlannerState,
    model: PlannerViewModel,
    changeTime: () -> Unit,
    edit: () -> Unit,
    settings: () -> Unit,
    anchor: DepartureAnchor,
    oneLine: Boolean = false,
    modifier: Modifier
) {
    val colors = Quervia.colors
    val large = oneLine && LocalDensity.current.fontScale > LARGE_TYPE
    val pressed = remember { mutableStateOf(false) }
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
                            (if (oneLine) firstRow.viewport.moreAbove(anchor.scroll, colors.surface) else Modifier)
                                .moreBelowWholeLines(anchor.scroll, colors.surface)
                        }
                    )
                    .reportPress(pressed).verticalScroll(anchor.scroll).then(anchor.origin)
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
                            ConnectionRows(state, heldWhile(pressed, state.departureRows()), model, firstRow, anchor)
                        }
                        if (oneLine) firstRow.Keep(state, anchor, state.departureRows().size)
                    }
                }
                ListFooter(state, model, settings)
            }
        }
    }
}

@Composable
private fun ConnectionRows(
    state: PlannerState,
    rows: List<IndexedValue<TransitConnection>>,
    model: PlannerViewModel,
    firstRow: FirstRowInView,
    anchor: DepartureAnchor
) {
    val colors = Quervia.colors
    // The marked connection, or the opened one: when it gets there.
    state.shownConnection?.arrival?.takeIf {
        !state.placeInHeader
    }?.let { Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) { ArrivalNote(state.destination, it) } }
    val times = RowTimes(state.requestedAt?.toInstant(), minuteNow { model.now().toInstant() })
    val liveColumn = liveColumnOf(rows.map { it.value })
    val follow = remember(anchor, rows) { anchor.follow(rows) }
    rows.forEachIndexed { position, (index, connection) ->
        key(connection.planned) {
            val tag = when (index) {
                SUGGESTION -> Modifier.testTag("bikeAndRideSuggestion")
                RENTAL_SUGGESTION -> Modifier.testTag("rentalSuggestion")
                else -> Modifier
            }
            Box(with(firstRow) { tag.track(position).then(follow(connection)) }) {
                val systems = connection.legs.mapNotNull { it.rental?.system }.distinct().joinToString(", ")
                ConnectionRow(
                    connection,
                    times,
                    marked = connection == state.fieldConnection,
                    liveColumn,
                    live = state.live,
                    note = systems.takeIf { it.isNotEmpty() }?.let { "Braucht ein Konto bei $it." },
                    noteTag = "rentalSystems"
                ) {
                    // A page may have moved it, and a live state changed it, since the row was drawn.
                    val current = model.state.value
                    val target = if (index < 0) index else current.connections.orEmpty().indexOfFirst { it.planned == connection.planned }
                    if (current.connectionAt(target)?.planned == connection.planned) model.toggleConnection(target)
                }
            }
        }
    }
    HorizontalDivider(color = colors.line)
    PageButton(PageDirection.LATER, state, model::loadMore)
}

/** "Verbindungen aktualisieren", where the failure does not offer its own retry, and the footer with the data's state. */
@Composable
private fun ListFooter(state: PlannerState, model: PlannerViewModel, settings: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        if (state.error?.recovery != Recovery.RETRY) {
            RecalculateButton("Verbindungen aktualisieren", state, model)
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
        "Baustellen und Sperrungen in Bayern, Sachsen und Mecklenburg-Vorpommern, Daten verändert: Bayerische Straßenbauverwaltung, " +
        "Zentralstelle für Verkehrsmanagement (GeoNutzV); Landesamt für Straßenbau und Verkehr des Freistaates Sachsen (CC BY 4.0); " +
        "Landesamt für Straßenbau und Verkehr Mecklenburg-Vorpommern (GeoNutzV). " +
        "Verortet mit der Location Code List der BASt (CC BY 4.0). Angebote und Lizenzen: „Über Quervia“."

/** Where the shown answer comes from and how far to trust it. */
private fun sourceText(state: PlannerState): String = when (state.mode) {
    TravelMode.BICYCLE -> "Entfernung und Fahrzeit sind Schätzungen."
    TravelMode.WALK -> "Entfernung und Gehzeit sind Schätzungen."
    TravelMode.CAR -> carSourceText(incidents = state.route?.incidents != null, jams = state.route?.jams != null)
    TravelMode.TRANSIT -> {
        val attribution = state.dataStatus?.transitAttribution ?: "Fahrplandaten: VRS, Datenlizenz Deutschland Zero 2.0"
        "$attribution${state.dataStatus?.feedVersion?.let { "$SEP$it" }.orEmpty()}."
    }
}

/** By car also which traffic the route knows: [incidents], [jams], both or none. */
private fun carSourceText(incidents: Boolean, jams: Boolean) = when {
    incidents && jams ->
        "Entfernung und Fahrzeit sind Schätzungen. Die Autobahn GmbH des Bundes meldet Staus auf Autobahnen. " +
            "$INCIDENT_ATTRIBUTION Verkehr in der Stadt fehlt."
    incidents -> "Entfernung und Fahrzeit sind Schätzungen ohne aktuelle Stauzeiten. $INCIDENT_ATTRIBUTION"
    jams -> "Entfernung und Fahrzeit sind Schätzungen. Staus auf Autobahnen: $JAM_ATTRIBUTION. Baustellen und Verkehr in der Stadt fehlen."
    else -> "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen."
}

/** The blank above the first note of [SheetFooter]. */
internal val FOOTER_TOP = 20.dp

@Composable
internal fun SheetFooter(state: PlannerState, now: ZonedDateTime, settings: () -> Unit, about: () -> Unit) {
    val colors = Quervia.colors
    Column(Modifier.padding(top = FOOTER_TOP, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
