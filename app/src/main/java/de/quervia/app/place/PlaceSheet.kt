package de.quervia.app.place

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlaceDetails
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.map.metersBetween
import de.quervia.app.planner.PlaceView
import de.quervia.app.planner.PointSelection
import de.quervia.app.planner.StopBoard
import de.quervia.app.planner.crowdedColumn
import de.quervia.app.transit.NearStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.kind
import de.quervia.app.transit.planned
import de.quervia.app.ui.BottomBar
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl
import de.quervia.app.ui.labelColumnWidth
import de.quervia.app.ui.moreBelow
import de.quervia.app.ui.windowSize
import java.net.URI
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * The place view as a sheet at the bottom edge, at most 60 % of the height; its content scrolls beyond that. Name,
 * kind, place and distance, opening hours with "Geöffnet · bis 18:00", wheelchair access, phone and website as far as OSM has
 * them; at the bottom "Route hierhin" (from the planning "Zurück zur Route") and the star. Phone and website open only on
 * a tap, in the phone or browser app; the app itself still talks only to the own service.
 */
@Composable
internal fun PlaceSheet(
    view: PlaceView,
    now: ZonedDateTime,
    here: MapPoint?,
    favorite: Boolean,
    use: () -> Unit,
    toggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    column: Boolean = false,
    stop: StopActions? = null
) {
    val colors = Quervia.colors
    val place = view.place
    val maxHeight = windowSize().height * 0.6f
    // Across, the sheet becomes the column beside the map: it takes the column's height, with the buttons fixed at its foot.
    val frame: @Composable (@Composable ColumnScope.() -> Unit) -> Unit = { content ->
        if (column) {
            Surface(modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
                Column(content = content)
            }
        } else {
            BottomBar(content)
        }
    }
    frame {
        Column(
            (
                if (column) {
                    Modifier.fillMaxSize()
                } else {
                    modifier.fillMaxWidth().heightIn(
                        max = maxHeight
                    )
                }
                ).navigationBarsPadding().testTag("placeView")
        ) {
            val board = view.board
            if (board != null && stop != null) {
                StopContent(place, board, here, stop, column)
            } else {
                Column(
                    Modifier.weight(1f, fill = column).verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp)
                ) {
                    PlaceTitle(place, here)
                    PlaceFacts(view, now, stop?.openNear)
                }
            }
            PlaceActions(view, favorite, use, toggleFavorite)
        }
    }
}

/**
 * A stop: name and lines stay, the departures scroll. In the [column] at large fonts the head alone would leave them less than one
 * row, so there it scrolls with them.
 */
@Composable
private fun ColumnScope.StopContent(place: Place, board: StopBoard, here: MapPoint?, stop: StopActions, column: Boolean) {
    val ticking = departuresTicking(place.point, stop.load, stop.clock)
    val headScrolls = crowdedColumn(column)
    if (!headScrolls) StopHead(place, board, here, column)
    val scroll = rememberScrollState()
    Column(Modifier.weight(1f, fill = column).moreBelow(scroll, Quervia.colors.surface).verticalScroll(scroll)) {
        if (headScrolls) StopHead(place, board, here, column)
        Column(Modifier.padding(horizontal = 16.dp)) { StopDepartureRows(board, ticking, stop.load) }
    }
}

@Composable
private fun StopHead(place: Place, board: StopBoard, here: MapPoint?, column: Boolean) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
        PlaceTitle(place, here)
        StopLines(board, wrap = !column)
    }
}

/**
 * What the stop view needs from the planner: asking for the departures again, and the clock the minutes count by; and how a
 * place opens its nearest stop.
 */
internal class StopActions(val load: () -> Unit, val clock: () -> Instant, val openNear: (NearStop) -> Unit)

@Composable
private fun OpeningHoursBlock(text: String, now: LocalDateTime) {
    val colors = Quervia.colors
    val hours = remember(text) { OpeningHours.parse(text) }
    val state = hours?.stateAt(now)
    Row(verticalAlignment = Alignment.Top) {
        Icon(Glyphs.Clock, contentDescription = null, tint = colors.muted, modifier = Modifier.padding(top = 1.dp).size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (state != null) {
                val soon = state is OpenState.Open &&
                    state.until != null &&
                    ChronoUnit.MINUTES.between(
                        now,
                        state.until
                    ) <= CLOSING_SOON_MINUTES
                Text(
                    openStateText(state, now),
                    style = Quervia.type.body,
                    fontWeight = FontWeight.SemiBold,
                    // Open is said by the words in ink, not in green; closed or closing soon keep the warning colour.
                    color = if (state is OpenState.Open && !soon) colors.text else colors.warn,
                    modifier = Modifier.testTag("openState")
                )
            }
            if (hours != null) {
                val week = hours.week(now.toLocalDate())
                val daysWidth = labelColumnWidth(week.map { it.days }, Quervia.type.note.copy(fontWeight = FontWeight.SemiBold))
                week.forEach { day ->
                    // One line per day for TalkBack and tests, not two separate texts.
                    Row(Modifier.padding(top = 4.dp).testTag("openingDay").semantics(mergeDescendants = true) {}) {
                        val weight = if (day.today) FontWeight.SemiBold else FontWeight.Normal
                        Text(
                            day.days,
                            style = Quervia.type.note,
                            fontWeight = weight,
                            color = colors.text,
                            modifier = Modifier.padding(end = 8.dp).width(daysWidth)
                        )
                        Text(day.text, style = Quervia.type.note, fontWeight = weight, color = colors.text)
                    }
                }
                if (hours.mentionsHolidays) {
                    Text(
                        "An Feiertagen einzelner Bundesländer kann es abweichen.",
                        style = Quervia.type.label,
                        color = colors.muted,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            } else {
                Text("Öffnungszeiten", style = Quervia.type.note, fontWeight = FontWeight.SemiBold, color = colors.text)
                Text(text, style = Quervia.type.note, color = colors.text, modifier = Modifier.testTag("openingHoursText"))
            }
        }
    }
}

@Composable
private fun DetailRow(glyph: ImageVector, text: String, tag: String) {
    val colors = Quervia.colors
    Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(glyph, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = Quervia.type.bodySmall, color = colors.text, modifier = Modifier.testTag(tag))
    }
}

@Composable
private fun DetailLink(glyph: ImageVector, text: String, tag: String, label: String, open: () -> Unit) {
    val colors = Quervia.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClickLabel = label, onClick = open).testTag(tag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(glyph, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = Quervia.type.bodySmall, color = colors.accent, fontWeight = FontWeight.SemiBold)
    }
}

/** Name, then kind, place and distance in one muted line. */
@Composable
private fun PlaceTitle(place: Place, here: MapPoint?) {
    val colors = Quervia.colors
    Text(
        place.name,
        fontWeight = FontWeight.Bold,
        style = Quervia.type.placeName,
        color = colors.text,
        modifier = Modifier.testTag("placeName").semantics { heading() }
    )
    val kind = listOfNotNull(place.kind, place.locality).joinToString(" · ").takeIf { it.isNotEmpty() }
    val distance = here?.let { distanceLabel(metersBetween(it, place.point)) }
    if (kind != null || distance != null) {
        Row(Modifier.padding(top = 2.dp)) {
            kind?.let {
                JoinedText(
                    it,
                    style = Quervia.type.note,
                    color = colors.muted,
                    modifier = Modifier.weight(1f, fill = false).testTag("placeKind")
                )
            }
            distance?.let {
                Text(
                    if (kind != null) " ·\u00A0$it" else it,
                    style = Quervia.type.note,
                    color = colors.muted,
                    modifier = Modifier.testTag("placeDistance")
                )
            }
        }
    }
}

/** Opening hours, wheelchair access, phone and website as far as OSM has them, and where they come from. */
@Composable
private fun PlaceFacts(view: PlaceView, now: ZonedDateTime, openNear: ((NearStop) -> Unit)?) {
    val colors = Quervia.colors
    val details = view.place.details
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (view.loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.track)
            Text(
                "Angaben werden geladen …",
                style = Quervia.type.note,
                color = colors.muted,
                modifier = Modifier.testTag("placeLoading")
            )
        }
        details?.openingHours?.let { text -> OpeningHoursBlock(text, now.withZoneSameInstant(PlanningZone).toLocalDateTime()) }
        view.place.nearStop?.let { near -> openNear?.let { NearStopRow(near) { it(near) } } }
        details?.let { ContactRows(it) }
        if (!view.loading) {
            Text(
                if (details == null) {
                    "Keine Öffnungszeiten oder Kontaktdaten bekannt."
                } else {
                    "Angaben laut OpenStreetMap, ohne Gewähr."
                },
                style = Quervia.type.label,
                color = colors.muted,
                modifier = Modifier.testTag("placeSource")
            )
        }
    }
}

/** Wheelchair, phone and website in one rhythm: each row as high as the touch area of the links. */
@Composable
private fun ContactRows(details: PlaceDetails) {
    val uri = LocalUriHandler.current
    if (details.wheelchair != null || details.phone != null || details.website != null) {
        Column {
            details.wheelchair?.let { access ->
                DetailRow(
                    Glyphs.Wheelchair,
                    when (access) {
                        "yes" -> "Rollstuhlgerecht"
                        "limited" -> "Eingeschränkt rollstuhlgerecht"
                        else -> "Nicht rollstuhlgerecht"
                    },
                    "placeWheelchair"
                )
            }
            details.phone?.let { phone ->
                DetailLink(Glyphs.Phone, phone, "placePhone", "$phone anrufen") {
                    runCatching { uri.openUri("tel:" + phone.filter { it.isDigit() || it == '+' }) }
                }
            }
            details.website?.let { website ->
                val shown = runCatching { URI(website).host?.removePrefix("www.") }.getOrNull() ?: website
                DetailLink(
                    Glyphs.Website,
                    shown,
                    "placeWebsite",
                    "Website $shown öffnen"
                ) { runCatching { uri.openUri(website) } }
            }
        }
    }
}

/** "Route hierhin" (from the planning "Zurück zur Route", for the start "Als Start wählen") and the star. */
@Composable
private fun PlaceActions(view: PlaceView, favorite: Boolean, use: () -> Unit, toggleFavorite: () -> Unit) {
    val colors = Quervia.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = use,
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("placeRoute")
        ) {
            Text(
                when {
                    // Opened from the planning: the place is the destination already, the button leads back to it.
                    view.planned -> "Zurück zur Route"
                    view.target == PointSelection.START -> "Als Start wählen"
                    else -> "Route hierhin"
                },
                style = Quervia.type.title.inControl(),
                fontWeight = FontWeight.SemiBold
            )
        }
        OutlinedIconButton(
            onClick = toggleFavorite,
            border = BorderStroke(1.dp, colors.control),
            modifier = Modifier.size(52.dp).testTag("toggleFavorite")
                .semantics { stateDescription = if (favorite) "als Favorit gespeichert" else "kein Favorit" }
        ) {
            Icon(
                if (favorite) Glyphs.StarFilled else Glyphs.Star,
                contentDescription = if (favorite) "Favorit entfernen" else "Ort merken",
                tint = colors.text,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
