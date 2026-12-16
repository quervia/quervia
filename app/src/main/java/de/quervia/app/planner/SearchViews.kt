package de.quervia.app.planner

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.Recovery
import de.quervia.app.data.isOwnPosition
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.map.metersBetween
import de.quervia.app.place.StopLinePills
import de.quervia.app.place.StopSign
import de.quervia.app.transit.StopLine
import de.quervia.app.transit.kind
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.moreBelow
import java.util.Locale

internal val PointSelection.label get() = if (this == PointSelection.START) "Start" else "Ziel"

// No-break space inside the coordinates: a two-line field must not break between them and cut the longitude.
internal fun Endpoint.fieldText() = label ?: String.format(Locale.ROOT, "Kartenpunkt · %.4f,\u00A0%.4f", point.latitude, point.longitude)

/** A saved field's two lines: the name, and for a map point its coordinates to three decimals (about 100 m). */
internal fun Endpoint.fieldParts(): Pair<String, String?> =
    label?.let { it to null } ?: ("Kartenpunkt" to String.format(Locale.ROOT, "%.3f, %.3f", point.latitude, point.longitude))

/**
 * One line of the search, at least 56 dp: symbol, name, kind and place below in muted, on the right the distance or an
 * action such as removing a favourite.
 */
@Composable
internal fun PlaceRow(
    title: String,
    detail: String?,
    glyph: ImageVector,
    tag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    stop: List<StopLine>? = null,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    val colors = Quervia.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, onClick = onClick).testTag(tag)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // A stop: its sign in place of the pin, and its lines below the name.
        if (stop != null) {
            StopSign(Modifier.testTag("stopSign"))
        } else {
            Icon(glyph, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 12.dp)) {
            JoinedText(title, fontWeight = FontWeight.SemiBold, style = Quervia.type.body, color = colors.text)
            stop?.let { StopLinePills(it, Modifier.padding(vertical = 3.dp)) }
            detail?.let { JoinedText(it, style = Quervia.type.note, color = colors.muted) }
        }
        trailing()
    }
}

/** The fine line between rows, starting where the text starts. */
@Composable
internal fun RowLine() = HorizontalDivider(Modifier.padding(start = 52.dp), color = Quervia.colors.line)

@Composable
internal fun ListCaption(text: String) {
    Text(
        text,
        fontWeight = FontWeight.SemiBold,
        style = Quervia.type.note,
        color = Quervia.colors.muted,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp).semantics { heading() }
    )
}

/**
 * The search as a list over the map, for the field of [target]. Without a query it shows the favourites and the recent
 * destinations, for the start "Mein Standort" first; with one the hits with kind, place and distance from the own position.
 */
@Composable
internal fun SearchList(
    state: PlannerState,
    target: PointSelection,
    choose: (Place) -> Unit,
    retry: () -> Unit,
    chooseSaved: (Endpoint, PointSelection) -> Unit,
    remove: (Endpoint) -> Unit,
    clearRecents: () -> Unit,
    about: () -> Unit,
    useLocation: () -> Unit,
    modifier: Modifier = Modifier,
    fadeAtEnd: Boolean = false
) {
    val colors = Quervia.colors
    val search = state.search?.takeIf { it.target == target }
    val scroll = rememberScrollState()
    // In the column the keyboard may leave the list a few rows; a row cut at its end fades, so it reads as more below.
    val end = if (fadeAtEnd) Modifier.moreBelow(scroll, colors.surface) else Modifier
    Surface(modifier.testTag("searchList"), color = colors.surface, contentColor = colors.text) {
        Column(Modifier.fillMaxSize().then(end).verticalScroll(scroll).navigationBarsPadding().imePadding().padding(bottom = 16.dp)) {
            if (search != null) {
                SearchHits(search, state.position?.point, state.dataStatus?.searchArea, choose, retry)
            } else {
                SavedLists(state, target, chooseSaved, remove, clearRecents, about, useLocation)
            }
        }
    }
}

@Composable
private fun SearchHits(search: SearchState, here: MapPoint?, planningArea: String?, choose: (Place) -> Unit, retry: () -> Unit) {
    val colors = Quervia.colors
    Column(Modifier.testTag("searchResults")) {
        // While the next hits load, the last ones stay; a thin bar shows that more is coming, so nothing jumps.
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (search.loading) LinearProgressIndicator(Modifier.fillMaxSize(), color = colors.accent, trackColor = colors.track)
        }
        when {
            search.loading && search.places == null -> Text(
                "Suche nach „${search.query}“ …",
                color = colors.muted,
                modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 16.dp).testTag("searchLoading")
            )
            search.error != null -> Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
                Text(search.error.message, color = colors.warn, modifier = Modifier.testTag("searchError"))
                if (search.error.recovery == Recovery.RETRY) {
                    TextButton(
                        onClick = retry,
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("retrySearch")
                    ) { Text("Erneut versuchen", color = colors.accent) }
                }
            }
            search.places.isNullOrEmpty() -> Text(
                "Keine Treffer für „${search.query}“ im Planungsgebiet${planningArea?.let { " $it" }.orEmpty()}. " +
                    "Die Suche reicht bisher nicht so weit wie die Karte. Anders schreiben oder Punkt auf der Karte antippen.",
                color = colors.text,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp).testTag("searchEmpty")
            )
            else -> search.places.forEachIndexed { index, place ->
                if (index > 0) RowLine()
                PlaceRow(
                    place.name,
                    listOfNotNull(place.kind, place.locality).joinToString(" · ").ifEmpty { null },
                    if (place.station) Glyphs.Transit else Glyphs.Arrive,
                    "searchResult",
                    onClick = { choose(place) },
                    stop = place.lines.takeIf { it.isNotEmpty() }
                ) {
                    // As the crow flies, from the own position only; it tells hits of the same name apart.
                    here?.let {
                        Text(
                            distanceLabel(metersBetween(it, place.point)),
                            style = Quervia.type.note,
                            color = colors.muted,
                            modifier = Modifier.padding(end = 12.dp).testTag("searchDistance")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedLists(
    state: PlannerState,
    target: PointSelection,
    choose: (Endpoint, PointSelection) -> Unit,
    remove: (Endpoint) -> Unit,
    clearRecents: () -> Unit,
    about: () -> Unit,
    useLocation: () -> Unit
) {
    val colors = Quervia.colors
    val saved = state.saved
    Column(Modifier.testTag("savedList")) {
        if (target == PointSelection.START && state.start?.isOwnPosition != true) {
            PlaceRow(
                if (state.locating) "Standort wird ermittelt …" else "Mein Standort als Start",
                null,
                Glyphs.Locate,
                "useLocation",
                onClick = useLocation,
                enabled = !state.locating
            )
            HorizontalDivider(color = colors.line)
        }
        ListCaption("Favoriten")
        if (saved.favorites.isEmpty()) {
            EmptyNote(
                "Noch keine Favoriten. Ein gewähltes Ziel lässt sich oben mit dem Stern merken.",
                "noFavorites"
            )
        }
        saved.favorites.forEachIndexed { index, favorite ->
            if (index > 0) RowLine()
            PlaceRow(favorite.fieldText(), favorite.detail, Glyphs.StarFilled, "favorite", onClick = { choose(favorite, target) }) {
                IconButton(onClick = { remove(favorite) }, modifier = Modifier.testTag("removeFavorite")) {
                    Icon(Glyphs.Close, contentDescription = "${favorite.fieldText()} aus Favoriten entfernen", tint = colors.muted)
                }
            }
        }
        ListCaption("Zuletzt")
        if (saved.recents.isEmpty()) EmptyNote("Keine letzten Ziele.", "noRecents")
        saved.recents.forEachIndexed { index, recent ->
            if (index > 0) RowLine()
            PlaceRow(recent.fieldText(), recent.detail, Glyphs.Recent, "recentDestination", onClick = { choose(recent, target) })
        }
        HorizontalDivider(Modifier.padding(top = 12.dp), color = colors.line)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Nur auf diesem Gerät gespeichert.",
                style = Quervia.type.label,
                color = colors.muted,
                modifier = Modifier.weight(1f).padding(vertical = 14.dp)
            )
            if (saved.recents.isNotEmpty()) {
                TextButton(onClick = clearRecents, modifier = Modifier.heightIn(min = 48.dp).testTag("clearRecents")) {
                    Text("Letzte Ziele löschen", color = colors.accent)
                }
            }
        }
        HorizontalDivider(color = colors.line)
        PlaceRow("Über Quervia", "Version, Quellcode, Impressum, Datenquellen", Glyphs.Info, "aboutQuervia", onClick = about)
    }
}

/** In place of an empty list of saved destinations. */
@Composable
private fun EmptyNote(text: String, tag: String) {
    Text(
        text,
        style = Quervia.type.note,
        color = Quervia.colors.muted,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(tag)
    )
}
