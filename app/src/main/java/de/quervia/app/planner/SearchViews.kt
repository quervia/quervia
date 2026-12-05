package de.quervia.app.planner

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.Recovery
import de.quervia.app.data.isOwnPosition
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.map.metersBetween
import de.quervia.app.transit.kind
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import java.util.Locale

internal val PointSelection.label get() = if (this == PointSelection.START) "Start" else "Ziel"

private val PointSelection.fieldTag get() = if (this == PointSelection.START) "startField" else "destinationField"

private const val MAX_SEARCH_LENGTH = 200

internal fun Endpoint.fieldText() = label ?: String.format(Locale.ROOT, "Kartenpunkt · %.4f, %.4f", point.latitude, point.longitude)

@Composable
internal fun SearchField(
    target: PointSelection,
    endpoint: Endpoint?,
    active: Boolean,
    pill: Boolean = false,
    query: String? = null,
    shown: String? = null,
    onFocus: () -> Unit,
    onType: (String) -> Unit,
    onSearch: (String) -> Unit
) {
    val colors = OpenMaps.colors
    val label = target.label
    val tag = target.fieldTag
    // The place view replaces the bar for a while; coming back to the hits, the field shows what was searched.
    // [shown] names the place open below the field; when it closes, the field shows the search again.
    var value by rememberSaveable(endpoint, shown, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(endpoint?.fieldText() ?: shown ?: query.orEmpty()))
    }
    val text = value.text
    // Tapping a field that holds a chosen point selects its text, so typing replaces it; the tap's own cursor comes after.
    var selectOnFocus by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val searchable = text.trim().length >= 2
    val submit = {
        if (searchable) {
            keyboard?.hide()
            onSearch(text)
        }
    }
    TextField(
        value = value,
        onValueChange = { next ->
            val typed = next.text.filterNot(Char::isISOControl).take(MAX_SEARCH_LENGTH)
            when {
                selectOnFocus && typed == text -> {
                    value = next.copy(selection = TextRange(0, text.length))
                }
                typed == next.text -> {
                    value = next
                }
                else -> {
                    value = TextFieldValue(typed, TextRange(typed.length))
                }
            }
            selectOnFocus = false
            if (typed != text) onType(typed)
        },
        modifier = Modifier.fillMaxWidth().testTag(tag).onFocusChanged {
            if (it.isFocused) {
                onFocus()
                if (endpoint != null && text.isNotEmpty()) {
                    value = value.copy(selection = TextRange(0, text.length))
                    selectOnFocus = true
                }
            } else {
                selectOnFocus = false
            }
        },
        label = {
            Text(
                when {
                    active -> "$label · Suche oder Karte"
                    // The start screen's bar keeps its question while typing.
                    pill || target == PointSelection.DESTINATION && text.isEmpty() -> "Wohin?"
                    else -> label
                }
            )
        },
        placeholder = { Text("Adresse, Ort oder Haltestelle") },
        // The start screen's bar draws the magnifier or the back arrow beside the field.
        leadingIcon = if (pill) {
            null
        } else {
            {
                val dot = if (active) colors.accent else colors.muted
                Box(
                    Modifier.size(12.dp).then(
                        if (target == PointSelection.DESTINATION) {
                            Modifier.background(dot, RoundedCornerShape(6.dp))
                        } else {
                            Modifier.border(2.dp, dot, RoundedCornerShape(6.dp))
                        }
                    )
                )
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }),
        trailingIcon = {
            if (pill && !searchable) return@TextField
            IconButton(onClick = submit, enabled = searchable, modifier = Modifier.testTag("${tag}Search")) {
                Icon(Glyphs.Search, contentDescription = "$label suchen", tint = if (searchable) colors.text else colors.line)
            }
        },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            focusedLabelColor = colors.accent, unfocusedLabelColor = colors.muted, cursorColor = colors.accent,
            focusedTextColor = colors.text, unfocusedTextColor = colors.text
        )
    )
}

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
    trailing: @Composable RowScope.() -> Unit = {}
) {
    val colors = OpenMaps.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, onClick = onClick).testTag(tag)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(glyph, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 12.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = OpenMaps.type.body, color = colors.text)
            detail?.let { Text(it, style = OpenMaps.type.note, color = colors.muted) }
        }
        trailing()
    }
}

/** The fine line between rows, starting where the text starts. */
@Composable
internal fun RowLine() = HorizontalDivider(Modifier.padding(start = 52.dp), color = OpenMaps.colors.line)

@Composable
internal fun ListCaption(text: String) {
    Text(
        text,
        fontWeight = FontWeight.SemiBold,
        style = OpenMaps.type.note,
        color = OpenMaps.colors.muted,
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
    useLocation: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = OpenMaps.colors
    val search = state.search?.takeIf { it.target == target }
    Surface(modifier.testTag("searchList"), color = colors.surface, contentColor = colors.text) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(bottom = 16.dp)) {
            if (search != null) {
                SearchHits(search, state.position?.point, state.dataStatus?.searchArea, choose, retry)
            } else {
                SavedLists(state, target, chooseSaved, remove, clearRecents, useLocation)
            }
        }
    }
}

@Composable
private fun SearchHits(search: SearchState, here: MapPoint?, planningArea: String?, choose: (Place) -> Unit, retry: () -> Unit) {
    val colors = OpenMaps.colors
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
                    onClick = { choose(place) }
                ) {
                    // As the crow flies, from the own position only; it tells hits of the same name apart.
                    here?.let {
                        Text(
                            distanceLabel(metersBetween(it, place.point)),
                            style = OpenMaps.type.note,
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
    useLocation: () -> Unit
) {
    val colors = OpenMaps.colors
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
            Text(
                "Noch keine Favoriten. Ein gewähltes Ziel lässt sich oben mit dem Stern merken.",
                style = OpenMaps.type.note,
                color = colors.muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("noFavorites")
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
        if (saved.recents.isEmpty()) {
            Text(
                "Keine letzten Ziele.",
                style = OpenMaps.type.note,
                color = colors.muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("noRecents")
            )
        }
        saved.recents.forEachIndexed { index, recent ->
            if (index > 0) RowLine()
            PlaceRow(recent.fieldText(), recent.detail, Glyphs.Recent, "recentDestination", onClick = { choose(recent, target) })
        }
        HorizontalDivider(Modifier.padding(top = 12.dp), color = colors.line)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Nur auf diesem Gerät gespeichert.",
                style = OpenMaps.type.label,
                color = colors.muted,
                modifier = Modifier.weight(1f).padding(vertical = 14.dp)
            )
            if (saved.recents.isNotEmpty()) {
                TextButton(onClick = clearRecents, modifier = Modifier.heightIn(min = 48.dp).testTag("clearRecents")) {
                    Text("Letzte Ziele löschen", color = colors.accent)
                }
            }
        }
    }
}
