package de.quervia.app.place

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.map.metersBetween
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.PlaceView
import de.quervia.app.planner.PointSelection
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.kind
import de.quervia.app.transit.planned
import de.quervia.app.ui.BottomBar
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import de.quervia.app.ui.inControl
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime

/** The destination's place in the header of the column: when the shown route or connection gets there, and the way to it. */
internal class HeaderPlace(val arrival: Instant?, val open: () -> Unit)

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
    column: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = OpenMaps.colors
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    val place = view.place
    val details = place.details
    val local = now.withZoneSameInstant(PlanningZone).toLocalDateTime()
    val maxHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.6f).dp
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
            Column(
                Modifier.weight(1f, fill = column).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 16.dp)
            ) {
                Text(
                    place.name,
                    fontWeight = FontWeight.Bold,
                    style = OpenMaps.type.placeName,
                    color = colors.text,
                    modifier = Modifier.testTag("placeName").semantics { heading() }
                )
                val kind = listOfNotNull(place.kind, place.locality).joinToString(" · ").takeIf { it.isNotEmpty() }
                val distance = here?.let { distanceLabel(metersBetween(it, place.point)) }
                if (kind != null || distance != null) {
                    Row(Modifier.padding(top = 2.dp)) {
                        kind?.let {
                            Text(
                                it,
                                style = OpenMaps.type.note,
                                color = colors.muted,
                                modifier = Modifier.weight(1f, fill = false).testTag("placeKind")
                            )
                        }
                        distance?.let {
                            Text(
                                if (kind != null) " · $it" else it,
                                style = OpenMaps.type.note,
                                color = colors.muted,
                                modifier = Modifier.testTag("placeDistance")
                            )
                        }
                    }
                }
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (view.loading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.track)
                        Text(
                            "Angaben werden geladen …",
                            style = OpenMaps.type.note,
                            color = colors.muted,
                            modifier = Modifier.testTag("placeLoading")
                        )
                    }
                    details?.openingHours?.let { text -> OpeningHoursBlock(text, local) }
                    // Wheelchair, phone and website in one rhythm: each row as high as the touch area of the links.
                    if (details?.wheelchair != null || details?.phone != null || details?.website != null) {
                        Column {
                            details?.wheelchair?.let { access ->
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
                            details?.phone?.let { phone ->
                                DetailLink(Glyphs.Phone, phone, "placePhone", "$phone anrufen") {
                                    runCatching { uri.openUri("tel:" + phone.filter { it.isDigit() || it == '+' }) }
                                }
                            }
                            details?.website?.let { website ->
                                val shown = runCatching { java.net.URI(website).host?.removePrefix("www.") }.getOrNull() ?: website
                                DetailLink(
                                    Glyphs.Website,
                                    shown,
                                    "placeWebsite",
                                    "Website $shown öffnen"
                                ) { runCatching { uri.openUri(website) } }
                            }
                        }
                    }
                    if (!view.loading) {
                        Text(
                            if (details == null) {
                                "Keine Öffnungszeiten oder Kontaktdaten bekannt."
                            } else {
                                "Angaben laut OpenStreetMap, ohne Gewähr."
                            },
                            style = OpenMaps.type.label,
                            color = colors.muted,
                            modifier = Modifier.testTag("placeSource")
                        )
                    }
                }
            }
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
                        style = OpenMaps.type.title.inControl(),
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
    }
}

@Composable
private fun OpeningHoursBlock(text: String, now: LocalDateTime) {
    val colors = OpenMaps.colors
    val hours = remember(text) { OpeningHours.parse(text) }
    val state = hours?.stateAt(now)
    Row(verticalAlignment = Alignment.Top) {
        Icon(Glyphs.Clock, contentDescription = null, tint = colors.muted, modifier = Modifier.padding(top = 1.dp).size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (state != null) {
                val soon = state is OpenState.Open &&
                    state.until != null &&
                    java.time.temporal.ChronoUnit.MINUTES.between(
                        now,
                        state.until
                    ) <= CLOSING_SOON_MINUTES
                Text(
                    openStateText(state, now),
                    style = OpenMaps.type.body,
                    fontWeight = FontWeight.SemiBold,
                    color = if (state is OpenState.Open && !soon) colors.live else colors.warn,
                    modifier = Modifier.testTag("openState")
                )
            }
            if (hours != null) {
                hours.week(now.toLocalDate()).forEach { day ->
                    // One line per day for TalkBack and tests, not two separate texts.
                    Row(Modifier.padding(top = 4.dp).testTag("openingDay").semantics(mergeDescendants = true) {}) {
                        val weight = if (day.today) FontWeight.SemiBold else FontWeight.Normal
                        Text(
                            day.days,
                            style = OpenMaps.type.note,
                            fontWeight = weight,
                            color = colors.text,
                            modifier = Modifier.width(72.dp)
                        )
                        Text(day.text, style = OpenMaps.type.note, fontWeight = weight, color = colors.text)
                    }
                }
                if (hours.mentionsHolidays) {
                    Text(
                        "An Feiertagen einzelner Bundesländer kann es abweichen.",
                        style = OpenMaps.type.label,
                        color = colors.muted,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            } else {
                Text("Öffnungszeiten", style = OpenMaps.type.note, fontWeight = FontWeight.SemiBold, color = colors.text)
                Text(text, style = OpenMaps.type.note, color = colors.text, modifier = Modifier.testTag("openingHoursText"))
            }
        }
    }
}

@Composable
private fun DetailRow(glyph: ImageVector, text: String, tag: String) {
    val colors = OpenMaps.colors
    Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(glyph, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = OpenMaps.type.bodySmall, color = colors.text, modifier = Modifier.testTag(tag))
    }
}

@Composable
private fun DetailLink(glyph: ImageVector, text: String, tag: String, label: String, open: () -> Unit) {
    val colors = OpenMaps.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClickLabel = label, onClick = open).testTag(tag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(glyph, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = OpenMaps.type.bodySmall, color = colors.accent, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * The line to the destination's place view in the planning: whether it is open now, "Geöffnet bis 20:00" or "Geschlossen
 * · öffnet um 08:00", and "Ort ansehen" at the right; closed at [arrival] or closing right after it, that instead, on two
 * lines if needed. Without known hours only the way to the place view.
 */
@Composable
internal fun DestinationPlaceLine(destination: Endpoint, now: ZonedDateTime, arrival: Instant?, band: Boolean, open: () -> Unit) {
    val colors = OpenMaps.colors
    val status = placeStatus(destination, now, arrival)
    // As a band of its own under the map, or across as a line in the panel, which brings its own sides.
    val line = @Composable {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "Ort ansehen", role = Role.Button, onClick = open)
                .padding(
                    start = if (band) 16.dp else 0.dp,
                    end = if (band) 10.dp else 0.dp,
                    top = 6.dp,
                    bottom = 6.dp
                ).testTag("destinationPlace")
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(Modifier.weight(1f).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                status?.let { PlaceStatusText(it, OpenMaps.type.bodySmall) }
            }
            Text("Ort ansehen", style = OpenMaps.type.bodySmall, color = colors.muted)
            Icon(Glyphs.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.padding(start = 2.dp).size(18.dp))
        }
    }
    if (!band) return line()
    Surface(Modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
        Column {
            HorizontalDivider(color = colors.line)
            line()
        }
    }
}

/** What the planning says about the destination's place: closed or closing at the arrival, else whether it is open now. */
internal sealed interface PlaceStatus {
    /** In few words, where the line is short: the word alone, or that the place is closed or closing at the arrival. */
    val short: String
    class AtArrival(val text: String) : PlaceStatus {
        override val short get() = if (text.startsWith("Bei Ankunft")) "Bei Ankunft geschlossen" else "Schließt kurz nach Ankunft"
    }
    class Now(val word: String, val time: String?, val fine: Boolean) : PlaceStatus {
        override val short get() = word
    }
}

@Composable
internal fun placeStatus(destination: Endpoint, now: ZonedDateTime, arrival: Instant?): PlaceStatus? {
    val local = now.withZoneSameInstant(PlanningZone).toLocalDateTime()
    val hours = remember(destination.hours) { OpeningHours.parse(destination.hours) }
    val state = remember(hours, local.toLocalDate(), local.hour, local.minute) { hours?.stateAt(local) }
    // Closed at arrival, or closing right after it: said instead of the state now, the planning has no second note.
    val note = remember(hours, arrival) { arrival?.let { arrivalLine(hours, it.atZone(PlanningZone).toLocalDateTime()) } }
    return when {
        note != null -> PlaceStatus.AtArrival(note)
        state != null -> openStateShort(state, local).let { (word, time) -> PlaceStatus.Now(word, time, state.openWithoutWarning(local)) }
        else -> null
    }
}

@Composable
internal fun PlaceStatusText(status: PlaceStatus, style: TextStyle, maxLines: Int = Int.MAX_VALUE, short: Boolean = false) {
    val colors = OpenMaps.colors
    // In short the text stays whole and unbroken; TalkBack still hears the whole note.
    val wrap = !short
    when (status) {
        is PlaceStatus.AtArrival -> Text(
            if (short) status.short else status.text,
            style = style,
            softWrap = wrap,
            fontWeight = FontWeight.SemiBold,
            color = colors.warn,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("arrivalNote").semantics {
                contentDescription = "${status.text}, laut OpenStreetMap"
            }
        )
        is PlaceStatus.Now -> Text(
            buildAnnotatedString {
                withStyle(
                    SpanStyle(color = if (status.fine) colors.live else colors.warn, fontWeight = FontWeight.SemiBold)
                ) { append(status.word) }
                if (!short) {
                    status.time?.let {
                        append(" ")
                        append(it)
                    }
                }
            },
            style = style,
            color = colors.text,
            softWrap = wrap,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("destinationOpenState")
        )
    }
}

/** A quiet line when the destination is closed at arrival or closes right after it; OSM hours can be out of date. */
@Composable
internal fun ArrivalNote(destination: Endpoint?, arrival: Instant) {
    val hours = destination?.hours ?: return
    val note = remember(hours, arrival) { arrivalNote(OpeningHours.parse(hours), arrival.atZone(PlanningZone).toLocalDateTime()) } ?: return
    Text(note, style = OpenMaps.type.note, color = OpenMaps.colors.warn, modifier = Modifier.padding(top = 8.dp).testTag("arrivalNote"))
}
