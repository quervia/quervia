package de.quervia.app.planner

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import de.quervia.app.data.MapPoint
import de.quervia.app.map.LocalMapReady
import de.quervia.app.map.LocalNameCover
import de.quervia.app.map.LocalStopTap
import de.quervia.app.map.MapPlace
import de.quervia.app.map.NameCover
import de.quervia.app.map.NeedleInCorner
import de.quervia.app.map.RouteMap
import de.quervia.app.map.RouteNames
import de.quervia.app.map.stopTextSize
import de.quervia.app.transit.TripSheet
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.ModeSwitch
import de.quervia.app.ui.Panel
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.StatusBarGround
import de.quervia.app.ui.TripMapFit
import de.quervia.app.ui.fadeAfter
import de.quervia.app.ui.mapStrip
import de.quervia.app.ui.tripMap
import org.maplibre.android.maps.MapLibreMap

/**
 * Across: the column stands beside the map, as wide as the phone upright, and keeps clear of a camera cut-out or the navigation
 * buttons at its side; the map beside it may run under the system bars.
 */
@Composable
internal fun WidePlanner(planner: Planner, style: String, frame: MapFrame) {
    val colors = Quervia.colors
    val searching = planner.state.view == PlannerView.SEARCH
    val startSide = WindowInsets.safeDrawing.only(WindowInsetsSides.Start)
    val columnWidth = COLUMN_WIDTH + startSide.asPaddingValues().calculateStartPadding(LocalLayoutDirection.current)
    Box(Modifier.fillMaxSize()) {
        RestingPlace(planner.resting)
        // Before the map, so Tab goes from the resting place to the field first, as upright; drawn over the map all the same.
        // The search stays in the column like everything else across: the field keeps its place and the map stays beside it.
        Row(Modifier.zIndex(1f).fillMaxHeight().width(columnWidth).background(colors.surface).testTag("planColumn")) {
            // While searching the keyboard takes its height from the column, so the fields above it can give way; the list inside then
            // finds the keyboard's insets used up and does not count them twice. Not otherwise: a keyboard over a dialog would
            // squeeze the column behind it.
            Column(
                Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(startSide)
                    .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End))
                    .then(if (searching) Modifier.imePadding() else Modifier)
            ) {
                PlannerBars(planner, wide = true)
                if (searching) PlannerSearch(planner, Modifier.weight(1f).fillMaxWidth(), column = true) else PlannerColumn(planner)
            }
            VerticalDivider(color = colors.line)
        }
        WideMap(planner, style, frame, Modifier.fillMaxSize().padding(start = columnWidth))
    }
}

/** The map beside the column, with its attribution and "Zur Position" in the corners away from the column. */
@Composable
private fun WideMap(planner: Planner, style: String, frame: MapFrame, modifier: Modifier) {
    val state = planner.state
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val endSide = WindowInsets.safeDrawing.only(WindowInsetsSides.End)
    val summary = state.view == PlannerView.CONNECTIONS && state.listed
    var summaryBottom by remember(summary) { mutableFloatStateOf(0f) }
    // Across, the map runs under the status bar and, on its far side, under the navigation buttons; framing keeps clear of both.
    // A start just below the status bar would crowd it and hide its town's name: the same air there as at the sides.
    val beside = BesideColumn(
        statusBar = maxOf(WindowInsets.statusBars.getTop(density).toFloat(), summaryBottom),
        end = endSide.run {
            if (layoutDirection == LayoutDirection.Ltr) getRight(density, layoutDirection) else getLeft(density, layoutDirection)
        }.toFloat(),
        air = 16 * density.density
    )
    val mapBars = WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom).asPaddingValues()
    val mapBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(modifier.onGloballyPositioned { frame.map = it.boundsInWindow() }) {
        PlannerMap(planner, style, frame, beside, strip = false)
        StatusBarGround()
        if (summary) {
            Surface(
                Modifier.onGloballyPositioned { summaryBottom = it.boundsInWindow().bottom },
                color = Quervia.colors.surface,
                contentColor = Quervia.colors.text
            ) {
                Box(Modifier.statusBarsPadding().windowInsetsPadding(endSide)) {
                    MapConnectionHeader(state, column = true)
                }
            }
        }
        MapAttribution(
            state.roughStart && state.idle,
            frame.map,
            Modifier.align(Alignment.BottomStart)
                .padding(start = 12.dp, end = mapBars.calculateEndPadding(layoutDirection) + BESIDE_CENTER, bottom = mapBottom + 8.dp)
                .onGloballyPositioned { frame.attributionTop = it.boundsInWindow().top }
        )
        CenterButton(
            state.position != null,
            planner.released(planner.exits.centerOnPosition),
            Modifier.align(Alignment.BottomEnd)
                .padding(end = mapBars.calculateEndPadding(layoutDirection) + 16.dp, bottom = mapBottom + 16.dp)
                .onGloballyPositioned { frame.centerButtonTop = it.boundsInWindow().top }
        )
    }
}

/** The column's content below the bar, while no search covers it. */
@Composable
private fun ColumnScope.PlannerColumn(planner: Planner) {
    val state = planner.state
    val model = planner.model
    val panelShown = state.view == PlannerView.ROUTE || state.view == PlannerView.CHOOSING
    val chipsInPanel = state.chipsShown && panelShown && fieldsCrowdTheColumn(state)
    if (state.chipsShown && !chipsInPanel) ColumnChips(planner, Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    val noticeRoom = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    state.walkNotice?.let { MapNotice(it, "walkNotice", model::dismissWalkNotice, noticeRoom) }
    state.locationNotice?.let { MapNotice(it, "locationNotice", model::dismissLocationNotice, noticeRoom) }
    ColumnSheet(planner, chipsInPanel)
    if (state.modeSwitchShown) ModeSwitch(state, model::selectMode, column = true)
}

/** What fills the column: the place, the chosen trip, the connections, the route's panel, or the saved destinations. */
@Composable
private fun ColumnScope.ColumnSheet(planner: Planner, chipsInPanel: Boolean) {
    val state = planner.state
    val model = planner.model
    val placeView = state.placeView
    val trip = state.trip
    val rest = Modifier.weight(1f)
    val chips: @Composable () -> Unit = { ColumnChips(planner, Modifier.padding(bottom = 10.dp)) }
    when {
        placeView != null -> PlannerPlace(planner, placeView, column = true, modifier = rest)
        trip != null -> TripSheet(
            trip,
            state.requestedAt?.toInstant(),
            minuteNow { model.now().toInstant() },
            guide = planner::guide,
            modifier = rest,
            scroll = planner.scrolls.trip,
            column = true
        )
        state.listShown -> ConnectionList(
            state,
            model,
            changeTime = planner.changeTime,
            edit = model::edit,
            settings = planner.exits.settings,
            anchor = planner.scrolls.list,
            oneLine = true,
            modifier = rest
        )
        !state.idle -> RoutePanel(
            state = state,
            choosing = state.view == PlannerView.CHOOSING,
            model = model,
            navigate = planner.exits.navigate,
            changeTime = planner.changeTime,
            edit = model::edit,
            settings = planner.exits.settings,
            scroll = planner.scrolls.panel,
            notesOpen = planner.scrolls.notesOpen,
            column = true,
            modifier = rest,
            top = chips.takeIf { chipsInPanel }
        )
        else -> SavedColumn(state.saved, choose = planner.released<Endpoint> { model.chooseSaved(it) }, modifier = rest)
    }
}

/** Upright: the bar at the top, the map, and below it the place, the trip, the list or the route's panel. */
@Composable
internal fun UprightPlanner(planner: Planner, style: String, frame: MapFrame) {
    val state = planner.state
    Column(Modifier.fillMaxSize()) {
        RestingPlace(planner.resting)
        PlannerBars(planner, wide = false)
        // Over the map strip of the connections, changed from the header, the quick choices would hide the strip.
        if (state.chipsShown && state.listShown) {
            val chipScroll = rememberScrollState()
            Row(
                Modifier.fillMaxWidth().background(Quervia.colors.surface).fadeAfter(chipScroll).horizontalScroll(chipScroll)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .onGloballyPositioned { frame.topControlsEnd = it.boundsInWindow().bottom },
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) { QuickChips(planner) }
        }
        val fit = remember(state.trip == null) { TripMapFit() }
        UprightMap(planner, style, frame, fit)
        UprightSheet(planner, frame, fit)
        if (state.modeSwitchShown) ModeSwitch(state, planner.model::selectMode)
        if (state.savedRowShown) {
            SavedRow(state.saved, choose = planner.released<Endpoint> { planner.model.chooseSaved(it) })
        }
    }
}

/** One place in the tree for the map in every upright layout, so it keeps its camera when the layout changes. */
@Composable
private fun ColumnScope.UprightMap(planner: Planner, style: String, frame: MapFrame, fit: TripMapFit) {
    val state = planner.state
    val listShown = state.listShown
    // Without the row of saved destinations the map reaches the bottom edge, so its controls keep clear of the system bar.
    val bottomInset = if (state.idle && !state.savedRowShown && state.placeView == null) {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    } else {
        0.dp
    }
    val height = when {
        state.trip != null -> Modifier.height(fit.height(tripMap(), mapStrip())).onSizeChanged { fit.laidOut = it.height }
        listShown -> Modifier.height(mapStrip())
        else -> Modifier.weight(1f)
    }
    Box(Modifier.fillMaxWidth().then(height).onGloballyPositioned { frame.map = it.boundsInWindow() }) {
        PlannerMap(planner, style, frame, beside = null, strip = listShown)
        MapAttribution(
            state.roughStart && state.idle,
            frame.map,
            Modifier.align(Alignment.BottomStart)
                .padding(start = 12.dp, end = if (listShown) 12.dp else BESIDE_CENTER, bottom = bottomInset + 8.dp)
                .onGloballyPositioned { frame.attributionTop = it.boundsInWindow().top }
        )
        // The strip above the connections is a preview of the route; the own position and the hints are a matter of the full map.
        if (!listShown) {
            CenterButton(
                state.position != null,
                planner.released(planner.exits.centerOnPosition),
                Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = bottomInset + 16.dp)
                    .onGloballyPositioned { frame.centerButtonTop = it.boundsInWindow().top }
            )
            MapHints(planner, frame, bottomInset)
        }
        // The search covers the map, which keeps its place in the tree and its camera.
        if (state.view == PlannerView.SEARCH) PlannerSearch(planner, Modifier.matchParentSize())
    }
}

/**
 * The quick choices and the notes on walking and on the own position over the map. They scroll within the map, so large system
 * fonts never push hits or hints under the panel below it.
 */
@Composable
private fun MapHints(planner: Planner, frame: MapFrame, bottomInset: Dp) {
    val state = planner.state
    Column(
        Modifier.fillMaxWidth().then(if (bottomInset > 0.dp) Modifier.padding(bottom = bottomInset) else Modifier)
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val walkNotice = state.walkNotice
        if (state.chipsShown || walkNotice != null) {
            Column(
                Modifier.onGloballyPositioned { frame.topControlsEnd = it.boundsInWindow().bottom },
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.chipsShown) {
                    val chipScroll = rememberScrollState()
                    Row(
                        Modifier.fadeAfter(chipScroll).horizontalScroll(chipScroll),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) { QuickChips(planner) }
                }
                walkNotice?.let { MapNotice(it, "walkNotice", planner.model::dismissWalkNotice) }
            }
        }
        state.locationNotice?.let { MapNotice(it, "locationNotice", planner.model::dismissLocationNotice) }
    }
}

/** Below the upright map: the place, the chosen trip, the connections or the route's panel. */
@Composable
private fun ColumnScope.UprightSheet(planner: Planner, frame: MapFrame, fit: TripMapFit) {
    val density = LocalDensity.current
    val full = tripMap()
    val least = mapStrip()
    val state = planner.state
    val model = planner.model
    val placeView = state.placeView
    val trip = state.trip
    when {
        placeView != null -> PlannerPlace(
            planner,
            placeView,
            column = false,
            modifier = Modifier.onGloballyPositioned { frame.placeSheetTop = it.boundsInWindow().top }
        )
        trip != null -> TripSheet(
            trip,
            state.requestedAt?.toInstant(),
            minuteNow { planner.model.now().toInstant() },
            guide = planner::guide,
            modifier = Modifier.weight(1f),
            scroll = planner.scrolls.trip,
            onSpare = { fit.spare(it, density, full, least) }
        )
        state.listShown -> ConnectionList(
            state,
            model,
            changeTime = planner.changeTime,
            edit = model::edit,
            settings = planner.exits.settings,
            anchor = planner.scrolls.list,
            modifier = Modifier.weight(1f)
        )
        !state.idle && state.view != PlannerView.SEARCH -> RoutePanel(
            state = state,
            choosing = state.view == PlannerView.CHOOSING,
            model = model,
            navigate = planner.exits.navigate,
            changeTime = planner.changeTime,
            edit = model::edit,
            settings = planner.exits.settings,
            scroll = planner.scrolls.panel,
            notesOpen = planner.scrolls.notesOpen
        )
    }
}

/** The map in either layout, framed clear of the controls over it. */
@Composable
private fun PlannerMap(planner: Planner, style: String, frame: MapFrame, beside: BesideColumn?, strip: Boolean) {
    val state = planner.state
    val model = planner.model
    val inset = remember(state.trip) { state.trip?.inset() }
    val density = LocalDensity.current
    // The chosen trip's route is framed beside its inset, on the side of the free map that leaves the route the larger scale.
    val free = frame.cover(beside, listShown = state.listShown, topCovered = state.chipsShown || state.walkNotice != null)
    val mapSize = frame.map?.size
    val route = state.mapRoute
    // The names of where the route's rides begin and end keep 16 dp from the free map's edges, as the framing keeps them.
    val routeNames = remember { RouteNames() }
    val names = remember(route.labels, density) {
        routeNames.endsRoom(route, stopTextSize(density.fontScale) * density.density, END_NAME_EDGE.value * density.density)
    }
    val growth = remember(inset, beside == null) { InsetGrowth(upright = beside == null) }
    val place = remember(free, inset, mapSize, route, names, growth.above) {
        free?.takeIf { inset != null }?.let { base ->
            mapSize?.let { growth.place(density, it, base, route.legs.flatMap { leg -> leg.points }, names) }
        }
    }
    val cover = place?.cover ?: free
    var main by remember { mutableStateOf<MapLibreMap?>(null) }
    // Where the inset's card stands over the map: the route's stop names keep clear of it.
    var card by remember { mutableStateOf<InsetMarks?>(null) }
    val stopTap: (String, MapPoint) -> Unit = { name, point ->
        planner.releaseFocus()
        model.showMapPlace(name, point, stop = true)
    }
    Box(Modifier.fillMaxSize()) {
        // The route's stop names keep to the free map beside the inset's card and its line, not to the band the route is framed beside.
        // The card's line runs to its area from the card's side: the names there try that side last.
        val facing = place?.side?.facing
        val names = card.takeIf { inset != null }.let { NameCover(free, it?.card, listOfNotNull(it?.pointer), facing, it?.area) }
        CompositionLocalProvider(LocalMapReady provides { main = it }, LocalStopTap provides stopTap, LocalNameCover provides names) {
            MapPlace(Modifier.fillMaxSize().testTag("map")) { modifier ->
                RouteMap(
                    style,
                    state,
                    planner.released(model::place),
                    modifier,
                    onCenter = model::mapMoved,
                    cover = cover,
                    onRecentered = model::recentered,
                    onPlace = { name, point ->
                        planner.releaseFocus()
                        model.showMapPlace(name, point)
                    },
                    placeCover = state.placeView?.let { frame.placeCover(cover, beside = beside != null) },
                    onTouched = model::mapTouched,
                    strip = strip,
                    trip = state.trip != null,
                    frameKey = 31 * (beside?.let { 31 * it.statusBar.toInt() + it.end.toInt() } ?: 0) + (place?.side?.ordinal?.plus(1) ?: 0)
                )
            }
        }
        // The chosen trip's first or last legs, enlarged where they are too small to read.
        if (inset != null && growth.shows(place)) {
            TripInsetOverlay(state, style, inset, main, free, place, onCard = { card = it }) { growth.unnamed(place) }
        }
        // Planning has no following to end.
        NeedleInCorner(main, free?.top, free?.right, card?.card) {}
    }
}

@Composable
private fun MapNotice(notice: String, tag: String, dismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Quervia.colors
    Panel(modifier) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(notice, Modifier.weight(1f).testTag(tag), style = Quervia.type.note)
            TextButton(onClick = dismiss, modifier = Modifier.testTag("dismiss-$tag")) { Text("OK", color = colors.accent) }
        }
    }
}

/** The room the framing keeps between a name and the free map's edge. */
private val END_NAME_EDGE = 16.dp

/** What "Zur Position" takes at the end of the map's lower edge: the button, its margin and air beside it. */
private val BESIDE_CENTER = 16.dp + 52.dp + 8.dp
