package de.quervia.app.planner

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.quervia.app.about.AboutScreen
import de.quervia.app.map.LocalMapStates
import de.quervia.app.map.RouteMapState
import de.quervia.app.place.HeaderPlace
import de.quervia.app.place.PlaceSheet
import de.quervia.app.place.StopActions
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.TripBar
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.QuickChip
import de.quervia.app.ui.wideWindow
import java.time.Instant

@Composable
internal fun PlannerScreen(
    state: PlannerState,
    style: String,
    model: PlannerViewModel,
    useLocation: () -> Unit,
    centerOnPosition: () -> Unit,
    navigate: (Int?) -> Unit,
    settings: () -> Unit
) {
    // Off touch mode (a hardware keyboard, a D-pad, switch access) Android hands focus cleared from a field straight back to the
    // first focusable, which is the search field: its focus opened the search again, so back never closed it. Letting go of a
    // field moves the focus to an empty place on the screen instead, where it rests without opening anything.
    val resting = remember { FocusRequester() }
    var timeDialog by rememberSaveable { mutableStateOf(false) }
    if (timeDialog) {
        TimeDialog(state.time, model.now(), onDismiss = { timeDialog = false }) { kind, local ->
            model.chooseTime(kind, local).also { if (it == null) timeDialog = false }
        }
    }
    // Hoisted, so a rotation between the layouts keeps where each was scrolled to, the map camera and whether "Hinweise" is open.
    val scrolls = PlannerScrolls(
        list = rememberDepartureAnchor(),
        trip = rememberScrollState(),
        panel = rememberScrollState(),
        notesOpen = rememberSaveable(state.idle) { mutableStateOf(false) }
    )
    val mapState = rememberSaveable(saver = RouteMapState.saver) { RouteMapState() }
    val frame = remember { MapFrame() }
    val planner = Planner(
        state,
        model,
        resting,
        PlannerExits(useLocation, centerOnPosition, navigate, settings),
        scrolls,
        changeTime = { timeDialog = true }
    )
    // One back for the whole planning; the model knows what it closes. The page about Quervia, the place view and the trip keep the
    // focus where it is, so the field still holds it when the search returns from them.
    BackHandler(enabled = state.back != null) {
        if (state.back !in setOf(PlannerBack.CLOSE_ABOUT, PlannerBack.CLOSE_PLACE, PlannerBack.CLOSE_TRIP)) planner.releaseFocus()
        model.back()
    }
    FollowLive(model)
    LaunchedEffect(state.placeView == null) { if (state.placeView == null) frame.placeSheetTop = null }
    // The page about Quervia lies over the planning, which keeps its map below. Meanwhile a screen reader reads only the page, and
    // neither a keyboard nor a D-pad moves into the planning below it.
    // Off touch mode the window hands its focus to the first field when the app starts, and that focus would open the search
    // over the map. Focus that comes in from outside, not asked for by a tap or a requester, rests in the empty place instead.
    Box(
        Modifier.then(if (state.aboutOpen) Modifier.clearAndSetSemantics {} else Modifier)
            .focusProperties {
                onEnter = {
                    when {
                        state.aboutOpen -> cancelFocusChange()
                        requestedFocusDirection != FocusDirection.Enter -> resting.requestFocus()
                    }
                }
            }
            .focusGroup()
    ) {
        // From 600 dp on, the column stands beside the map, which keeps the full height.
        CompositionLocalProvider(LocalMapStates provides mapOf("planner" to mapState)) {
            ProvidePlannerKeyboard { if (wideWindow()) WidePlanner(planner, style, frame) else UprightPlanner(planner, style, frame) }
        }
    }
    if (state.aboutOpen) AboutScreen(state.dataStatus, close = model::closeAbout)
}

/** Keeps the live state of the shown connections up to date while the planning is in front, and asks nothing while it is not. */
@Composable
private fun FollowLive(model: PlannerViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.followLive() } }
}

/** Where the planning screen leads out of itself: to the own position, to the guidance and to the settings. */
internal class PlannerExits(
    val useLocation: () -> Unit,
    val centerOnPosition: () -> Unit,
    val navigate: (Int?) -> Unit,
    val settings: () -> Unit
)

/** How far the list, the chosen trip and the route's panel are scrolled, and whether the route notes are open; kept above both layouts. */
internal class PlannerScrolls(
    val list: DepartureAnchor,
    val trip: ScrollState,
    val panel: ScrollState,
    val notesOpen: MutableState<Boolean>
)

/**
 * What the parts of the planning screen share: the state they lay out, the model they act on, and the focus they let go of.
 * Which view is open and what back does are the model's; the screen lays them out and keeps the focus.
 */
internal class Planner(
    val state: PlannerState,
    val model: PlannerViewModel,
    val resting: FocusRequester,
    val exits: PlannerExits,
    val scrolls: PlannerScrolls,
    val changeTime: () -> Unit
) {
    fun releaseFocus() = resting.requestFocus()

    /** [action], after letting go of the focused field. */
    fun released(action: () -> Unit): () -> Unit = {
        releaseFocus()
        action()
    }

    /** [action] on what was chosen, after letting go of the focused field. */
    fun <T> released(action: (T) -> Unit): (T) -> Unit = {
        releaseFocus()
        action(it)
    }

    /** Starts the guidance along the shown route or connection. */
    fun guide() = exits.navigate(state.expanded)

    /** When the shown route or connection gets there; the header says whether the place is closed then, as the only note. */
    fun arrival(): Instant? = state.arrival(model.now())
}

/**
 * Where the focus rests when a field lets go of it. Beside the fields, never around them: back on a focused field first moves the
 * focus out to an enclosing focus target, and such a step would use up the back that is to close the search.
 */
@Composable
internal fun RestingPlace(resting: FocusRequester) {
    Box(Modifier.size(0.dp).focusRequester(resting).focusTarget())
}

/** The bar at the top edge, as the model chose it. */
@Composable
internal fun PlannerBars(planner: Planner, wide: Boolean) {
    val state = planner.state
    val model = planner.model
    when (state.bar) {
        PlannerBar.SEARCH -> PlannerSearchBar(planner)
        PlannerBar.TRIP -> TripBar(state.destination!!.fieldText(), state.start!!.fieldText(), back = model::closeConnection)
        PlannerBar.HEADER -> RouteHeader(
            state,
            close = planner.released { model.reset() },
            edit = model::edit,
            toggleFavorite = model::toggleFavorite,
            swap = model::swapEndpoints,
            // The header says whether the destination's place is closed at the arrival, an "i" opens it.
            place = if (state.placeInHeader) {
                HeaderPlace(
                    planner.arrival(),
                    planner.released(model::showDestinationPlace)
                )
            } else {
                null
            },
            column = wide,
            regional = RegionalChoice(state.regionalOnly, model::setRegionalOnly)
                .takeIf { state.mode == TravelMode.TRANSIT && state.offersRegionalOnly }
        )
        // The arrow does what back does here: closes the search, returns to the header, or closes the route.
        PlannerBar.FIELDS -> EndpointFields(
            state = state,
            editing = state.complete,
            model = model,
            searching = state.view == PlannerView.SEARCH,
            open = model::openSearch,
            back = planner.released { model.back() },
            column = wide
        )
    }
}

/**
 * The place view keeps the start screen's search at the top, with the way back in place of the magnifier; the name stands once,
 * in the sheet. One place in the tree for both, so the field keeps its focus when the place view closes.
 */
@Composable
private fun PlannerSearchBar(planner: Planner) {
    val state = planner.state
    val model = planner.model
    val placeView = state.placeView
    // Over a place the field stands empty, whatever was searched before; back restores that search with its hits.
    StartSearchBar(
        model,
        state.search?.query.takeIf { placeView == null },
        shown = placeView?.let { "" },
        back = when {
            placeView != null -> BarBack("closePlace", "Ortsansicht schließen", model::closePlace)
            state.view == PlannerView.SEARCH -> BarBack("closeSearch", "Suche schließen", planner.released { model.closeSearch() })
            else -> null
        },
        open = {
            if (placeView == null) {
                model.openSearch(PointSelection.DESTINATION)
            } else {
                model.closePlace()
                model.openSearch(placeView.target)
            }
        },
        // Opened from the planning, an empty "Wohin?" would read as if nothing was planned: a caption names what is shown; start
        // and destination are changed in the planning's header, where back and "Zurück zur Route" lead.
        caption = "Ziel der Route".takeIf { placeView?.planned == true }
    )
}

/** "Mein Standort als Start" and the first saved destinations, beside the fields while a point is missing. */
@Composable
internal fun QuickChips(planner: Planner) {
    val state = planner.state
    if (state.locationChipShown) {
        QuickChip(
            if (state.locating) "Standort wird ermittelt …" else "Mein Standort als Start",
            Glyphs.Locate,
            "useLocation",
            enabled = !state.locating,
            onClick = planner.released(planner.exits.useLocation)
        )
    }
    if (state.savedChipsShown) {
        (state.saved.favorites.take(2).map { it to Glyphs.StarFilled } + state.saved.recents.take(2).map { it to Glyphs.Recent })
            .distinctBy { it.first }.forEach { (endpoint, glyph) ->
                QuickChip(
                    endpoint.fieldText(),
                    glyph,
                    "quickDestination",
                    onClick = planner.released { planner.model.chooseSaved(endpoint) }
                )
            }
    }
}

/** The search's hits and saved destinations, as a list. */
@Composable
internal fun PlannerSearch(planner: Planner, modifier: Modifier, column: Boolean = false) {
    val state = planner.state
    val model = planner.model
    SearchList(
        state,
        target = state.search?.target ?: state.selection,
        choose = planner.released(model::choose),
        retry = model::retrySearch,
        chooseSaved = { endpoint, target ->
            planner.releaseFocus()
            model.chooseSaved(endpoint, target)
        },
        remove = model::removeFavorite,
        undoRemove = model::undoRemoveFavorite,
        clearRecents = model::clearRecents,
        about = planner.released(model::openAbout),
        useLocation = planner.released {
            model.closeSearch(keep = false)
            planner.exits.useLocation()
        },
        modifier = modifier,
        fadeAtEnd = column
    )
}

/** The open place, as the sheet below the map or as the column beside it. */
@Composable
internal fun PlannerPlace(planner: Planner, view: PlaceView, column: Boolean, modifier: Modifier) {
    val state = planner.state
    val model = planner.model
    PlaceSheet(
        view,
        model.now(),
        state.position?.point,
        state.saved.isFavorite(view.place.endpoint()),
        use = planner.released(model::usePlace),
        toggleFavorite = model::togglePlaceFavorite,
        column = column,
        modifier = modifier,
        stop = StopActions(model::loadDepartures, { model.now().toInstant() }) { near ->
            planner.releaseFocus()
            model.showNearStop(near)
        }
    )
}

/** The way back in the bar at the top: from the search's list or from the place view. */
private class BarBack(val tag: String, val label: String, val action: () -> Unit)

/**
 * The search on the start screen, fixed to the top edge in the place and height of the route's header: after choosing a
 * destination only the content of the bar changes.
 */
@Composable
private fun StartSearchBar(
    model: PlannerViewModel,
    query: String?,
    back: BarBack?,
    open: () -> Unit,
    caption: String? = null,
    shown: String? = null
) {
    val colors = Quervia.colors
    Surface(Modifier.fillMaxWidth().testTag("startSearchBar"), color = colors.surface, contentColor = colors.text) {
        Column {
            Row(
                Modifier.statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // While the search is a list or a place is shown, the magnifier becomes the way back.
                if (back != null) {
                    IconButton(onClick = back.action, modifier = Modifier.testTag(back.tag)) {
                        Icon(Glyphs.Back, contentDescription = back.label, tint = colors.text)
                    }
                } else {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        Icon(Glyphs.Search, contentDescription = null, tint = colors.text)
                    }
                }
                // A caption instead of the field, where a search would not fit, e.g. over the place view opened from the planning.
                // Set as the heading of the route's header, so it does not read as an empty field's placeholder.
                if (caption != null) {
                    Text(
                        caption,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp).testTag("barCaption").semantics { heading() }
                    )
                } else {
                    SearchField(
                        PointSelection.DESTINATION, null, active = false, pill = true, query = query, shown = shown,
                        onFocus = open, onType = { model.suggest(PointSelection.DESTINATION, it) },
                        onSearch = { model.search(PointSelection.DESTINATION, it) }
                    )
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}
