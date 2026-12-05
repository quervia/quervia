package de.quervia.app.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.PlanningZone
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import java.time.Instant
import java.time.ZonedDateTime

/** The destination's place in the header of the column: when the shown route or connection gets there, and the way to it. */
internal class HeaderPlace(val arrival: Instant?, val open: () -> Unit)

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
