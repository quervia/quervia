package de.quervia.app.planner

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.quervia.app.data.SavedDestinations
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.map.MapCover
import de.quervia.app.map.ROUGH_START_ATTRIBUTION
import de.quervia.app.map.RouteMap
import de.quervia.app.place.DestinationPlaceLine
import de.quervia.app.place.HeaderPlace
import de.quervia.app.place.PlaceSheet
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.TripBar
import de.quervia.app.transit.TripSheet
import de.quervia.app.ui.BottomBar
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.ModeSwitch
import de.quervia.app.ui.OpenMaps
import de.quervia.app.ui.Panel
import de.quervia.app.ui.QuickChip
import de.quervia.app.ui.landscape
import de.quervia.app.ui.mapStrip
import de.quervia.app.ui.tripMap
import de.quervia.app.ui.wideWindow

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
    val colors = OpenMaps.colors
    // Off touch mode (a hardware keyboard, a D-pad, switch access) Android hands focus cleared from a field straight back to the
    // first focusable, which is the search field: its focus opened the search again, so back never closed it. Letting go of a
    // field moves the focus to an empty place on the screen instead, where it rests without opening anything.
    val resting = remember { FocusRequester() }
    val releaseFocus = { resting.requestFocus() }
    // Beside the fields, never around them: back on a focused field first moves the focus out to an enclosing focus target, and
    // such a step would use up the back that is to close the search.
    val restingPlace: @Composable () -> Unit = { Box(Modifier.size(0.dp).focusRequester(resting).focusTarget()) }
    var timeDialog by rememberSaveable { mutableStateOf(false) }
    // Which view is open and what back does are the model's; this screen lays them out and keeps the focus.
    val edit = model::edit
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    if (timeDialog) {
        TimeDialog(state.time, model.now(), onDismiss = { timeDialog = false }) { kind, local ->
            model.chooseTime(kind, local).also { if (it == null) timeDialog = false }
        }
    }
    val idle = state.idle
    val view = state.view
    val searching = view == PlannerView.SEARCH
    val chipsShown = state.chipsShown
    val savedRowShown = state.savedRowShown
    // Bus and train: a map strip above the list. Bicycle and car: the map takes the height, with the panel below it.
    val listShown = state.listShown
    // A tapped connection opens as the view of the chosen trip, in place of the list; back returns to the list where it was.
    val trip = state.trip
    // Hoisted, so a rotation between the layouts keeps where each was scrolled to.
    val listScroll = rememberScrollState()
    val tripScroll = rememberScrollState()
    val panelScroll = rememberScrollState()
    val close = {
        releaseFocus()
        model.reset()
    }
    val closeSearch = {
        releaseFocus()
        model.closeSearch()
    }
    val openSearch = model::openSearch
    // One back for the whole planning; the model knows what it closes. The place view and the trip keep the focus where it is, so
    // the field still holds it when the search returns from a place.
    BackHandler(enabled = state.back != null) {
        if (state.back != PlannerBack.CLOSE_PLACE && state.back != PlannerBack.CLOSE_TRIP) releaseFocus()
        model.back()
    }
    // From 600 dp on, the column stands beside the map, which keeps the full height.
    val wide = wideWindow()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    // Across, the map runs under the status bar and, on its far side, under the navigation buttons; framing keeps clear of both.
    val statusBarPx = WindowInsets.statusBars.getTop(density).toFloat()
    val endBarPx = WindowInsets.safeDrawing.only(WindowInsetsSides.End).run {
        if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) {
            getRight(
                density,
                layoutDirection
            )
        } else {
            getLeft(density, layoutDirection)
        }
    }.toFloat()
    // Where the controls over the map end, in window pixels, so framing keeps start and destination clear of them.
    var mapBounds by remember { mutableStateOf<Rect?>(null) }
    var topControlsEnd by remember { mutableStateOf<Float?>(null) }
    var attributionTop by remember { mutableStateOf<Float?>(null) }
    var centerButtonTop by remember { mutableStateOf<Float?>(null) }
    val cover = mapBounds?.let { map ->
        val bottom = listOfNotNull(attributionTop, centerButtonTop.takeIf { wide || !listShown }).minOrNull() ?: return@let null
        // Across, a start just below the status bar would crowd it and hide its town's name: the same air there as at the sides.
        if (wide) {
            return@let MapCover(
                maxOf(0f, statusBarPx - map.top) + 16 * density.density,
                maxOf(0f, map.bottom - bottom),
                right = endBarPx
            )
        }
        val top = if (chipsShown) topControlsEnd ?: return@let null else map.top
        MapCover(maxOf(0f, top - map.top), maxOf(0f, map.bottom - bottom))
    }
    // Where the place sheet ends, while it is open: the map frames the place once it has made room for the sheet. Across the
    // place view is the column beside the map, which never takes the map's room.
    var placeSheetTop by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(state.placeView == null) { if (state.placeView == null) placeSheetTop = null }
    val placeCover = cover?.takeIf {
        state.placeView != null && (wide || placeSheetTop?.let { top -> mapBounds!!.bottom <= top + 1f } == true)
    }
    val placeView = state.placeView
    // The destination's place stays at hand in the planning: below the map strip, or above the panel. Across, a band
    // of its own would leave the map a sliver, so it becomes the first line of the scrolling panel or list instead; so in the column.
    val placeLineShown = state.placeLineShown
    val across = wide || landscape()
    // Whether the place is open when the shown route or connection gets there; the line then says it, as the only note.
    val arrival = if (state.mode == TravelMode.TRANSIT) {
        state.shownConnection?.arrival
    } else {
        state.route?.let { model.now().plusSeconds(it.seconds.toLong()).toInstant() }
    }
    val placeLine: @Composable (Boolean) -> Unit = { band ->
        state.destination?.let {
            DestinationPlaceLine(it, model.now(), arrival, band, open = {
                releaseFocus()
                model.showDestinationPlace()
            })
        }
    }
    // In the column the line gives the list its room: the header says whether the place is open, an "i" opens it.
    val placeInPanel: (@Composable () -> Unit)? = if (placeLineShown && across && !wide) {
        { placeLine(false) }
    } else {
        null
    }
    val placeInHeader = if (placeLineShown && wide) {
        HeaderPlace(arrival) {
            releaseFocus()
            model.showDestinationPlace()
        }
    } else {
        null
    }
    // The place view keeps the start screen's search at the top, with the way back in place of the magnifier; the name stands
    // once, in the sheet. One place in the tree for both, so the field keeps its focus when the place view closes.
    val bars: @Composable () -> Unit = {
        // Over a place the field stands empty, whatever was searched before: the name stands once, in the sheet; back
        // restores that search with its hits.
        if (state.bar == PlannerBar.SEARCH) {
            StartSearchBar(
                model,
                state.search?.query.takeIf { placeView == null },
                shown = placeView?.let { "" },
                back = when {
                    placeView != null -> BarBack("closePlace", "Ortsansicht schließen", model::closePlace)
                    searching -> BarBack("closeSearch", "Suche schließen", closeSearch)
                    else -> null
                },
                open = {
                    if (placeView == null) {
                        openSearch(PointSelection.DESTINATION)
                    } else {
                        model.closePlace()
                        openSearch(placeView.target)
                    }
                },
                // Opened from the planning, an empty "Wohin?" would read as if nothing was planned: a caption names what is shown;
                // start and destination are changed in the planning's header, where back and "Zurück zur Route" lead.
                caption = "Ziel der Route".takeIf { placeView?.planned == true }
            )
        }
        if (state.bar == PlannerBar.TRIP) TripBar(state.destination!!.fieldText(), state.start!!.fieldText(), back = model::closeConnection)
        if (state.bar == PlannerBar.HEADER) {
            RouteHeader(
                state,
                close = close,
                edit = edit,
                toggleFavorite = model::toggleFavorite,
                swap = model::swapEndpoints,
                place = placeInHeader,
                now = model.now(),
                column = wide
            )
        }
        // The arrow does what back does here: closes the search, returns to the header, or closes the route.
        if (state.bar == PlannerBar.FIELDS) {
            EndpointFields(
                state = state,
                editing = state.complete,
                model = model,
                searching = searching,
                open = openSearch,
                back = {
                    releaseFocus()
                    model.back()
                }
            )
        }
    }
    val map: @Composable (Boolean) -> Unit = { strip ->
        RouteMap(
            style, state, {
                releaseFocus()
                model.place(it)
            }, Modifier.fillMaxSize().testTag("map"), onCenter = model::mapMoved,
            cover = cover, onRecentered = model::recentered, onPlace = { name, point ->
                releaseFocus()
                model.showMapPlace(name, point)
            },
            placeCover = placeCover, onTouched = model::mapTouched, strip = strip, trip = trip != null,
            frameKey = if (wide) 31 * statusBarPx.toInt() + endBarPx.toInt() else 0
        )
    }
    val quickChips: @Composable () -> Unit = {
        if (state.locationChipShown) {
            QuickChip(
                if (state.locating) "Standort wird ermittelt …" else "Mein Standort als Start",
                Glyphs.Locate,
                "useLocation",
                enabled = !state.locating
            ) {
                releaseFocus()
                useLocation()
            }
        }
        if (state.savedChipsShown) {
            (state.saved.favorites.take(2).map { it to Glyphs.StarFilled } + state.saved.recents.take(2).map { it to Glyphs.Recent })
                .distinctBy { it.first }.forEach { (endpoint, glyph) ->
                    QuickChip(endpoint.fieldText(), glyph, "quickDestination") {
                        releaseFocus()
                        model.chooseSaved(endpoint)
                    }
                }
        }
    }
    val search: @Composable (Modifier) -> Unit = { modifier ->
        SearchList(
            state, target = state.search?.target ?: state.selection,
            choose = {
                releaseFocus()
                model.choose(it)
            }, retry = model::retrySearch,
            chooseSaved = { endpoint, target ->
                releaseFocus()
                model.chooseSaved(endpoint, target)
            },
            remove = model::removeFavorite, clearRecents = model::clearRecents,
            useLocation = {
                releaseFocus()
                model.closeSearch(keep = false)
                useLocation()
            },
            modifier = modifier
        )
    }
    val guide = { navigate(state.expanded) }
    if (wide) {
        // The column is as wide as the phone upright and keeps clear of a camera cut-out or the navigation buttons at its side;
        // the map beside it may run under the system bars.
        val startSide = WindowInsets.safeDrawing.only(WindowInsetsSides.Start)
        val columnWidth = COLUMN_WIDTH + startSide.asPaddingValues().calculateStartPadding(layoutDirection)
        val mapBars = WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom).asPaddingValues()
        val mapBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Box(Modifier.fillMaxSize()) {
            restingPlace()
            Box(Modifier.fillMaxSize().padding(start = columnWidth).onGloballyPositioned { mapBounds = it.boundsInWindow() }) {
                map(false)
                MapAttribution(
                    state.roughStart && idle,
                    Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = mapBottom + 8.dp)
                        .onGloballyPositioned { attributionTop = it.boundsInWindow().top }
                )
                // In the corner of the map away from the column.
                CenterButton(
                    state.position != null,
                    {
                        releaseFocus()
                        centerOnPosition()
                    },
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = mapBars.calculateEndPadding(layoutDirection) + 16.dp, bottom = mapBottom + 16.dp)
                        .onGloballyPositioned { centerButtonTop = it.boundsInWindow().top }
                )
            }
            // The search stays a list over the whole width: the column widens, so the field keeps its place and its focus.
            Row(
                Modifier.fillMaxHeight().then(if (searching) Modifier.fillMaxWidth() else Modifier.width(columnWidth))
                    .background(colors.surface).testTag("planColumn")
            ) {
                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .windowInsetsPadding(if (searching) WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal) else startSide)
                        .then(
                            if (searching) Modifier else Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End))
                        )
                ) {
                    bars()
                    if (searching) {
                        search(Modifier.weight(1f).fillMaxWidth())
                    } else {
                        if (chipsShown) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(
                                    rememberScrollState()
                                ).padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) { quickChips() }
                        }
                        state.locationNotice?.let {
                            LocationNotice(
                                it,
                                model::dismissLocationNotice,
                                Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                        when {
                            placeView != null -> PlaceSheet(
                                placeView,
                                model.now(),
                                state.position?.point,
                                state.saved.isFavorite(placeView.place.endpoint()),
                                use = {
                                    releaseFocus()
                                    model.usePlace()
                                },
                                toggleFavorite = model::togglePlaceFavorite,
                                column = true,
                                modifier = Modifier.weight(1f)
                            )
                            trip != null -> TripSheet(
                                trip,
                                state.requestedAt?.toInstant(),
                                guide = guide,
                                modifier = Modifier.weight(1f),
                                scroll = tripScroll,
                                headScrolls = true
                            )
                            listShown -> ConnectionList(
                                state, model, changeTime = { timeDialog = true }, edit = edit, settings = settings,
                                top = placeInPanel, arrivalInLine = placeLineShown, scroll = listScroll, divider = false, oneLine = true,
                                modifier = Modifier.weight(
                                    1f
                                )
                            )
                            !idle -> RoutePanel(
                                state = state,
                                choosing = view == PlannerView.CHOOSING,
                                model = model,
                                navigate = navigate,
                                changeTime = { timeDialog = true },
                                edit = edit,
                                settings = settings,
                                top = placeInPanel,
                                arrivalInLine = placeLineShown,
                                scroll = panelScroll,
                                column = true,
                                modifier = Modifier.weight(1f)
                            )
                            else -> SavedColumn(state.saved, choose = {
                                releaseFocus()
                                model.chooseSaved(it)
                            }, modifier = Modifier.weight(1f))
                        }
                        if (!idle && placeView == null && trip == null) ModeSwitch(state, model::selectMode, column = true)
                    }
                }
                if (!searching) VerticalDivider(color = colors.line)
            }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        restingPlace()
        bars()
        // Over the map strip of the connections, changed from the header, the quick choices would hide the strip.
        if (chipsShown && listShown) {
            Row(
                Modifier.fillMaxWidth().background(colors.surface).horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp).onGloballyPositioned { topControlsEnd = it.boundsInWindow().bottom },
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) { quickChips() }
        }
        // One place in the tree for the map in every layout, so it keeps its camera when the layout changes.
        Box(
            Modifier.fillMaxWidth().then(
                if (trip != null) {
                    Modifier.height(tripMap())
                } else if (listShown) {
                    Modifier.height(mapStrip())
                } else {
                    Modifier.weight(1f)
                }
            )
                .onGloballyPositioned { mapBounds = it.boundsInWindow() }
        ) {
            map(listShown)
            // Without the row of saved destinations the map reaches the bottom edge, so its controls keep clear of the system bar.
            val bottomInset = if (idle && !savedRowShown && placeView == null) navigationBar else 0.dp
            MapAttribution(
                state.roughStart && idle,
                Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = bottomInset + 8.dp)
                    .onGloballyPositioned { attributionTop = it.boundsInWindow().top }
            )
            // The strip above the connections is a preview of the route; the own position is a matter of the full map.
            if (!listShown) {
                CenterButton(
                    state.position != null,
                    {
                        releaseFocus()
                        centerOnPosition()
                    },
                    Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = bottomInset + 16.dp)
                        .onGloballyPositioned { centerButtonTop = it.boundsInWindow().top }
                )
            }
            // Scrolls within the map, so large system fonts never push hits or hints under the panel below it.
            if (!listShown) {
                Column(
                    Modifier.fillMaxWidth().then(if (bottomInset > 0.dp) Modifier.padding(bottom = bottomInset) else Modifier)
                        .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (chipsShown) {
                        Row(
                            Modifier.horizontalScroll(
                                rememberScrollState()
                            ).onGloballyPositioned { topControlsEnd = it.boundsInWindow().bottom },
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) { quickChips() }
                    }
                    state.locationNotice?.let { LocationNotice(it, model::dismissLocationNotice) }
                }
            }
            // The search covers the map, which keeps its place in the tree and its camera.
            if (searching) search(Modifier.matchParentSize())
        }
        if (placeLineShown && !across) placeLine(true)
        if (placeView != null) {
            PlaceSheet(
                placeView,
                model.now(),
                state.position?.point,
                state.saved.isFavorite(placeView.place.endpoint()),
                use = {
                    releaseFocus()
                    model.usePlace()
                },
                toggleFavorite = model::togglePlaceFavorite,
                modifier = Modifier.onGloballyPositioned { placeSheetTop = it.boundsInWindow().top }
            )
        } else if (trip != null) {
            TripSheet(trip, state.requestedAt?.toInstant(), guide = guide, modifier = Modifier.weight(1f), scroll = tripScroll)
        } else if (listShown) {
            ConnectionList(
                state, model, changeTime = { timeDialog = true }, edit = edit, settings = settings,
                top = placeInPanel, arrivalInLine = placeLineShown, scroll = listScroll, modifier = Modifier.weight(1f)
            )
        } else if (!idle && !searching) {
            RoutePanel(
                state = state,
                choosing = view == PlannerView.CHOOSING,
                model = model,
                navigate = navigate,
                changeTime = { timeDialog = true },
                edit = edit,
                settings = settings,
                top = placeInPanel,
                arrivalInLine = placeLineShown,
                scroll = panelScroll
            )
        }
        if (!idle && !searching && placeView == null && trip == null) ModeSwitch(state, model::selectMode)
        if (savedRowShown) {
            SavedRow(state.saved, choose = {
                releaseFocus()
                model.chooseSaved(it)
            })
        }
    }
}

/** The way back in the bar at the top: from the search's list or from the place view. */
private class BarBack(val tag: String, val label: String, val action: () -> Unit)

/** The one size DESIGN.md names as set in place instead of a type step: the attribution on the map. */
private val ATTRIBUTION_SIZE = 10.sp

/** The map's attribution in its corner, and DB-IP's name where the map shows the city found for the IP address (CC BY 4.0). */
@Composable
private fun MapAttribution(roughStart: Boolean, modifier: Modifier) {
    val colors = OpenMaps.colors
    Surface(modifier, shape = RoundedCornerShape(6.dp), color = colors.surface.copy(alpha = .9f)) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
            Text(MAP_ATTRIBUTION, fontSize = ATTRIBUTION_SIZE, color = colors.muted)
            if (roughStart) {
                Text(
                    ROUGH_START_ATTRIBUTION,
                    fontSize = ATTRIBUTION_SIZE,
                    color = colors.muted,
                    modifier = Modifier.testTag("roughStartMapAttribution")
                )
            }
        }
    }
}

/** "Zur Position" in the lower corner of the map. */
@Composable
private fun CenterButton(located: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = OpenMaps.colors
    Surface(
        onClick = onClick,
        modifier = modifier.size(52.dp).testTag("centerOnPosition"),
        shape = RoundedCornerShape(26.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.control)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Glyphs.Locate, contentDescription = "Karte auf meinen Standort", tint = if (located) colors.accent else colors.text)
        }
    }
}

@Composable
private fun LocationNotice(notice: String, dismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = OpenMaps.colors
    Panel(modifier) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(notice, Modifier.weight(1f).testTag("locationNotice"), style = OpenMaps.type.note)
            TextButton(onClick = dismiss, modifier = Modifier.testTag("dismissLocationNotice")) { Text("OK", color = colors.accent) }
        }
    }
}

/**
 * Across, the saved destinations stand as rows in the column below the search, favourites first, then the recent ones; a tap
 * plans to the destination. Without any, a quiet line says how to begin.
 */
@Composable
private fun SavedColumn(saved: SavedDestinations, choose: (Endpoint) -> Unit, modifier: Modifier) {
    val colors = OpenMaps.colors
    val recents = saved.recents.filterNot(saved::isFavorite)
    val any = saved.favorites.isNotEmpty() || recents.isNotEmpty()
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)
            .then(if (any) Modifier.testTag("savedRow") else Modifier)
    ) {
        if (!any) {
            Text(
                "Ziel suchen oder auf die Karte tippen.",
                color = colors.muted,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(16.dp).testTag("startHint")
            )
        }
        for ((caption, entries, tag) in listOf(
            Triple("Favoriten", saved.favorites, "savedFavorites"),
            Triple("Zuletzt", recents, "savedRecents")
        )) {
            if (entries.isEmpty()) continue
            Column(Modifier.testTag(tag)) {
                ListCaption(caption)
                entries.forEachIndexed { index, endpoint ->
                    if (index > 0) RowLine()
                    PlaceRow(
                        endpoint.fieldText(),
                        endpoint.detail,
                        if (caption == "Favoriten") Glyphs.StarFilled else Glyphs.Recent,
                        "quickDestination",
                        onClick = { choose(endpoint) }
                    )
                }
            }
        }
    }
}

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
    val colors = OpenMaps.colors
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

/**
 * Favourites, then the recent destinations, at the thumb on the start screen, in the form of the mode switch's fields. Each
 * field is as wide as its name, up to 160 dp; the row scrolls sideways and the cut last field shows that it goes on. A tap plans to
 * the destination. The whole lists, with removing and clearing, are in the search.
 */
@Composable
private fun SavedRow(saved: SavedDestinations, choose: (Endpoint) -> Unit) {
    val entries = saved.favorites.map { it to "Favorit" } + saved.recents.filterNot(saved::isFavorite).map { it to "Zuletzt" }
    BottomBar {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).navigationBarsPadding().horizontalScroll(rememberScrollState())
                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 12.dp).testTag("savedRow"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((endpoint, kind) in entries) {
                SavedField(
                    kind,
                    endpoint.fieldText(),
                    "quickDestination",
                    "Route planen"
                ) { choose(endpoint) }
            }
        }
    }
}

@Composable
private fun SavedField(kind: String, name: String, tag: String, action: String, onClick: () -> Unit) {
    val colors = OpenMaps.colors
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.widthIn(max = 160.dp).fillMaxHeight().heightIn(min = 48.dp).clip(shape).border(1.dp, colors.control, shape)
            .clickable(
                onClickLabel = action,
                role = Role.Button,
                onClick = onClick
            ).testTag(tag).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(kind, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.muted, maxLines = 1)
        Text(
            name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
