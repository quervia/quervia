package de.quervia.app.place

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.PlanningZone
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import java.time.Instant

/** The destination's place in the route's header: when the shown route or connection gets there, and the way to it. */
internal class HeaderPlace(val arrival: Instant?, val open: () -> Unit)

/**
 * What the planning says about the destination's place: only that it is closed at the arrival or closes soon after it. That it is
 * open says nothing the planning needs.
 */
internal class PlaceStatus(val text: String, val closed: Boolean, private val closes: String? = null) {
    /** In few words, where the line is short. */
    val short get() = if (closed) "Bei Ankunft geschlossen" else text

    /** In the fewest words, where even [short] does not fit a line of its own: when the place closes, without the arrival. */
    val shortest get() = closes?.let { "Schließt um $it" } ?: short
}

@Composable
internal fun placeStatus(destination: Endpoint, arrival: Instant?): PlaceStatus? {
    val hours = remember(destination.hours) { OpeningHours.parse(destination.hours) }
    return remember(hours, arrival) { arrival?.let { arrivalStatus(hours, it) } }
}

internal fun arrivalStatus(hours: OpeningHours?, arrival: Instant): PlaceStatus? {
    val local = arrival.atZone(PlanningZone).toLocalDateTime()
    val line = arrivalLine(hours, local) ?: return null
    return when (val state = hours?.stateAt(local)) {
        is OpenState.Open -> PlaceStatus(line, closed = false, closes = state.until?.let(::clock))
        else -> PlaceStatus(line, closed = state is OpenState.Closed)
    }
}

@Composable
internal fun PlaceStatusText(status: PlaceStatus, style: TextStyle, maxLines: Int = Int.MAX_VALUE, oneLine: String? = null) {
    val colors = Quervia.colors
    val color = if (status.closed) colors.warn else colors.transfer
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!status.closed) {
            Icon(Glyphs.Alert, contentDescription = null, tint = color, modifier = Modifier.padding(end = 4.dp).size(STATUS_ICON))
        }
        // On one line the text stays whole and unbroken.
        Text(
            oneLine ?: status.text,
            style = style,
            softWrap = oneLine == null,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("arrivalNote").semantics { contentDescription = "${status.text}, laut OpenStreetMap" }
        )
    }
}

/** The warning sign before "Schließt um …"; the head leaves room for it. */
internal val STATUS_ICON = 16.dp

/** A quiet line when the destination is closed at arrival or closes right after it; OSM hours can be out of date. */
@Composable
internal fun ArrivalNote(destination: Endpoint?, arrival: Instant) {
    val hours = destination?.hours ?: return
    val note = remember(hours, arrival) { arrivalNote(OpeningHours.parse(hours), arrival.atZone(PlanningZone).toLocalDateTime()) } ?: return
    Text(note, style = Quervia.type.note, color = Quervia.colors.warn, modifier = Modifier.padding(top = 8.dp).testTag("arrivalNote"))
}
