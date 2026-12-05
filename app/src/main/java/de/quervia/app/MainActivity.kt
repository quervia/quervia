package de.quervia.app

import android.Manifest
import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val PointSelection.label get() = if (this == PointSelection.START) "Start" else "Ziel"
private val PointSelection.fieldTag get() = if (this == PointSelection.START) "startField" else "destinationField"
private const val MAX_SEARCH_LENGTH = 200

class OpenMapsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        org.maplibre.android.MapLibre.getInstance(this)
        // Tile URLs carry z/x/y; MapLibre logs them for failed and cancelled requests, which puts the viewed area into the system log.
        org.maplibre.android.module.http.HttpRequestUtil.setLogEnabled(false)
    }

    // A deterministic adapter is injected only by in-process instrumentation tests.
    var testService: PlanningService? = null
    fun planningService(endpoint: String): PlanningService = testService ?: HttpPlanningService(endpoint)

    // Instrumentation tests fix "now" so default dates and day changes are deterministic.
    var testClock: (() -> ZonedDateTime)? = null
    fun clock(): () -> ZonedDateTime = testClock ?: { departureNow() }

    // Instrumentation tests simulate location states, and answer in place of the system's permission dialog (asked for these grants).
    var testLocation: LocationSource? = null
    var testPermissionDialog: ((Set<Grant>) -> Unit)? = null
    fun locationSource(): LocationSource = testLocation ?: AndroidLocationSource(this)

    private val offlineRoute by lazy { OfflineRoute(this) }
    fun currentEndpoint(): String = getSharedPreferences("configuration", MODE_PRIVATE).getString("endpoint", BuildConfig.DEFAULT_ENDPOINT)!!

    // Instrumentation tests record announcements instead of speaking and vibrating.
    var testGuidance: Guidance? = null

    val navigation by lazy {
        val settings = getSharedPreferences("navigation", MODE_PRIVATE)
        NavigationSession(
            onStart = {
                // Only reachable from a tap on "Begleiten" in the foreground; if Android still refuses, guidance continues on screen.
                runCatching { startForegroundService(android.content.Intent(this, NavigationService::class.java)) }
            },
            guidance = { testGuidance ?: DeviceGuidance(this) },
            muted = settings.getBoolean("muted", false),
            clock = { clock()().toInstant().toEpochMilli() },
            saveMuted = { settings.edit().putBoolean("muted", it).apply() },
            onRoute = { route -> currentEndpoint().let { offlineRoute.prepare(route, planningService(it).mapStyle, it) } },
            onEnd = { offlineRoute.clear() }
        )
    }
}

class MainActivity : ComponentActivity() {
    /** A route from a link still to be shown; handed to the planner once it exists. */
    private var sharedRoute by mutableStateOf<SharedRoute?>(null)

    private fun receive(intent: android.content.Intent?) {
        if (intent == null || intent.action != android.content.Intent.ACTION_VIEW) return
        // Reopened from the recent apps, the app is handed its first intent again; that route was shown back then.
        if ((intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        RouteLink.parse(intent.dataString, intent.getStringExtra(RouteLink.EXTRA))?.let { sharedRoute = it }
    }

    // No setIntent: the link is taken here once, and getIntent() keeps the start intent (ActivityScenario, too, follows
    // the activity by it and loses it otherwise).
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only on a fresh start: after a rotation or a return from the background the route was taken already.
        if (savedInstanceState == null) receive(intent)
        val prefs = getSharedPreferences("configuration", MODE_PRIVATE)
        setContent {
            var endpoint by rememberSaveable { mutableStateOf(prefs.getString("endpoint", BuildConfig.DEFAULT_ENDPOINT)!!) }
            val app = application as OpenMapsApplication
            val service = remember(endpoint) { app.planningService(endpoint) }
            val model = viewModel<PlannerViewModel>(
                factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = PlannerViewModel(
                        service,
                        PreferencesDestinationStore(app),
                        app.navigation,
                        SharedTransitPreferences(app),
                        app.locationSource(),
                        { notificationsAllowed(app) },
                        extras.createSavedStateHandle(),
                        app.clock()
                    ) as T
                }
            )
            val state by model.state.collectAsStateWithLifecycle()
            var settings by rememberSaveable { mutableStateOf(false) }
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            // The grant can change in the system settings while the app is in the background.
            LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { model.refreshAccess() } }
            val navigating = state.navigation != null
            // Only in front and only with a grant; a running navigation has its own fixes.
            LaunchedEffect(state.locationGranted, navigating) {
                if (!state.locationGranted || navigating) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.followPosition() }
            }
            // The system's permission dialog, only ever opened by a tap that needs the position: precise and approximate are
            // both offered. Tests answer in its place.
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.answered() }
            val ask = { action: LocationAction ->
                val grants = model.request(action)
                if (grants.isNotEmpty()) {
                    app.testPermissionDialog?.let { answer ->
                        answer(grants)
                        model.answered()
                    }
                        ?: permission.launch(grants.flatMap(Grant::permissions).toTypedArray())
                }
            }
            OpenMapsTheme {
                Surface(Modifier.fillMaxSize(), color = OpenMaps.colors.ground) {
                    LaunchedEffect(sharedRoute) {
                        sharedRoute?.let {
                            model.openShared(it)
                            sharedRoute = null
                        }
                    }
                    // After a route from a link, so the map frames that route instead of moving to the user.
                    LaunchedEffect(Unit) { model.showWhereTheUserIs() }
                    if (state.navigation != null) {
                        NavigationScreen(
                            state, service.mapStyle, app.navigation, model::stopNavigation, model::replanTransit,
                            model::adoptConnection, model::dismissReplan, model::searchAgainFromHere, model.now
                        )
                    } else {
                        PlannerScreen(
                            state,
                            service.mapStyle,
                            model,
                            useLocation = { ask(LocationAction.Start) },
                            centerOnPosition = { ask(LocationAction.Center) },
                            navigate = { ask(LocationAction.Guide(it)) }
                        ) { settings = true }
                    }
                    if (settings) {
                        EndpointDialog(endpoint, onDismiss = { settings = false }) { next ->
                            endpoint = next
                            prefs.edit().putString("endpoint", next).apply()
                            model.configure((application as OpenMapsApplication).planningService(next))
                            settings = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlannerScreen(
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
    // Where the place card ends, while it is open: the map shows the place below it.
    // The place view is a sheet below the map: the map frames the place once it has made room for the sheet. Across it is the
    // column beside the map, which never takes the map's room.
    var placeSheetTop by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(state.placeView == null) { if (state.placeView == null) placeSheetTop = null }
    val placeCover = cover?.takeIf { state.placeView != null && (wide || placeSheetTop?.let { top -> mapBounds!!.bottom <= top + 1f } == true) }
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
                                state = state, choosing = view == PlannerView.CHOOSING, model = model, navigate = navigate, changeTime = { timeDialog = true },
                                edit = edit, settings = settings, top = placeInPanel, arrivalInLine = placeLineShown, scroll = panelScroll,
                                column = true, modifier = Modifier.weight(1f)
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
                state = state, choosing = view == PlannerView.CHOOSING, model = model, navigate = navigate, changeTime = { timeDialog = true },
                edit = edit, settings = settings, top = placeInPanel, arrivalInLine = placeLineShown, scroll = panelScroll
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

/** The column beside the map across: as wide as the phone upright. */
private val COLUMN_WIDTH = 360.dp

/**
 * Across, the least height left to the rows between head and foot of the guidance, about one row, before the head scrolls with
 * them: with less, e.g. at twice the font size, nothing of the rows would show. Above it the head stays and the rows scroll.
 */
private val GUIDANCE_ROWS_LEAST = 48.dp

/** Whether the window is wide enough for the column beside the map: the phone across, a tablet, an unfolded phone. */
@Composable
private fun wideWindow() = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600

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

/** The height of the map above the list of connections; lower when the phone lies on its side, so the list keeps room. */
@Composable
private fun mapStrip() = if (landscape()) 96.dp else 160.dp

/** The map over the chosen trip: about 40 % of the screen upright; across as low as the strip, so the trip keeps room. */
@Composable
private fun tripMap() = if (landscape()) mapStrip() else androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.4f

/** Header, panel and switch share a low screen with the map; across, each of them must leave it room. */
@Composable
private fun landscape() = androidx.compose.ui.platform.LocalConfiguration.current.run { screenWidthDp > screenHeightDp }

/** A surface fixed to the screen's edge: a hairline separates it from what lies above, no shadow. */
@Composable
private fun BottomBar(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = OpenMaps.colors.surface, contentColor = OpenMaps.colors.text) {
        Column {
            HorizontalDivider(color = OpenMaps.colors.line)
            content()
        }
    }
}

/** The destination's place in the header of the column: when the shown route or connection gets there, and the way to it. */
private class HeaderPlace(val arrival: Instant?, val open: () -> Unit)

/**
 * The route's header: back closes the planning, the destination with "von …" below it opens the fields to change start
 * and destination, then the star and the swap. In the [column] beside the map it keeps two lines at every font size:
 * the destination on one, and below "von …" with, for a [place], whether it is open; an "i" before the star opens the place view.
 */
@Composable
private fun RouteHeader(
    state: PlannerState,
    close: () -> Unit,
    edit: () -> Unit,
    toggleFavorite: () -> Unit,
    swap: () -> Unit,
    place: HeaderPlace? = null,
    now: ZonedDateTime? = null,
    column: Boolean = false
) {
    val colors = OpenMaps.colors
    val destination = state.destination ?: return
    val start = state.start ?: return
    // With large fonts a long destination may take two lines upright; the buttons beside it stay whole.
    val lines = if (!column && androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f) 2 else 1
    val status = if (place != null && now != null) placeStatus(destination, now, place.arrival) else null
    Surface(Modifier.fillMaxWidth().testTag("routeBar"), color = colors.surface, contentColor = colors.text) {
        Column {
            Row(
                Modifier.statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = close, modifier = Modifier.testTag("closeRoute")) {
                    Icon(Glyphs.Back, contentDescription = "Route schließen", tint = colors.text)
                }
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "Start und Ziel ändern", onClick = edit)
                        .testTag("routeHeader").padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        destination.fieldText(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = lines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("routeTitle")
                    )
                    RouteFrom(start, status)
                }
                if (place != null) {
                    IconButton(onClick = place.open, modifier = Modifier.testTag("destinationPlace")) {
                        Icon(Glyphs.Info, contentDescription = "Ort ansehen", tint = colors.text, modifier = Modifier.size(22.dp))
                    }
                }
                FavoriteButton(state.saved.isFavorite(destination), toggleFavorite)
                IconButton(onClick = swap, modifier = Modifier.testTag("swapEndpoints")) {
                    Icon(Glyphs.Swap, contentDescription = "Start und Ziel tauschen", tint = colors.text)
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/**
 * "von …" below the destination, on one line. With a [status] of the destination's place it follows after " · " and always
 * stays whole: where the line is short, the start first drops its accuracy ("± 10 m"), then it is cut with "…".
 */
@Composable
private fun RouteFrom(start: Endpoint, status: PlaceStatus?) {
    val colors = OpenMaps.colors
    val style = MaterialTheme.typography.bodySmall
    val full = "von ${start.fieldText()}"
    if (status == null) {
        Text(
            full,
            style = style,
            color = colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("routeFrom")
        )
        return
    }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val dot = "$NBSP· "
        // The start is cut here rather than by the text's own ellipsis, which leaves the cut glyph's room empty and so a gap before
        // " · " (photo at font 1.3).
        val from = remember(full, dot, status.short, constraints.maxWidth, style) {
            fun width(text: String, bold: Boolean = false) = measurer.measure(
                text,
                if (bold) style.copy(fontWeight = FontWeight.SemiBold) else style,
                maxLines = 1,
                softWrap = false
            ).size.width
            val room = constraints.maxWidth - width(dot) - width(status.short, bold = true)
            val plain = "von ${start.fieldText().substringBefore(" · ±")}"
            when {
                width(full) <= room -> full
                width(plain) <= room -> plain
                else -> {
                    // The longest start that fits with "…"; at least "von …".
                    var low = 0
                    var high = plain.length - "von ".length
                    while (low < high) {
                        val mid = (low + high + 1) / 2
                        if (width(plain.take("von ".length + mid).trimEnd() + "…") <= room) low = mid else high = mid - 1
                    }
                    plain.take("von ".length + low).trimEnd() + "…"
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                from,
                style = style,
                color = colors.muted,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).testTag("routeFrom").semantics { if (from != full) contentDescription = full }
            )
            Text(dot, style = style, color = colors.muted, maxLines = 1, softWrap = false)
            PlaceStatusText(status, style, maxLines = 1, short = true)
        }
    }
}

/**
 * Start and destination as fields, fixed to the top edge: while a point is still missing, or opened from the header. Back closes
 * the route while a point is missing, else it returns to the header.
 */
@Composable
private fun EndpointFields(
    state: PlannerState,
    editing: Boolean,
    model: PlannerViewModel,
    searching: Boolean,
    open: (PointSelection) -> Unit,
    back: () -> Unit
) {
    val colors = OpenMaps.colors
    Surface(Modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
        Column {
            Row(
                Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // While the search is a list, the arrow first closes it.
                IconButton(
                    onClick = back,
                    modifier = Modifier.testTag(
                        when {
                            searching -> "closeSearch"
                            editing -> "closeEditing"
                            else -> "closeRoute"
                        }
                    )
                ) {
                    Icon(
                        Glyphs.Back,
                        contentDescription = when {
                            searching -> "Suche schließen"
                            editing -> "Zurück zur Route"
                            else -> "Route schließen"
                        },
                        tint = colors.text
                    )
                }
                Column(Modifier.weight(1f)) {
                    for (target in PointSelection.entries) {
                        if (target == PointSelection.DESTINATION) HorizontalDivider(Modifier.padding(start = 48.dp), color = colors.line)
                        SearchField(
                            target,
                            state.endpoint(target),
                            state.selection == target,
                            query = state.search?.takeIf { it.target == target }?.query,
                            onFocus = { open(target) },
                            onType = { model.suggest(target, it) },
                            onSearch = { model.search(target, it) }
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/**
 * Bicycle or car: the duration large, distance and arrival, and "Begleiten"; the notes fold out below so the map stays large.
 * While start or destination is [choosing], it says how to choose it instead.
 */
@Composable
private fun RoutePanel(
    state: PlannerState,
    choosing: Boolean,
    model: PlannerViewModel,
    navigate: (Int?) -> Unit,
    changeTime: () -> Unit,
    edit: () -> Unit,
    settings: () -> Unit,
    top: (@Composable () -> Unit)? = null,
    arrivalInLine: Boolean = false,
    scroll: ScrollState = rememberScrollState(),
    column: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = OpenMaps.colors
    // Keyed, so the notes stay open when a rotation moves the panel between the layouts.
    var notesOpen by rememberSaveable(key = "routeNotes") { mutableStateOf(false) }
    // Opened by a tap, the notes are scrolled into view: across, the panel is low and they would fold out below its edge, with
    // nothing to see but the arrow turning. Notes that a new screen keeps open leave the panel where it was.
    val notesTapped = remember { booleanArrayOf(false) }
    val notesView = remember { BringIntoViewRequester() }
    var toggleHeight by remember { mutableIntStateOf(0) }
    var panelHeight by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    // Upright the panel may take half the screen; across, the map would be left a sliver, so it stops at a quarter. In the
    // column beside the map it takes the column's height below the header.
    val height = if (column) {
        androidx.compose.ui.unit.Dp.Infinity
    } else {
        androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * (if (landscape()) 0.25f else 0.55f)
    }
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
            Modifier.fillMaxWidth().heightIn(max = height).onSizeChanged {
                panelHeight = it.height
            }.verticalScroll(scroll).padding(horizontal = 16.dp).padding(top = 14.dp)
                .testTag("routePanel")
        ) {
            top?.invoke()
            val route = state.route
            when {
                choosing -> {
                    // For bus and train the time and an expired timetable already matter before both points are set.
                    if (state.mode == TravelMode.TRANSIT) TransitHeader(state, model.now(), model::setRegionalOnly, changeTime)
                    Text(
                        "${state.selection.label} suchen oder auf die Karte tippen.",
                        Modifier.testTag("selectionHint"),
                        color = colors.muted,
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
                state.loading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.track)
                    Text("Route wird berechnet …", Modifier.padding(vertical = 12.dp).testTag("routeLoading"), color = colors.muted)
                }
                state.error != null -> PlanningFailure(state.error!!, retry = model::retry, changeTime = changeTime, edit = edit)
                route != null -> {
                    val now = model.now()
                    val arrival = now.plusSeconds(route.seconds.toLong()).withZoneSameInstant(PlanningZone)
                    Text(
                        durationLabel(route.seconds),
                        style = OpenMaps.type.display,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("routeDuration")
                    )
                    Row(Modifier.padding(top = 2.dp)) {
                        Text(
                            distanceLabel(route.meters),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.muted,
                            modifier = Modifier.testTag("routeDistance")
                        )
                        // Long car routes can end the next day.
                        Text(
                            " · an ${clock(arrival.toInstant(), now.toInstant())}",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.muted,
                            modifier = Modifier.testTag("routeArrival")
                        )
                    }
                    // The line to the place says it instead, where it is shown.
                    if (!arrivalInLine) ArrivalNote(state.destination, arrival.toInstant())
                    Button(
                        onClick = { navigate(null) },
                        shape = RoundedCornerShape(26.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp).heightIn(min = 52.dp).testTag("startNavigation")
                    ) {
                        Icon(Glyphs.Go, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Begleiten", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            TextButton(
                onClick = {
                    notesOpen = !notesOpen
                    notesTapped[0] = notesOpen
                },
                modifier = Modifier.heightIn(min = 48.dp).onSizeChanged { toggleHeight = it.height }.testTag("routeNotes")
                    .semantics { stateDescription = if (notesOpen) "aufgeklappt" else "zugeklappt" },
                contentPadding = PaddingValues(horizontal = 0.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.muted)
            ) {
                Text("Hinweise", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(4.dp))
                Icon(if (notesOpen) Glyphs.ChevronUp else Glyphs.ChevronDown, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            // Asked once they are placed: before that the request finds no bounds and nothing scrolls. "Hinweise" comes into
            // view with them and stays at the top where the notes are higher than the panel. Where it would take more than half of
            // the panel, e.g. across with a large font, the notes come first and it scrolls away above them.
            if (notesOpen) {
                Column(
                    Modifier.fillMaxWidth()
                        .bringIntoViewRequester(notesView).onPlaced { notes ->
                            if (notesTapped[0]) {
                                notesTapped[0] = false
                                val top = if (panelHeight == 0 || 2 * toggleHeight <= panelHeight) -toggleHeight else 0
                                val bottom = if (panelHeight == 0) notes.size.height else minOf(notes.size.height, top + panelHeight)
                                scope.launch {
                                    notesView.bringIntoView(
                                        Rect(0f, top.toFloat(), notes.size.width.toFloat(), bottom.toFloat())
                                    )
                                }
                            }
                        }
                ) {
                    if (state.complete && state.error?.recovery != Recovery.RETRY) {
                        OutlinedButton(
                            onClick = model::retry,
                            enabled = !state.loading,
                            shape = RoundedCornerShape(26.dp),
                            border = BorderStroke(1.dp, colors.control),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("planRoute")
                        ) {
                            Text("Route neu berechnen", color = colors.text)
                        }
                    }
                    SheetFooter(state, model.now(), settings)
                }
            }
        }
    }
}

/**
 * Bus and train: time, "Nur Nahverkehr" and "Früher", then the connections as rows with their line bands, Bike & Ride
 * and the rental bicycle at the end of them, "Später", then the notes. A tapped row opens the chosen trip; [scroll] outlives
 * the list meanwhile, so back from the trip finds the list where it was.
 */
@Composable
private fun ConnectionList(
    state: PlannerState,
    model: PlannerViewModel,
    changeTime: () -> Unit,
    edit: () -> Unit,
    settings: () -> Unit,
    top: (@Composable () -> Unit)? = null,
    arrivalInLine: Boolean = false,
    scroll: ScrollState,
    divider: Boolean = true,
    oneLine: Boolean = false,
    modifier: Modifier
) {
    val colors = OpenMaps.colors
    Surface(modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
        Column {
            // Parts the list from the map strip above it; in the column beside the map the header's own line does.
            if (divider) HorizontalDivider(color = colors.line)
            // In the column the line with the time keeps close to the header, so the list shows a third connection.
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top = if (oneLine) 6.dp else 12.dp).testTag("connectionList")) {
                val connections = state.connections
                val listed = connections != null && !state.loading && state.error == null
                Column(Modifier.padding(horizontal = 16.dp)) {
                    top?.invoke()
                    TransitHeader(
                        state,
                        model.now(),
                        model::setRegionalOnly,
                        changeTime,
                        earlier = if (listed) {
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
                        PlanningFailure(state.error!!, retry = model::retry, changeTime = changeTime, edit = edit)
                    }
                    connections != null -> {
                        // The shown connection, the opened or else the first that runs: when one gets there.
                        state.shownConnection?.arrival?.takeIf {
                            !arrivalInLine
                        }?.let { Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) { ArrivalNote(state.destination, it) } }
                        val day = state.requestedAt?.toInstant()
                        val suggestions = listOfNotNull(state.suggestion, state.rentalSuggestion)
                        // The tint links the row to the map strip; with a single row there is nothing to tell apart.
                        val shown = state.shownConnection.takeIf { connections.size + suggestions.size > 1 }
                        val liveColumn = (connections + suggestions).any { it.punctuality() != null }
                        connections.forEachIndexed { index, connection ->
                            ConnectionRow(connection, day, shown == connection, liveColumn) { model.toggleConnection(index) }
                        }
                        // Bike & Ride and the rental bicycle are asked after the connections; at the end of them their late answers move nothing.
                        if (state.bikeAndRideLoading) {
                            PendingRow("Rad + Bahn wird gesucht …", "bikeAndRidePending", liveColumn)
                        } else {
                            state.suggestion?.let { suggestion ->
                                Box(Modifier.testTag("bikeAndRideSuggestion")) {
                                    ConnectionRow(suggestion, day, shown == suggestion, liveColumn) { model.toggleConnection(SUGGESTION) }
                                }
                            }
                        }
                        if (state.rentalLoading) {
                            PendingRow("Leihrad + Bahn wird gesucht …", "rentalPending", liveColumn)
                        } else {
                            state.rentalSuggestion?.let { suggestion ->
                                val systems = suggestion.legs.mapNotNull { it.rental?.system }.distinct().joinToString(", ")
                                Box(Modifier.testTag("rentalSuggestion")) {
                                    ConnectionRow(
                                        suggestion,
                                        day,
                                        shown == suggestion,
                                        liveColumn,
                                        note = systems.takeIf { it.isNotEmpty() }?.let { "Braucht ein Konto bei $it." },
                                        noteTag = "rentalSystems"
                                    ) {
                                        model.toggleConnection(RENTAL_SUGGESTION)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = colors.line)
                        PageButton(PageDirection.LATER, state, model::loadMore)
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(16.dp))
                    if (state.error?.recovery != Recovery.RETRY) {
                        OutlinedButton(
                            onClick = model::retry,
                            enabled = !state.loading,
                            shape = RoundedCornerShape(26.dp),
                            border = BorderStroke(1.dp, colors.control),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("planRoute")
                        ) {
                            Text("Verbindungen aktualisieren", color = colors.text)
                        }
                    }
                    SheetFooter(state, model.now(), settings)
                }
            }
        }
    }
}

/** Turn-by-turn guidance along the shown bicycle route; the screen stays on while it runs. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NavigationScreen(
    state: PlannerState,
    style: String,
    session: NavigationSession,
    stop: () -> Unit,
    replan: () -> Unit,
    adopt: (TransitConnection) -> Unit,
    dismissReplan: () -> Unit,
    searchAgain: () -> Unit,
    clock: () -> ZonedDateTime
) {
    val muted by session.muted.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val notificationsOff = remember { !notificationsAllowed(context) }
    val colors = OpenMaps.colors
    val navigation = state.navigation ?: return
    val progress = navigation.progress
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val transit = navigation.transit
    // The guidance's own clock, so that minutes to a departure agree with the stage shown; one for screen, notification and car.
    val now = transit?.at ?: clock().toInstant()
    val guide = guidanceView(navigation, muted, notificationsOff, now)
    // In a vehicle the head takes the colour of its line, else it is the ink banner.
    val head = guide.head
    val headRide = (head as? GuidanceTop.Stage)?.ride
    val headLine = headRide?.lineColors()
    val headColor = headLine?.background?.asColor() ?: colors.banner
    val onHead = headLine?.content?.asColor() ?: Color.White
    // The step at the top lies under the status bar, so its symbols take the colour of the head's text.
    val bars =
        remember(
            view
        ) { (view.context as? android.app.Activity)?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) } }
    val barsBefore = remember(bars) { bars?.isAppearanceLightStatusBars }
    DisposableEffect(bars) {
        onDispose { if (bars != null && barsBefore != null) bars.isAppearanceLightStatusBars = barsBefore }
    }
    val darkSymbols = onHead.luminance() < .5f
    // Across, the status bar runs over the column's surface and the map: its symbols follow the design there, as in the planning.
    val wideStatus = wideWindow()
    SideEffect { bars?.isAppearanceLightStatusBars = if (wideStatus) !colors.dark else darkSymbols }
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Off once the user moves the map; only "Zur Position" turns it back on, never a timer.
    var following by rememberSaveable { mutableStateOf(true) }
    var noPosition by remember { mutableStateOf(0) }
    // The course of the connection with "Du bist hier"; the map stays visible above it.
    var timelineOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = timelineOpen) { timelineOpen = false }
    var overlayHeight by remember { mutableStateOf(0) }
    // The step at the top and the bar at the bottom: the camera keeps the rider in the map between them.
    var headHeight by remember { mutableStateOf(0) }
    var footHeight by remember { mutableStateOf(0) }
    // Across, the head is a size larger, unless in this column (its height and the font size) that leaves the rows too little room;
    // then it keeps the upright size. Only ever from larger to upright for one column, so the sizes never take turns.
    var columnKey by remember { mutableStateOf<Any?>(null) }
    var uprightHeadFor by remember { mutableStateOf<Any?>(null) }
    // Across, where the message would be cut short in this column, its spacing tightens; once per column, so it never takes turns.
    var compactMessageFor by remember { mutableStateOf<Any?>(null) }
    val compactMessage = columnKey != null && compactMessageFor == columnKey
    val largerHead = columnKey == null || uprightHeadFor != columnKey
    LaunchedEffect(noPosition) {
        if (noPosition == 0) return@LaunchedEffect
        delay(4_000)
        noPosition = 0
    }
    // From 600 dp on the guidance stands as a column beside the map, which keeps the full height, as the planning does.
    val wide = wideWindow()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val startSide = WindowInsets.safeDrawing.only(WindowInsetsSides.Start)
    val startInset = startSide.asPaddingValues().calculateStartPadding(layoutDirection)
    // The step fixed at the top edge and under the status bar: ink by day, a muted grey at night so it does not glare; in
    // a vehicle the line's colour, with a fine edge below a very light one. Across it heads the column, one size larger.
    val headBlock: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().onSizeChanged { headHeight = it.height }.testTag("maneuver")) {
            Surface(shape = RectangleShape, color = headColor, contentColor = onHead, modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.then(
                        if (wide) Modifier else Modifier.statusBarsPadding()
                    ).padding(start = 16.dp + if (wide) startInset else 0.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val normal = OpenMaps.type.display.copy(fontWeight = FontWeight.Bold)
                    val larger = OpenMaps.type.displayWide.copy(fontWeight = FontWeight.Bold)
                    val large = if (wide && largerHead) listOf(larger, normal) else listOf(normal)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        // In a vehicle the colour and the line's number say enough; on foot and by bicycle the symbol tells how.
                        val glyph = when (head) {
                            GuidanceTop.Waiting -> Glyphs.Locate
                            is GuidanceTop.Arrived -> Glyphs.turn(head.turn)
                            is GuidanceTop.Step -> Glyphs.turn(head.turn)
                            is GuidanceTop.Stage -> when (head.symbol) {
                                null -> null
                                StageSymbol.ARRIVE -> Glyphs.Arrive
                                StageSymbol.BICYCLE -> Glyphs.Bicycle
                                // On foot to the stop: a person walking, not the symbol of "Zur Position".
                                StageSymbol.WALK -> Glyphs.Walk
                            }
                        }
                        glyph?.let { Icon(it, contentDescription = null, modifier = Modifier.size(40.dp)) }
                        when (head) {
                            is GuidanceTop.Stage -> FittingText(
                                head.large,
                                large,
                                Modifier.testTag("maneuverDistance")
                                    .then(head.spoken?.let { spoken -> Modifier.semantics { contentDescription = spoken } } ?: Modifier)
                            )
                            GuidanceTop.Waiting -> Text(
                                "Warte auf Standort …",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("maneuverText")
                            )
                            is GuidanceTop.Arrived -> Text(
                                "Ziel erreicht",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("maneuverText")
                            )
                            is GuidanceTop.Step -> FittingText(head.distance, large, Modifier.testTag("maneuverDistance"))
                        }
                    }
                    when (head) {
                        // The pill reads out as the vehicle and its line, the text after it on its own.
                        is GuidanceTop.Stage -> if (head.line.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                headRide?.let { HeadPill(it) }
                                Text(
                                    head.line,
                                    style = OpenMaps.type.time,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.testTag("maneuverText")
                                )
                            }
                        }
                        GuidanceTop.Waiting -> Unit
                        is GuidanceTop.Arrived -> head.destination?.let {
                            Text(
                                it,
                                style = OpenMaps.type.time,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        is GuidanceTop.Step -> Text(
                            head.instruction,
                            style = OpenMaps.type.time,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.testTag("maneuverText")
                        )
                    }
                }
            }
            if (headLine?.edged(colors.dark) == true) HorizontalDivider(color = colors.edge)
        }
    }
    // Below it, rows on the surface instead of cards over the map: what comes then, and what the rider should know. Across, the
    // stops in the vehicle stand one below the other, in the room the other rows leave between head and foot.
    var rowsHeight by remember { mutableIntStateOf(0) }
    var stopsHeight by remember { mutableIntStateOf(0) }
    // The height of the first row, the departure or what comes then: across it gives way whole or stands whole.
    var firstRowHeight by remember { mutableIntStateOf(0) }
    // What went wrong with the connection, or that it arrives later, and what to do about it. Upright it stands among the rows;
    // across it stands fixed below the head, outside the rows that scroll.
    val hasMessage = guide.message != null
    val message: @Composable () -> Unit = {
        when (val shown = guide.message) {
            is GuidanceMessage.Replan -> ReplanPanel(shown, replan, adopt, dismissReplan, searchAgain, compact = wide && compactMessage)
            is GuidanceMessage.Delay -> DelayRow(shown.seconds, searching = false, replan = replan)
            null -> Unit
        }
    }
    val rows: @Composable (Int, Boolean) -> Unit = { room, withMessage ->
        val then = guide.then
        if (transit != null && navigation.connection != null) {
            if (!navigation.arrived) {
                Column(Modifier.onSizeChanged { firstRowHeight = it.height }) {
                    TransitStageRow(navigation.connection, transit, now, vertical = wide, stopsRoom = room - (rowsHeight - stopsHeight), stopsHeight = {
                        stopsHeight = it
                    })
                }
            }
        } else if (then != null) {
            GuidanceRow(Modifier.testTag("thenManeuver").semantics(mergeDescendants = true) {}) {
                Text("Dann", style = OpenMaps.type.body, fontWeight = FontWeight.Medium)
                Icon(Glyphs.turn(then.turn), contentDescription = then.instruction, modifier = Modifier.size(20.dp))
                Text(then.after, style = OpenMaps.type.body, fontWeight = FontWeight.Medium)
            }
        }
        if (guide.notificationsOff) {
            GuidanceRow {
                Text(
                    "Benachrichtigungen sind aus: Die Navigation läuft auch bei ausgeschaltetem Bildschirm weiter, zeigt sich dann aber nicht in der Statusleiste.",
                    style = OpenMaps.type.bodySmall,
                    modifier = Modifier.testTag("notificationsOff")
                )
            }
        }
        if (withMessage) message()
        // What keeps the guidance from working as it should is a warning: no position, off the route, no voice.
        guide.warnings.forEach { notice ->
            GuidanceRow {
                Text(
                    notice,
                    style = OpenMaps.type.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.warn,
                    modifier = Modifier.testTag("navigationNotice")
                )
            }
        }
        if (noPosition > 0) {
            GuidanceRow {
                Text(
                    "Gerade kein Standort.",
                    style = OpenMaps.type.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.warn,
                    modifier = Modifier.testTag("noPositionNotice")
                )
            }
        }
    }
    // Same place, shape, symbol and name as the button in the planner.
    val centerButton: @Composable (Modifier) -> Unit = { modifier ->
        Surface(
            onClick = { if (navigation.shownPosition != null) following = true else noPosition++ },
            modifier = modifier.size(52.dp).testTag("centerOnPosition"),
            shape = RoundedCornerShape(26.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.control)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Glyphs.Locate,
                    contentDescription = "Karte auf meinen Standort",
                    tint = if (navigation.shownPosition != null) colors.accent else colors.text
                )
            }
        }
    }
    val connection = navigation.connection
    // Fixed at the bottom edge, parted from the map by a hairline; with the course open the course's own line parts them.
    // Across, where a message needs the room, the band gives way; arrival and controls always stay.
    var bandHeight by remember { mutableIntStateOf(0) }
    var messageHeight by remember { mutableIntStateOf(0) }
    var controlsHeight by remember { mutableIntStateOf(0) }
    val foot: @Composable (Boolean) -> Unit = { band ->
        Surface(
            Modifier.fillMaxWidth().onSizeChanged {
                footHeight = it.height
            },
            shape = RectangleShape,
            color = colors.surface,
            contentColor = colors.text
        ) {
            Column(Modifier.padding(start = if (wide) startInset else 0.dp)) {
                if (!timelineOpen) HorizontalDivider(color = colors.line)
                // The line band of the whole connection with the rider on it, as in the list.
                // A ride gone for sure is struck through on it and what comes after dimmed, as long as no new connection is taken.
                val gone = transit?.goneRide()
                if (connection != null && transit != null && band) {
                    Box(
                        Modifier.fillMaxWidth().onSizeChanged {
                            bandHeight = it.height
                        }.padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("guidanceBand")
                    ) {
                        LineBand(
                            connection,
                            Modifier.fillMaxWidth(),
                            connection.bandSpot(transit, now),
                            gone = gone?.let { connection.bandPieceOfLegs().getOrNull(it) },
                            goneText = transit.problem?.text
                        )
                    }
                }
                // The controls wrap below the time of arrival rather than squeezing it into broken lines.
                FlowRow(
                    Modifier.fillMaxWidth().onSizeChanged {
                        controlsHeight = it.height
                    }.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + navigationBar),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    // With a ride gone for sure there is no time of arrival to give until a new connection is taken.
                    // In two lines, about as high as time and minutes and narrower, so the controls keep their place beside it.
                    val footView = guide.foot
                    if (footView.arrival == null) {
                        Column(Modifier.testTag("navigationArrival").clearAndSetSemantics { contentDescription = footView.arrivalSpoken }) {
                            listOf("Ankunft", "offen").forEach {
                                Text(
                                    it,
                                    style = OpenMaps.type.time,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 22.sp,
                                    color = colors.muted
                                )
                            }
                        }
                    } else {
                        Column {
                            Text(
                                footView.arrivalText!!,
                                style = OpenMaps.type.headline,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("navigationArrival").semantics { contentDescription = footView.arrivalSpoken }
                            )
                            footView.remaining?.let {
                                Text(
                                    it,
                                    style = OpenMaps.type.bodySmall,
                                    color = colors.muted,
                                    modifier = Modifier.testTag("navigationRemaining")
                                )
                            }
                        }
                    }
                    // Four controls fit beside the time of arrival on a usual phone at 48 dp each, 8 dp apart; else they wrap below it.
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (guide.foot.timeline) {
                            OutlinedIconButton(
                                onClick = { timelineOpen = !timelineOpen },
                                border = BorderStroke(1.dp, if (timelineOpen) colors.accent else colors.control),
                                modifier = Modifier.size(
                                    48.dp
                                ).testTag(
                                    "showTimeline"
                                ).semantics { stateDescription = if (timelineOpen) "Verlauf offen" else "Verlauf zu" }
                            ) {
                                Icon(
                                    Glyphs.Timeline,
                                    contentDescription = if (timelineOpen) "Verlauf schließen" else "Verlauf der Verbindung zeigen",
                                    tint = if (timelineOpen) colors.accent else colors.text
                                )
                            }
                        }
                        // While a message stands with its own way to search again, the foot leaves out its own: the action once, and
                        // across arrival and controls keep one row even at 1.3 times the font size.
                        if (guide.foot.replan && !(hasMessage && !(wide && timelineOpen))) {
                            OutlinedIconButton(
                                onClick = replan,
                                enabled = guide.foot.replanEnabled,
                                border = BorderStroke(1.dp, colors.control),
                                modifier = Modifier.size(48.dp).testTag("replanTransit")
                            ) {
                                Icon(Glyphs.Replan, contentDescription = "Verbindung ab hier neu berechnen", tint = colors.text)
                            }
                        }
                        OutlinedIconButton(
                            onClick = session::toggleMute,
                            border = BorderStroke(1.dp, colors.control),
                            modifier = Modifier.size(48.dp).testTag("muteNavigation")
                                .semantics { stateDescription = if (muted) "Ansagen stumm" else "Ansagen an" }
                        ) {
                            Icon(
                                if (muted) Glyphs.SpeakerOff else Glyphs.Speaker,
                                contentDescription = if (muted) "Ansagen einschalten" else "Ansagen stummschalten",
                                tint = colors.text
                            )
                        }
                        // Ending is no danger to warn of: a button with an edge like the others, not red.
                        OutlinedButton(
                            onClick = stop,
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, colors.control),
                            contentPadding = PaddingValues(horizontal = if (wide) 10.dp else 18.dp),
                            modifier = Modifier.height(48.dp).testTag("stopNavigation")
                        ) {
                            Text(
                                guide.foot.finish,
                                style = OpenMaps.type.title.inControl(),
                                fontWeight = FontWeight.SemiBold,
                                color = colors.text
                            )
                        }
                    }
                }
            }
        }
    }
    if (wide) {
        val columnWidth = COLUMN_WIDTH + startInset
        val mapBars = WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom).asPaddingValues()
        // The map runs under the status bar and the navigation bar; the rider sits in the lower third of what is left between them.
        val topPx = WindowInsets.statusBars.getTop(density).toFloat()
        val bottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
        val endPx = with(density) { mapBars.calculateEndPadding(layoutDirection).toPx() }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().padding(start = columnWidth)) {
                RouteMap(
                    style,
                    state,
                    {},
                    Modifier.fillMaxSize().testTag("map"),
                    saveKey = "navigation",
                    follow = following,
                    onGesture = { following = false },
                    cover = MapCover(topPx, bottomPx, right = endPx)
                )
                // In the corner of the map away from the column, as in the planning.
                if (!following) {
                    centerButton(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(
                                end = mapBars.calculateEndPadding(layoutDirection) + 16.dp,
                                bottom = mapBars.calculateBottomPadding() + 16.dp
                            )
                    )
                }
            }
            Row(Modifier.width(columnWidth).fillMaxHeight().background(colors.surface).testTag("guidanceColumn")) {
                // The head begins below the status bar, which keeps one colour over column and map.
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().statusBarsPadding()) {
                    val total = constraints.maxHeight
                    val least = with(density) { GUIDANCE_ROWS_LEAST.toPx() }
                    // A message stands fixed below the head. Head, message with its buttons, arrival and "Beenden" always
                    // stay in view; where the height does not hold everything, the band above the controls gives way where that lets
                    // the first row (the departure) stand whole, else that row gives way and the band stays where it fits. No row is
                    // left half in view.
                    val bareFoot = controlsHeight + with(density) { 1.dp.roundToPx() }
                    val messageShown = hasMessage && !timelineOpen
                    val firstRow = if (transit?.stage is TransitStage.Ride) (least * 2).toInt() else firstRowHeight.takeIf { it > 0 } ?: least.toInt()
                    val fixedPart = headHeight + messageHeight
                    val band = !messageShown ||
                        fixedPart + bareFoot + bandHeight + firstRow <= total ||
                        (fixedPart + bareFoot + firstRow > total && fixedPart + bareFoot + bandHeight <= total)
                    val rowsGiveWay = messageShown && fixedPart + bareFoot + (if (band) bandHeight else 0) + firstRow > total
                    val shownMessage = if (messageShown) minOf(messageHeight, (total - headHeight - footHeight).coerceAtLeast(0)) else 0
                    // The room left for the rows between head (and message) and foot.
                    val room = total - headHeight - footHeight - shownMessage
                    val measured = Modifier.onSizeChanged { rowsHeight = it.height }
                    // Where that would be less than about a row, e.g. at twice the font size, the head scrolls with the rows; the foot with
                    // arrival and "Beenden" always stays. With a message the head stays and the rows give way instead.
                    val tight = !hasMessage && room < least
                    // With less than about two rows the head first gives up its larger size.
                    val short = room < least * 2
                    val key = constraints.maxHeight to density.fontScale
                    SideEffect {
                        if (columnKey != key) {
                            columnKey = key
                        } else if (short && largerHead && headHeight > 0 && footHeight > 0) {
                            uprightHeadFor = key
                        } else if (messageShown && !compactMessage && headHeight > 0 && footHeight > 0 && headHeight + footHeight + messageHeight > total) {
                            compactMessageFor = key
                        }
                    }
                    if (tight) {
                        Column(Modifier.fillMaxSize()) {
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("guidanceRows")) {
                                headBlock()
                                if (timelineOpen && connection != null) {
                                    Column(Modifier.padding(start = startInset)) {
                                        TimelineSheet(connection, navigation.transit, navigation.arrived, Modifier) { timelineOpen = false }
                                    }
                                } else {
                                    Column(measured.padding(start = startInset)) { rows(room, false) }
                                }
                            }
                            foot(band)
                        }
                    } else {
                        GuidanceStack(
                            head = headBlock,
                            // Only where even the message alone is higher than its room does it scroll, within itself.
                            message = {
                                if (messageShown) {
                                    Column(
                                        Modifier.verticalScroll(
                                            rememberScrollState()
                                        ).padding(start = startInset).testTag("guidanceMessage")
                                    ) {
                                        Column(Modifier.onSizeChanged { messageHeight = it.height }) { message() }
                                    }
                                }
                            },
                            // Between head and foot the rows scroll, e.g. with the stops in the vehicle; head and foot stay.
                            // The course opens in the same place.
                            rows = {
                                if (timelineOpen && connection != null) {
                                    Column(Modifier.fillMaxSize().padding(start = startInset)) {
                                        TimelineSheet(
                                            connection,
                                            navigation.transit,
                                            navigation.arrived,
                                            Modifier.weight(1f, fill = false)
                                        ) { timelineOpen = false }
                                    }
                                } else {
                                    Column(
                                        Modifier.fillMaxSize().verticalScroll(
                                            rememberScrollState()
                                        ).padding(start = startInset).testTag("guidanceRows")
                                    ) {
                                        if (!rowsGiveWay) Column(measured) { rows(room, false) }
                                    }
                                }
                            },
                            foot = { foot(band) }
                        )
                    }
                }
                VerticalDivider(color = colors.line)
            }
        }
        return
    }
    Box(Modifier.fillMaxSize()) {
        RouteMap(
            style,
            state,
            {},
            Modifier.fillMaxSize().testTag("map"),
            saveKey = "navigation",
            follow = following,
            onGesture = { following = false },
            cover = MapCover(headHeight.toFloat(), footHeight.toFloat()).takeIf { headHeight > 0 && footHeight > 0 }
        )
        Column(Modifier.fillMaxWidth().onSizeChanged { overlayHeight = it.height }) {
            headBlock()
            rows(Int.MAX_VALUE, true)
        }
        // With the course open, the bottom stops below the current step, also with large fonts or in landscape.
        val belowOverlay = if (timelineOpen) Modifier.padding(top = with(density) { overlayHeight.toDp() }) else Modifier
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().then(belowOverlay)) {
            if (!following) centerButton(Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 16.dp))
            // Only once the space below the current step is known, so the marker is scrolled into the final view (also after rotating).
            if (timelineOpen && connection != null && overlayHeight > 0) {
                TimelineSheet(
                    connection,
                    navigation.transit,
                    navigation.arrived,
                    Modifier.weight(1f, fill = false)
                ) {
                    timelineOpen = false
                }
            }
            foot(true)
        }
    }
}

/**
 * The column of the guidance across: [head] at the top, [message] fixed below it, [foot] at the bottom at its whole height,
 * and [rows] in what is left between them. Head and foot are measured before the message, so the message never pushes the foot
 * off the screen; only what does not fit of the message itself is cut, and its content scrolls.
 */
@Composable
private fun GuidanceStack(
    head: @Composable () -> Unit,
    message: @Composable () -> Unit,
    rows: @Composable () -> Unit,
    foot: @Composable () -> Unit
) {
    androidx.compose.ui.layout.Layout(
        listOf(head, message, rows, foot),
        Modifier.fillMaxSize()
    ) { (heads, messages, rest, feet), constraints ->
        val width = constraints.maxWidth
        val total = constraints.maxHeight
        fun upTo(height: Int) = androidx.compose.ui.unit.Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = height.coerceAtLeast(0))
        val top = heads.map { it.measure(upTo(total)) }
        var used = top.sumOf { it.height }
        val bottom = feet.map { it.measure(upTo(total - used)) }
        used += bottom.sumOf { it.height }
        val fixed = messages.map { it.measure(upTo(total - used)) }
        used += fixed.sumOf { it.height }
        val left = (total - used).coerceAtLeast(0)
        val between = rest.map {
            it.measure(androidx.compose.ui.unit.Constraints(minWidth = width, maxWidth = width, minHeight = left, maxHeight = left))
        }
        layout(width, total) {
            var y = 0
            (top + fixed + between).forEach {
                it.place(0, y)
                y += it.height
            }
            var footY = total - bottom.sumOf { it.height }
            bottom.forEach {
                it.place(0, footY)
                footY += it.height
            }
        }
    }
}

/**
 * [text] in the first of [styles] it fits in one line with, else in the last: across, the head of the guidance is a size larger
 * where the column has the room, and keeps the size of the upright head where the larger one would break the line.
 */
@Composable
private fun FittingText(text: String, styles: List<TextStyle>, modifier: Modifier = Modifier) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.layout.BoxWithConstraints {
        val style = styles.firstOrNull {
            measurer.measure(text, it, constraints = androidx.compose.ui.unit.Constraints(maxWidth = constraints.maxWidth)).lineCount == 1
        }
            ?: styles.last()
        Text(text, style = style, modifier = modifier)
    }
}

/**
 * The course of the accompanied connection above the bar at the bottom: live times, what lies behind dimmed, and where
 * the rider is. At most a bit over half the screen high and, through [modifier], never over the current step, so the map and
 * the step stay in view; dragging its handle down or the close button shuts it.
 */
@Composable
private fun TimelineSheet(
    connection: TransitConnection,
    transit: TransitProgress?,
    arrived: Boolean,
    modifier: Modifier,
    close: () -> Unit
) {
    val colors = OpenMaps.colors
    val density = androidx.compose.ui.platform.LocalDensity.current
    val height = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.55f
    var dragged by remember { mutableStateOf(0f) }
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edge)
    ) {
        Column(Modifier.testTag("timelineSheet")) {
            Box(
                Modifier.fillMaxWidth().height(20.dp).draggable(
                    rememberDraggableState { dragged += it },
                    Orientation.Vertical,
                    onDragStopped = {
                        if (dragged > with(density) { 48.dp.toPx() }) close()
                        dragged = 0f
                    }
                ),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(width = 36.dp, height = 4.dp).background(colors.line, RoundedCornerShape(2.dp)))
            }
            Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Verlauf",
                    style = OpenMaps.type.time,
                    fontWeight = FontWeight.Bold,
                    color = colors.text,
                    modifier = Modifier.weight(
                        1f
                    ).semantics {
                        heading()
                    }
                )
                IconButton(onClick = close, modifier = Modifier.testTag("closeTimeline")) {
                    Icon(Glyphs.Close, contentDescription = "Verlauf schließen", tint = colors.text)
                }
            }
            Column(
                Modifier.weight(
                    1f,
                    fill = false
                ).heightIn(
                    max = height
                ).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 4.dp).testTag("timeline")
            ) {
                ConnectionTimeline(connection, transit?.times?.takeIf { it.size == connection.legs.size }, transit?.here(), arrived)
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/**
 * A connection that no longer works and the new search for the rest of the way: what went wrong, the search running, the
 * connection taken by itself, or the ones found to take by hand, and what to do when nothing was found. What it says is the
 * [GuidanceView]'s.
 */
@Composable
private fun ReplanPanel(
    shown: GuidanceMessage.Replan,
    replan: () -> Unit,
    adopt: (TransitConnection) -> Unit,
    dismiss: () -> Unit,
    searchAgain: () -> Unit,
    compact: Boolean = false
) {
    val colors = OpenMaps.colors
    // A problem that is certain, a ride gone or missed, is the heaviest message: on the tint of a warning over the full width, its
    // headline larger than a row; one only foreseen stays on the surface, a step below.
    val certain = shown.certain
    GuidanceBlock(background = if (certain) colors.warnSurface else null) {
        // [compact]: across in a short column the spacing tightens, so the message stands whole below the head.
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = if (compact) 6.dp else 10.dp, bottom = if (compact) 0.dp else 4.dp)) {
            // Nothing found: the block closes with a cross at its top right, its two ways on stand below the message.
            val failed = shown.closable
            // A problem stands in a row of its own below the head, never in it, with "Neu berechnen" beside it.
            if (shown.headline != null || failed) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(end = if (failed) 0.dp else 10.dp, bottom = if (shown.offerReplan) 6.dp else 0.dp)
                ) {
                    Text(
                        shown.headline.orEmpty(),
                        style = if (certain) OpenMaps.type.title else OpenMaps.type.body,
                        fontWeight = FontWeight.SemiBold,
                        color = if (shown.alarm) colors.warn else colors.text,
                        modifier = Modifier.weight(1f).testTag("transitProblem")
                    )
                    if (shown.offerReplan) EdgeButton("Neu berechnen", "replanConnection", onClick = replan)
                    if (failed) {
                        IconButton(onClick = dismiss, modifier = Modifier.size(48.dp).testTag("dismissReplan")) {
                            Icon(Glyphs.Close, contentDescription = "Schließen", tint = colors.text)
                        }
                    }
                }
            }
            when {
                shown.searching -> Text(
                    "Neue Verbindung wird gesucht …",
                    style = OpenMaps.type.bodySmall,
                    color = if (certain) colors.text else colors.muted,
                    modifier = Modifier.padding(vertical = 8.dp).testTag("replanSearching")
                )
                shown.failure != null -> {
                    Text(
                        shown.failure,
                        style = OpenMaps.type.bodySmall,
                        color = colors.text,
                        modifier = Modifier.padding(end = 10.dp).testTag("replanFailure")
                    )
                    // Side by side from the left where both fit, else one below the other over the full width.
                    // Across, where the column is short, they are scrolled into view when the search ends without a connection.
                    val gap = if (compact) 4.dp else 8.dp
                    SideBySideOrStacked(
                        Modifier.fillMaxWidth().padding(top = gap, end = 10.dp, bottom = gap).inViewWhenPlaced(shown.failure)
                    ) {
                        EdgeButton("Erneut suchen", "replanConnection", onClick = replan)
                        EdgeButton("In der Planung suchen", "searchAgain", onClick = searchAgain)
                    }
                }
                else -> {
                    if (shown.othersLabel) {
                        Text(
                            "Andere Verbindungen:",
                            style = OpenMaps.type.note,
                            color = colors.muted,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    shown.options.forEach { option -> ReplanOption(option, adopt) }
                }
            }
            shown.dismiss?.let { label ->
                Row {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = dismiss, modifier = Modifier.testTag("dismissReplan")) { Text(label, color = colors.accent) }
                }
            }
        }
    }
}

/** One connection found: its first ride, its arrival and how it compares with the one followed now. */
@Composable
private fun ReplanOption(option: ReplanChoice, adopt: (TransitConnection) -> Unit) {
    val colors = OpenMaps.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).testTag("replanOption").semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(option.ride, style = OpenMaps.type.bodySmall, fontWeight = FontWeight.Medium)
            Text(option.detail, style = OpenMaps.type.note, color = colors.muted)
        }
        TextButton(
            onClick = { adopt(option.connection) },
            modifier = Modifier.testTag("adoptConnection")
                .semantics { contentDescription = option.spoken }
        ) { Text("Übernehmen", color = colors.accent) }
    }
}

/** What the system dialog asks for a grant; notifications exist as a grant from Android 13 on, and are allowed before. */
private val Grant.permissions get() = when (this) {
    Grant.LOCATION -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    Grant.NOTIFICATIONS -> listOf(Manifest.permission.POST_NOTIFICATIONS)
}

private fun notificationsAllowed(context: android.content.Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = OpenMaps.colors.surface,
        border = BorderStroke(1.dp, OpenMaps.colors.edge),
        content = content
    )
}

@Composable
private fun QuickChip(label: String, glyph: ImageVector, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = OpenMaps.colors
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.control),
        modifier = Modifier.heightIn(min = 44.dp).testTag(tag)
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(glyph, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
            Text(label, style = OpenMaps.type.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, color = colors.text)
        }
    }
}

/** The fields of the switch in their fixed order: name, what is read out, and the test tag the device tests use. */
private val ModeFields = listOf(
    Triple(TravelMode.TRANSIT, "Bahn", "modeTransit"),
    Triple(TravelMode.BICYCLE, "Rad", "modeBicycle"),
    Triple(TravelMode.CAR, "Auto", "modeCar")
)

/**
 * The three modes at the thumb, fixed above the system's bottom edge. Each field shows its duration as soon as its answer
 * is there, "…" until then and "–" without a route; it stays tappable, and the view then explains why.
 */
@Composable
private fun ModeSwitch(state: PlannerState, select: (TravelMode) -> Unit, column: Boolean = false) {
    val colors = OpenMaps.colors
    // In the column the gesture bar below already gives the switch its air; the list keeps the height.
    val gestureBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() > 0.dp
    BottomBar {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).navigationBarsPadding()
                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = if (column && gestureBar) 4.dp else 12.dp)
                .selectableGroup().testTag("modeSwitch"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((mode, name, tag) in ModeFields) {
                val selected = state.mode == mode
                val seconds = state.seconds(mode)
                val loading = state.complete && state.loading(mode)
                val duration = when {
                    loading -> "…"
                    seconds != null -> switchDuration(seconds, transit = mode == TravelMode.TRANSIT)
                    else -> "–"
                }
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).clip(shape)
                        .background(if (selected) colors.accent else colors.surface)
                        .border(1.dp, if (selected) colors.accent else colors.control, shape)
                        .selectable(selected = selected, role = Role.Tab) { select(mode) }.testTag(tag)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // "Bahn" stands for bus and train; TalkBack says so.
                    Text(
                        name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        color = if (selected) colors.onAccent else colors.muted,
                        modifier = if (mode == TravelMode.TRANSIT) Modifier.semantics { contentDescription = "Bus und Bahn" } else Modifier
                    )
                    // Large fonts wrap "1:32 Std." instead of cutting it; the row grows with the tallest field.
                    Text(
                        duration,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        color = if (selected) colors.onAccent else colors.text,
                        modifier = Modifier.testTag("${tag}Duration").semantics {
                            if (loading) {
                                contentDescription = "wird berechnet"
                            } else if (seconds == null) {
                                contentDescription = "keine Route"
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteButton(favorite: Boolean, toggle: () -> Unit) {
    val colors = OpenMaps.colors
    IconButton(
        onClick = toggle,
        modifier = Modifier.testTag("toggleFavorite")
            .semantics { stateDescription = if (favorite) "als Favorit gespeichert" else "kein Favorit" }
    ) {
        Icon(
            if (favorite) Glyphs.StarFilled else Glyphs.Star,
            contentDescription = if (favorite) "Favorit entfernen" else "Ziel merken",
            tint = colors.text,
            modifier = Modifier.size(22.dp)
        )
    }
}

/**
 * The line above the connections: the time ("Ab jetzt"), "Nur Nahverkehr" and, once there are connections, [earlier] on the right.
 * [oneLine] in the column beside the map: the line never wraps, the two chips scroll sideways and "Früher" stays at the right.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransitHeader(
    state: PlannerState,
    now: ZonedDateTime,
    setRegionalOnly: (Boolean) -> Unit,
    changeTime: () -> Unit,
    earlier: (@Composable () -> Unit)? = null,
    oneLine: Boolean = false
) {
    val colors = OpenMaps.colors
    val chips: @Composable () -> Unit = {
        // Mode, date and time stay visible in short; tapping opens the time dialog. Read out in full.
        OutlinedButton(
            onClick = changeTime,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, colors.control),
            contentPadding = PaddingValues(horizontal = 14.dp),
            modifier = Modifier.heightIn(min = 44.dp).testTag("transitTime")
        ) {
            val description = state.time.description()
            Text(
                state.time.label(now.withZoneSameInstant(PlanningZone).toLocalDate()),
                fontWeight = FontWeight.SemiBold,
                color = colors.text,
                maxLines = 1,
                modifier = Modifier.semantics { contentDescription = description }
            )
            Spacer(Modifier.width(6.dp))
            Icon(Glyphs.ChevronDown, contentDescription = "ändern", tint = colors.text, modifier = Modifier.size(16.dp))
        }
        if (state.offersRegionalOnly) {
            FilterChip(
                selected = state.regionalOnly,
                onClick = { setRegionalOnly(!state.regionalOnly) },
                label = { Text("Nur Nahverkehr", maxLines = 1) },
                leadingIcon = if (state.regionalOnly) {
                    { Icon(Glyphs.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else {
                    null
                },
                border = FilterChipDefaults.filterChipBorder(enabled = true, selected = state.regionalOnly, borderColor = colors.control),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.heightIn(min = 44.dp).testTag("regionalOnly")
            )
        }
    }
    if (oneLine) {
        Row(Modifier.fillMaxWidth().testTag("transitHeaderLine"), verticalAlignment = Alignment.CenterVertically) {
            val chipScroll = rememberScrollState()
            val fade = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
            // Cut at "Früher", the chips fade out, so the cut reads as more to scroll to, not as a broken edge.
            Row(
                Modifier.weight(1f).graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        if (chipScroll.canScrollForward) {
                            drawRect(
                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                    listOf(androidx.compose.ui.graphics.Color.Transparent, androidx.compose.ui.graphics.Color.Black),
                                    startX = size.width - fade,
                                    endX = size.width
                                ),
                                blendMode = androidx.compose.ui.graphics.BlendMode.DstOut
                            )
                        }
                    }
                    .horizontalScroll(chipScroll),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { chips() }
            if (earlier != null) {
                Spacer(Modifier.width(8.dp))
                earlier()
            }
        }
    } else {
        FlowRow(
            Modifier.fillMaxWidth().testTag("transitHeaderLine"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            chips()
            if (earlier != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { earlier() }
        }
    }
    state.pageNotice?.takeIf { earlier != null && it.direction == PageDirection.EARLIER }?.let {
        Text(
            it.text,
            style = OpenMaps.type.note,
            color = colors.muted,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("pageNotice"),
            textAlign = TextAlign.End
        )
    }
    if (state.regionalOnly) {
        Text(
            "Ohne Fernverkehr wie ICE, EC, FlixTrain und Nachtzüge – für das Deutschlandticket.",
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.padding(top = 6.dp).testTag("regionalOnlyNote")
        )
    }
    // An expired or not yet valid timetable explains missing connections, so it stays above them; the rest is in the footer.
    timetableNotice(state.dataStatus, now.withZoneSameInstant(PlanningZone).toLocalDate())?.takeIf { it.warning }?.let { notice ->
        Text(
            notice.text,
            style = OpenMaps.type.label,
            color = colors.warn,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp).testTag("timetableStatus")
        )
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun TransitNotes(state: PlannerState, now: ZonedDateTime) {
    val colors = OpenMaps.colors
    val live = state.connections?.let { connections -> connections.any { it.live } } ?: (state.dataStatus?.realtime == true)
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.padding(top = 5.dp, end = 8.dp).size(8.dp).background(if (live) colors.live else colors.walk, RoundedCornerShape(4.dp))
        )
        Text(
            if (live) {
                "Mit Live-Daten, wo Verkehrsbetriebe sie liefern. Ausgefallene Fahrten sind als solche markiert."
            } else {
                "Gerade keine Live-Daten – nach Sollfahrplan, Verspätungen sind nicht berücksichtigt."
            },
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("scheduleNotice")
        )
    }
    timetableNotice(state.dataStatus, now.withZoneSameInstant(PlanningZone).toLocalDate())?.takeIf { !it.warning }?.let { notice ->
        Text(notice.text, style = OpenMaps.type.label, color = colors.muted, modifier = Modifier.testTag("timetableStatus"))
    }
}

/** DB-IP's licence (CC BY 4.0) asks for its name wherever its data is used. */
private const val ROUGH_START_ATTRIBUTION = "IP Geolocation by DB-IP (db-ip.com), CC BY 4.0"

@Composable
private fun SheetFooter(state: PlannerState, now: ZonedDateTime, settings: () -> Unit) {
    val colors = OpenMaps.colors
    Column(Modifier.padding(top = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.mode == TravelMode.TRANSIT) TransitNotes(state, now)
        Text(
            if (state.mode == TravelMode.BICYCLE) {
                "Entfernung und Fahrzeit sind Schätzungen."
            } else if (state.mode == TravelMode.CAR) {
                "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen."
            } else {
                "${state.dataStatus?.transitAttribution ?: "Fahrplandaten: VRS, Datenlizenz Deutschland Zero 2.0"}${state.dataStatus?.feedVersion?.let { " · $it" }.orEmpty()}."
            },
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("transitAttribution")
        )
        if (state.mode == TravelMode.TRANSIT && state.rentalSuggestion != null) {
            state.dataStatus?.rentalAttribution?.let {
                Text("$it.", style = OpenMaps.type.label, color = colors.muted, modifier = Modifier.testTag("rentalAttribution"))
            }
        }
        Text(
            coverageText(state.dataStatus),
            style = OpenMaps.type.label,
            color = colors.muted,
            modifier = Modifier.testTag("planningArea")
        )
        state.dataStatus?.let { status ->
            (status.mapDate ?: status.osmTimestamp?.atZone(PlanningZone)?.toLocalDate())?.let {
                Text(
                    "Kartendaten: © OpenMapTiles © OpenStreetMap contributors, Stand ${dayLabel(it, year = true)}",
                    style = OpenMaps.type.label,
                    color = colors.muted,
                    modifier = Modifier.testTag("mapDataStatus")
                )
            }
        }
        if (state.roughStart) {
            Text(
                "Ungefährer Ort beim Start: $ROUGH_START_ATTRIBUTION",
                style = OpenMaps.type.label,
                color = colors.muted,
                modifier = Modifier.testTag("roughStartAttribution")
            )
        }
        TextButton(onClick = settings, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("endpointSettings")) {
            Icon(Glyphs.Settings, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Dienst-Endpunkt", style = OpenMaps.type.label.inControl(), color = colors.muted)
        }
    }
}

/** The cause in words plus the one action that can make the next attempt succeed; start, destination, mode and time stay. */
@Composable
private fun PlanningFailure(problem: PlanningProblem, retry: () -> Unit, changeTime: () -> Unit, edit: () -> Unit) {
    val colors = OpenMaps.colors
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.warnSurface) {
        Column(Modifier.padding(16.dp)) {
            Text(problem.message, color = colors.warn, modifier = Modifier.testTag("routeError"))
            when (problem.recovery) {
                Recovery.RETRY -> Button(
                    onClick = retry,
                    modifier = Modifier.padding(top = 8.dp).testTag("retryPlan")
                ) { Text("Erneut versuchen") }
                Recovery.CHANGE_TIME -> OutlinedButton(
                    onClick = changeTime,
                    modifier = Modifier.padding(top = 8.dp).testTag("changeTime")
                ) {
                    Text("Andere Zeit wählen", color = colors.text)
                }
                // The point outside the data is preselected: a map tap or the fields replace it.
                Recovery.CHANGE_START -> OutlinedButton(onClick = edit, modifier = Modifier.padding(top = 8.dp).testTag("changeStart")) {
                    Text("Start ändern", color = colors.text)
                }
                Recovery.CHANGE_DESTINATION -> OutlinedButton(
                    onClick = edit,
                    modifier = Modifier.padding(top = 8.dp).testTag("changeDestination")
                ) {
                    Text("Ziel ändern", color = colors.text)
                }
                Recovery.NONE -> Unit
            }
        }
    }
}

/** "Später" below the connections, like a timetable; a page that adds nothing says so here. */
@Composable
private fun PageButton(direction: PageDirection, state: PlannerState, load: (PageDirection) -> Unit) {
    val colors = OpenMaps.colors
    val busy = state.paging == direction
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(
            onClick = { load(direction) },
            enabled = state.paging == null,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.accent, disabledContentColor = colors.muted),
            modifier = Modifier.heightIn(min = 48.dp).testTag("laterConnections")
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), color = colors.accent, strokeWidth = 2.dp)
            } else {
                Icon(Glyphs.ChevronDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (busy) "Spätere Verbindungen werden gesucht …" else "Später",
                style = OpenMaps.type.title.inControl(),
                fontWeight = FontWeight.SemiBold
            )
        }
        state.pageNotice?.takeIf { it.direction == direction }?.let {
            Text(
                it.text,
                style = OpenMaps.type.note,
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
    val colors = OpenMaps.colors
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
        Text("Früher", style = OpenMaps.type.title.inControl(), fontWeight = FontWeight.SemiBold)
    }
}

private fun Endpoint.fieldText() = label ?: String.format(Locale.ROOT, "Kartenpunkt · %.4f, %.4f", point.latitude, point.longitude)

@Composable
private fun SearchField(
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
private fun PlaceRow(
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
private fun RowLine() = HorizontalDivider(Modifier.padding(start = 52.dp), color = OpenMaps.colors.line)

@Composable
private fun ListCaption(text: String) {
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
private fun SearchList(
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

/** The way back in the bar at the top: from the search's list or from the place view. */
private class BarBack(val tag: String, val label: String, val action: () -> Unit)

/**
 * The place view as a sheet at the bottom edge, at most 60 % of the height; its content scrolls beyond that. Name,
 * kind, place and distance, opening hours with "Geöffnet · bis 18:00", wheelchair access, phone and website as far as OSM has
 * them; at the bottom "Route hierhin" (from the planning "Zurück zur Route") and the star. Phone and website open only on
 * a tap, in the phone or browser app; the app itself still talks only to the own service.
 */
@Composable
private fun PlaceSheet(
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
                            if (details == null) "Keine Öffnungszeiten oder Kontaktdaten bekannt." else "Angaben laut OpenStreetMap, ohne Gewähr.",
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
private fun DestinationPlaceLine(destination: Endpoint, now: ZonedDateTime, arrival: Instant?, band: Boolean, open: () -> Unit) {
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
private sealed interface PlaceStatus {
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
private fun placeStatus(destination: Endpoint, now: ZonedDateTime, arrival: Instant?): PlaceStatus? {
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
private fun PlaceStatusText(status: PlaceStatus, style: TextStyle, maxLines: Int = Int.MAX_VALUE, short: Boolean = false) {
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
private fun ArrivalNote(destination: Endpoint?, arrival: Instant) {
    val hours = destination?.hours ?: return
    val note = remember(hours, arrival) { arrivalNote(OpeningHours.parse(hours), arrival.atZone(PlanningZone).toLocalDateTime()) } ?: return
    Text(note, style = OpenMaps.type.note, color = OpenMaps.colors.warn, modifier = Modifier.padding(top = 8.dp).testTag("arrivalNote"))
}

@Composable
private fun EndpointDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(current) }
    var error by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Eigener Dienstendpunkt") }, text = {
        Column {
            Text(endpointHint(BuildConfig.DEBUG), style = OpenMaps.type.note.inControl(), modifier = Modifier.testTag("endpointHint"))
            OutlinedTextField(value, {
                value = it
                error = false
            }, label = { Text("Basis-URL") }, singleLine = true, isError = error)
            if (error) Text("HTTPS-URL oder lokale Entwicklungsadresse ohne Pfad eingeben.", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(onClick = {
            val endpoint = runCatching { validateEndpoint(value) }.getOrNull()
            if (endpoint == null) error = true else onSave(endpoint)
        }) { Text("Übernehmen") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } })
}

/** Jetzt, Abfahrt or Ankunft bis with date and 24-hour time in [PlanningZone]; invalid local times stay in the dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(current: TransitTime, now: ZonedDateTime, onDismiss: () -> Unit, onChoose: (TimeKind, LocalDateTime) -> String?) {
    val today = now.withZoneSameInstant(PlanningZone).toLocalDate()
    val initial = current.planned?.toLocalDateTime() ?: now.withZoneSameInstant(PlanningZone).toLocalDateTime()
    // Saveable: a switch to the dark design recreates the activity, and the open choice must not fall back to "Jetzt".
    var kind by rememberSaveable { mutableStateOf(current.kind) }
    var date by rememberSaveable { mutableStateOf(initial.toLocalDate()) }
    val time = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Reisezeit für ÖPNV") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()).testTag("timeDialog")) {
            for (option in TimeKind.entries) {
                Row(
                    Modifier.fillMaxWidth().selectable(selected = kind == option, role = Role.RadioButton) {
                        kind = option
                        error = null
                    }
                        .padding(vertical = 2.dp).testTag(option.tag),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = kind == option, onClick = null)
                    Text(option.label)
                }
            }
            if (kind == TimeKind.NOW) {
                Text(
                    "Plant ab der aktuellen Uhrzeit (Ortszeit Europe/Berlin).",
                    style = OpenMaps.type.note.inControl(),
                    color = OpenMaps.colors.muted
                )
            } else {
                Text("Datum", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = date == today, onClick = {
                        date = today
                        error = null
                    }, label = { Text("Heute") }, modifier = Modifier.testTag("dayToday"))
                    FilterChip(selected = date == today.plusDays(1), onClick = {
                        date = today.plusDays(1)
                        error = null
                    }, label = { Text("Morgen") }, modifier = Modifier.testTag("dayTomorrow"))
                }
                TextButton(onClick = {
                    pickDate = true
                }, modifier = Modifier.testTag("pickDate")) { Text("${dayLabel(date, year = true)} · anderes Datum wählen") }
                Text("Uhrzeit (Ortszeit Europe/Berlin)", fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
                TimeInput(time, Modifier.testTag("timeInput"))
                Text(
                    "Sollfahrplan: Verbindungen gibt es nur im geladenen Fahrplanzeitraum.",
                    style = OpenMaps.type.label.inControl(),
                    color = OpenMaps.colors.muted
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp).testTag("timeError")) }
        }
    }, confirmButton = {
        TextButton(onClick = {
            error = onChoose(kind, date.atTime(time.hour, time.minute))
        }, modifier = Modifier.testTag("confirmTime")) { Text("Übernehmen") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } })
    if (pickDate) {
        // The date picker works on UTC midnight millis; only the calendar date is taken from it.
        val picker = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { pickDate = false }, confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let {
                    date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                    error = null
                }
                pickDate = false
            }, modifier = Modifier.testTag("confirmDate")) { Text("OK") }
        }, dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Abbrechen") } }) {
            DatePicker(picker)
        }
    }
}
