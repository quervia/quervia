package de.quervia.app.map

import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.label
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.MapStop
import de.quervia.app.planner.PlaceView
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.RoutePill
import de.quervia.app.planner.StopLabel
import de.quervia.app.planner.label
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.cssHex
import de.quervia.app.transit.label
import de.quervia.app.transit.mapStops
import de.quervia.app.ui.Palette
import de.quervia.app.ui.Quervia
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.gestures.MoveGestureDetector
import org.maplibre.android.gestures.RotateGestureDetector
import org.maplibre.android.gestures.ShoveGestureDetector
import org.maplibre.android.gestures.StandardScaleGestureDetector
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/**
 * How far, in pixels, controls cover the map from its top and bottom edge: the search card with its chips above,
 * the sheet with the map attribution and the button to the own position below. Framing keeps start and destination
 * with their symbols between them. Across, the map beside the column also runs under the navigation buttons on its [right].
 * On its [left] a card over the map, such as the chosen trip's inset, keeps the framed route clear of it; a card at its top
 * keeps the route below [held], which framing keeps whole however much of the map it takes. Below its top a [fade] of the status
 * bar's ground, which framing keeps clear for the name of a start at the top of the route.
 */
internal data class MapCover(
    val top: Float,
    val bottom: Float,
    val right: Float = 0f,
    val left: Float = 0f,
    val held: Float = 0f,
    val fade: Float = 0f
)

@Composable
internal fun RouteMap(
    styleJson: String,
    state: PlannerState,
    onPoint: (MapPoint) -> Unit,
    modifier: Modifier = Modifier,
    onCenter: (MapPoint) -> Unit = {},
    cover: MapCover? = null,
    onRecentered: (Int) -> Unit = {},
    follow: Boolean = true,
    onGesture: () -> Unit = {},
    onPlace: ((String, MapPoint) -> Unit)? = null,
    placeCover: MapCover? = null,
    onTouched: () -> Unit = {},
    strip: Boolean = false,
    trip: Boolean = false,
    frameKey: Int = 0,
    saveKey: String = "planner"
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val owner = LocalLifecycleOwner.current
    val latestState by rememberUpdatedState(state)
    val latestOnPoint by rememberUpdatedState(onPoint)
    val latestOnPlace by rememberUpdatedState(onPlace)
    val latestOnStop by rememberUpdatedState(LocalStopTap.current)
    val latestOnCenter by rememberUpdatedState(onCenter)
    val latestCover by rememberUpdatedState(cover)
    val latestOnRecentered by rememberUpdatedState(onRecentered)
    val latestOnGesture by rememberUpdatedState(onGesture)
    val latestOnTouched by rememberUpdatedState(onTouched)
    val navigating = state.navigation != null
    val latestNavigating by rememberUpdatedState(navigating)
    val mapReady = LocalMapReady.current
    val fixedView = LocalFixedView.current
    // Saved under fixed keys: across the map sits elsewhere in the tree than upright, and a rotation must still find its camera.
    var camera by rememberSaveable(key = "$saveKey.camera") { mutableStateOf(doubleArrayOf(50.94, 6.96, 12.4, 0.0, 0.0)) }
    // Saved across recreation so a rotation does not undo the user's own panning.
    var framed by rememberSaveable(key = "$saveKey.framed") { mutableIntStateOf(0) }
    // The map's size as the strip above the connections, until the large map has framed the route anew.
    var stripSize by rememberSaveable(key = "$saveKey.strip") { mutableIntStateOf(0) }
    val latestStrip by rememberUpdatedState(strip)
    // The map over the chosen trip fills with the trip, as the large map does with a route; the strip above the list only keeps it in view.
    val latestTrip by rememberUpdatedState(trip)
    // Set by the user's first own move of the map; from then on the first view no longer follows their position.
    var touched by rememberSaveable(key = "$saveKey.touched") { mutableStateOf(false) }
    // The place view's point the map was last moved to, so a recreated map does not move to it again.
    var shownPlace by rememberSaveable(key = "$saveKey.shownPlace") { mutableStateOf<String?>(null) }
    val density = LocalDensity.current.density
    val colors = Quervia.colors
    val latestColors by rememberUpdatedState(colors)
    val accent = colors.accent.toArgb().cssHex()
    val casing = colors.surface.toArgb().cssHex()
    val themedStyle = remember(styleJson, colors.dark) { if (colors.dark) darkMapStyle(styleJson) else styleJson }
    val view = remember {
        MapLibre.getInstance(context)
        // A fixed map over the main one draws into a texture: two surfaces would stack by their own rules, not by the layout's.
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(fixedView != null)
        MapView(context, options).also {
            if (fixedView != null) it.tag = FIXED_MAP_TAG
            it.onCreate(null)
        }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val carBand = remember { CarBand() }
    // The planning shows the map as a strip above the connections or over the full height; a new size frames again.
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    // Where the first view left the camera, or where it opened; anything else that moves it ends the first view.
    var startCamera by remember { mutableStateOf<CameraPosition?>(null) }
    // The position and zoom of a first view that shows five minutes on foot around it, as long as nothing else moved the map.
    var walkStart by rememberSaveable(key = "$saveKey.walkStart") { mutableStateOf<DoubleArray?>(null) }

    // The free part of the map once the controls around it have been measured; the whole map if they never are.
    suspend fun freeMap(): MapCover? = withTimeoutOrNull(2_000) { snapshotFlow { latestCover }.filterNotNull().first() }
    var readyStyle by remember { mutableStateOf<Style?>(null) }
    // Where the route's stop names may stand: the free map under the cover, unless the caller names its own room for them.
    val nameCover = LocalNameCover.current ?: NameCover(cover)
    val latestNameCover by rememberUpdatedState(nameCover)
    // Only the stops' names grow with the device's font size, up to 1.3 like the rest of the map's text would crowd it.
    val stopText = stopTextSize(LocalDensity.current.fontScale)
    val latestStopText by rememberUpdatedState(stopText)
    val shownNames = LocalShownNames.current
    val routeNames = remember(shownNames, density) { RouteNames(shownNames, density) }
    // The controls laid over this map, and where the map lies in the window, which their boxes are measured in. A fixed map in a
    // card has none over it.
    val obstacles = LocalMapObstacles.current.takeIf { fixedView == null }
    val mapOrigin = remember { arrayOf(Offset.Zero) }
    fun screenOf(loaded: MapLibreMap, point: MapPoint) = loaded.projection.toScreenLocation(point.latLng()).let { Offset(it.x, it.y) }

    /** The own position's halo on the screen, if it is drawn. */
    fun haloBox(loaded: MapLibreMap, route: MapRoute): Rect? =
        latestState.ownDot(route.vehicle != null)?.let { Rect(screenOf(loaded, it), POSITION_HALO_DP * density) }
    fun controls(): List<Rect> = obstacles?.on(mapOrigin[0]).orEmpty().map { it.inflate(OBSTACLE_CLEAR_DP * density) }

    // The map above the connection list, which shows a whole trip; not the chosen trip's, nor one in a card.
    fun listMap() = latestState.navigation == null && !latestTrip && fixedView == null
    fun fitLabels(style: Style, loaded: MapLibreMap) {
        val now = latestState
        val route = now.mapRoute
        // On the list's map the names keep apart from the start, the position and each other.
        val spread = if (listMap() && now.mode == TravelMode.TRANSIT) {
            val marks = listOfNotNull(now.drawnStart?.point, now.ownDot(aboard = false))
            Spread(marks.map { screenOf(loaded, it) }, LIST_NAME_APART_DP * density)
        } else {
            null
        }
        val halo = haloBox(loaded, route)?.inflate(OBSTACLE_CLEAR_DP * density)
        val room = latestNameCover.room(view.width, view.height)?.around(NamesAround(controls(), spread, halo))
        routeNames.fit(style, loaded, route, room, latestStopText * density)
    }
    // Which transfers were drawn as capsules, and which of those as rings, at the zoom last drawn at, so a camera at rest redraws
    // the stops only when that changes.
    val capsules = remember { arrayOfNulls<Pair<List<Pair<Boolean, Boolean>>, List<MapPoint>>>(1) }
    fun stopsAtZoom(style: Style, loaded: MapLibreMap?, colors: Palette) {
        val zoom = loaded?.cameraPosition?.zoom ?: 0.0
        val now = latestState
        val stops = now.mapStops
        // On the list's map a stop right at the start is not drawn as a mark of its own: the start marks it. On a map of the whole
        // trip, the list's or the chosen trip's, neither is a stop close to the position's disc, which marks "here".
        val start = now.drawnStart?.point?.takeIf { listMap() }
        val own = now.ownDot(aboard = false)?.takeIf { now.navigation == null && fixedView == null }
        val marks = listOfNotNull(start?.let { it to AT_START_DP }, own?.let { it to AT_POSITION_DP + POSITION_DOT_DP + POSITION_RIM_DP })
        val atStart = if (marks.isEmpty() || loaded == null) {
            emptyList()
        } else {
            val near = marks.map { (point, reach) -> screenOf(loaded, point) to reach * density }
            stops.flatMap { listOfNotNull(it.point, it.transfer?.point) }
                .filter { stop -> screenOf(loaded, stop).let { at -> near.any { (from, reach) -> (at - from).getDistance() < reach } } }
        }
        // The destination's dot stands in place of the ring where the last ride is left.
        val left = atStart + listOfNotNull(now.mapRoute.rideEnd.takeIf { now.destination != null })
        val drawn = stops.map { drawnAsCapsule(it, zoom) to capsuleAsRing(it, zoom) } to left
        if (drawn == capsules[0]) return
        capsules[0] = drawn
        updateStops(style, stops, colors, zoom, left.toSet())
    }
    // The pills drawn at the camera last at rest, so that they are set anew only when that changes.
    val shownPills = remember { arrayOfNulls<List<RoutePill>>(1) }
    val pillSizes = remember(context) { pillSizes(context) }
    fun pillsInView(style: Style, loaded: MapLibreMap?, fresh: Boolean = false) {
        if (fresh) shownPills[0] = null
        val route = latestState.mapRoute
        val pills = if (loaded == null || view.width == 0) {
            route.pills
        } else {
            val screen = { point: MapPoint -> screenOf(loaded, point) }
            val now = latestState
            // No pill beside the position, its halo, the start or the destination's dot, which MapLibre would drop it beside; none
            // over a stop's name, which
            // the map would hide it behind, as the names are set first, nor under a control over the map.
            val halo = haloBox(loaded, route)
            val marks = listOfNotNull(
                (now.navigation?.shownPosition ?: now.position?.point).takeIf { halo == null },
                route.vehicle?.at,
                now.drawnStart?.point,
                route.destinationMark(now.destination?.point)
            ).map(screen)
            pillsOnScreen(
                route.pills,
                route.legs,
                screen,
                PillRoom(
                    PILL_LEAST_DP * density,
                    PILL_CLEAR_DP * density,
                    latestNameCover.room(view.width, view.height)?.free,
                    pillSizes,
                    PILL_EDGE_DP * density,
                    // MapLibre keeps a pill and a name their paddings apart, or drops the pill.
                    KeepOff(
                        marks,
                        routeNames.boxes.map { it.inflate((LABEL_PADDING + PILL_PADDING) * density) },
                        listOfNotNull(halo),
                        controls(),
                        (PILL_WALK_DP + WALK_DOT_DP / 2) * density,
                        PILL_APART_DP * density
                    )
                ),
                loaded.seenArea()
            )
        }
        if (pills == shownPills[0]) return
        shownPills[0] = pills
        setPills(style, pills, route.boardingPills(), latestColors, context)
    }

    // The names first: the pills keep off them.
    fun refit(style: Style, loaded: MapLibreMap) {
        fitLabels(style, loaded)
        pillsInView(style, loaded)
    }
    fun saveCamera(loaded: MapLibreMap) {
        val position = loaded.cameraPosition
        // Framing leaves a padding in the camera, so its target is the middle of the free area, not of the view.
        // The padding is not restored, so the point in the middle of the view is kept: the map looks the same after recreation.
        val padded = position.padding?.any { it != 0.0 } == true && view.width > 0 && view.height > 0
        val target = if (padded) {
            loaded.projection.fromScreenLocation(
                PointF(view.width / 2f, view.height / 2f)
            )
        } else {
            position.target ?: return
        }
        camera = doubleArrayOf(target.latitude, target.longitude, position.zoom, position.tilt, position.bearing)
    }
    DisposableEffect(view, owner) {
        view.onStart()
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onResume()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> {
                    map?.let(::saveCamera)
                    view.onPause()
                }
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view.onPause()
            view.onStop()
            view.onDestroy()
        }
    }
    AndroidView(
        factory = {
            view.apply {
                getMapAsync { loaded ->
                    loaded.uiSettings.isAttributionEnabled = false // Attribution is persistently visible in Compose.
                    loaded.uiSettings.isLogoEnabled = false
                    // The app's own north needle stands where the map is turned (NorthNeedle).
                    loaded.uiSettings.isCompassEnabled = false
                    if (fixedView != null) loaded.uiSettings.setAllGesturesEnabled(false)
                    loaded.cameraPosition = CameraPosition.Builder()
                        .target(LatLng(camera[0], camera[1])).zoom(camera[2]).tilt(camera[3]).bearing(camera[4]).build()
                    startCamera = loaded.cameraPosition
                    loaded.addOnCameraMoveListener { readyStyle?.let { carBand.widen(it, loaded) } }
                    loaded.addOnCameraIdleListener {
                        readyStyle?.let {
                            fitLabels(it, loaded)
                            stopsAtZoom(it, loaded, latestColors)
                            pillsInView(it, loaded)
                        }
                        saveCamera(loaded)
                        loaded.cameraPosition.target?.let { latestOnCenter(MapPoint(it.latitude, it.longitude)) }
                    }
                    loaded.addOnMapClickListener { point ->
                        // A named place symbol under the finger opens the place view; anywhere else the point is taken as before.
                        val place = latestOnPlace?.let { tappedPlace(loaded, point, density) }
                        if (place != null) {
                            (latestOnStop.takeIf { place.stop } ?: latestOnPlace)?.invoke(place.name, place.point)
                        } else {
                            latestOnPoint(MapPoint(point.latitude, point.longitude))
                        }
                        true
                    }
                    // Only the user's own finger counts. The gesture listeners are told directly: the camera's "move started" is
                    // dropped while a following animation runs, and with a fix every second one nearly always does.
                    val gesture = {
                        if (!touched) {
                            touched = true
                            latestOnTouched()
                        }
                        if (latestNavigating) latestOnGesture()
                    }
                    // Restored after the app was ended in the background: the user had moved the map before.
                    if (touched) latestOnTouched()
                    loaded.addOnMoveListener(object : MapLibreMap.OnMoveListener {
                        override fun onMoveBegin(detector: MoveGestureDetector) = gesture()
                        override fun onMove(detector: MoveGestureDetector) = Unit
                        override fun onMoveEnd(detector: MoveGestureDetector) = Unit
                    })
                    loaded.addOnScaleListener(object : MapLibreMap.OnScaleListener {
                        override fun onScaleBegin(detector: StandardScaleGestureDetector) = gesture()
                        override fun onScale(detector: StandardScaleGestureDetector) = Unit
                        override fun onScaleEnd(detector: StandardScaleGestureDetector) = Unit
                    })
                    loaded.addOnRotateListener(object : MapLibreMap.OnRotateListener {
                        override fun onRotateBegin(detector: RotateGestureDetector) = gesture()
                        override fun onRotate(detector: RotateGestureDetector) = Unit
                        override fun onRotateEnd(detector: RotateGestureDetector) = Unit
                    })
                    loaded.addOnShoveListener(object : MapLibreMap.OnShoveListener {
                        override fun onShoveBegin(detector: ShoveGestureDetector) = gesture()
                        override fun onShove(detector: ShoveGestureDetector) = Unit
                        override fun onShoveEnd(detector: ShoveGestureDetector) = Unit
                    })
                    // Double tap and quick zoom have no listener of their own.
                    loaded.addOnCameraMoveStartedListener { reason ->
                        if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) gesture()
                    }
                    map = loaded
                    mapReady(loaded)
                }
            }
        },
        modifier = modifier.onSizeChanged {
            mapSize = it
        }.onGloballyPositioned {
            mapOrigin[0] = it.positionInWindow()
        }.semantics { contentDescription = if (readyStyle != null) "Karte bereit" else "Karte lädt" }
    )
    // The start map shows the stops in walking distance of a precise position until a destination is chosen; that distance
    // is measured anew only after the user walked a bit, so a fix every second does not refilter the map.
    val startMap = state.destination == null && !navigating
    val precise = state.position?.takeUnless { it.approximate }?.point
    val walkAnchor = remember { arrayOfNulls<MapPoint>(1) }
    val walkCenter = precise?.let { here -> walkAnchor[0]?.takeIf { metersBetween(it, here) <= WALK_STEP_METERS } ?: here }
    walkAnchor[0] = walkCenter
    // The stops in the tiles loaded last, read each time the map has settled; the H drawn from them are one per stop.
    var masts by remember { mutableStateOf(StopsRead(emptyList(), null)) }
    val latestWalkCenter by rememberUpdatedState(walkCenter)
    val latestStartMap by rememberUpdatedState(startMap)
    val latestMasts by rememberUpdatedState(masts)
    val stopLook = StopLook(stopText, state.placeView?.takeIf { it.isStop }?.place?.point)
    val latestStopLook by rememberUpdatedState(stopLook)
    LaunchedEffect(readyStyle, walkCenter, startMap, masts, stopLook) {
        readyStyle?.let { showStops(it, walkCenter, startMap, masts, stopLook) }
    }
    DisposableEffect(view, map) {
        val loaded = map
        val listener = MapView.OnDidBecomeIdleListener {
            val style = loaded?.style?.takeIf { it.isFullyLoaded && loaded.cameraPosition.zoom >= STOP_ZOOM }
            if (style != null) {
                masts = StopsRead(
                    stopMasts(style),
                    freeArea(loaded, view.width.toFloat(), view.height.toFloat(), latestCover)
                )
            }
        }
        if (loaded != null) view.addOnDidBecomeIdleListener(listener)
        onDispose { view.removeOnDidBecomeIdleListener(listener) }
    }
    LaunchedEffect(map, themedStyle) {
        readyStyle = null
        val symbols = Style.Builder().fromJson(themedStyle)
        PoiKind.entries.forEach {
            symbols.withImage(
                it.image,
                poiSymbol(it, resources.displayMetrics.densityDpi, dark = colors.dark)
            )
        }
        symbols.withImage(STOP_IMAGE, stopSymbol(resources.displayMetrics.densityDpi, dark = colors.dark))
        symbols.withImage(STOP_DOT, stopDot(resources.displayMetrics.densityDpi))
        symbols.withImage(
            RIDER_ARROW,
            riderArrow(resources.displayMetrics.densityDpi, colors.accent.toArgb(), colors.surface.toArgb())
        )
        symbols.withImage(DOT_ROOM, dotRoom(resources.displayMetrics.densityDpi))
        val dpi = resources.displayMetrics.densityDpi
        symbols.withImage(PLACE_PIN, placePin(dpi, colors.text.toArgb(), colors.surface.toArgb()))
        symbols.withImage(PLACE_PIN_STOP, placePin(dpi, colors.text.toArgb(), colors.surface.toArgb(), pinStopSign(dpi, colors.dark)))
        map?.setStyle(symbols) { style ->
            // The route with its stops and transfers lies below the map's names: a name keeps its letters over the route, while
            // start, destination and the own position stay on top of everything and the names move aside for them. The stops'
            // dots, symbols only so they give way to the route's marks, stay below the route.
            val names = style.layers.firstOrNull { it is SymbolLayer && it.id != "stops-dot" }?.id
            fun underNames(layer: Layer) = if (names != null) style.addLayerBelow(layer, names) else style.addLayer(layer)
            addRouteLayers(style, colors, resources.displayMetrics.densityDpi, ::underNames)
            // A transfer whose two stops read as one place: a white capsule edged in ink from where one ride is left to where the
            // next is boarded, the walk between them dotted inside it; at one and the same stop a ring of the capsule's size.
            style.addSource(GeoJsonSource(TRANSFERS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
            val capsule = Expression.eq(Expression.geometryType(), Expression.literal("LineString"))
            underNames(
                LineLayer("transfer-casing", TRANSFERS).withFilter(capsule)
                    .withProperties(lineColor(colors.text.toArgb()), lineWidth(16f), lineCap("round"), lineJoin("round"))
            )
            underNames(
                LineLayer("transfer", TRANSFERS).withFilter(capsule)
                    .withProperties(lineColor(colors.surface.toArgb()), lineWidth(12f), lineCap("round"), lineJoin("round"))
            )
            underNames(
                CircleLayer("transfer-stop", TRANSFERS).withFilter(Expression.not(capsule))
                    .withProperties(
                        circleRadius(6f),
                        circleColor(colors.surface.toArgb()),
                        circleStrokeColor(colors.text.toArgb()),
                        circleStrokeWidth(2f)
                    )
            )
            // Where a ride is boarded or left: a white dot ringed in its line colour, grey for a cancelled ride; the stops a ride
            // passes smaller.
            style.addSource(GeoJsonSource(RIDE_STOPS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
            underNames(
                CircleLayer(RIDE_STOPS, RIDE_STOPS).withProperties(
                    circleRadius(Expression.switchCase(Expression.get("passed"), Expression.literal(3.5f), Expression.literal(4.5f))),
                    circleColor(colors.surface.toArgb()),
                    circleStrokeColor(Expression.toColor(Expression.get("color"))),
                    circleStrokeWidth(2.5f)
                )
            )
            style.addSource(GeoJsonSource("points", FeatureCollection.fromFeatures(emptyArray<Feature>())))
            // Same symbols as the search fields: the start a hollow ring, the destination a filled dot.
            val start = Expression.eq(Expression.get("kind"), Expression.literal(PointKind.START.key))
            style.addLayer(
                CircleLayer("endpoints", "points").withProperties(
                    circleRadius(7f),
                    circleColor(
                        Expression.switchCase(start, Expression.color(colors.surface.toArgb()), Expression.color(colors.accent.toArgb()))
                    ),
                    circleStrokeColor(
                        Expression.switchCase(start, Expression.color(colors.accent.toArgb()), Expression.color(colors.surface.toArgb()))
                    ),
                    circleStrokeWidth(Expression.switchCase(start, Expression.literal(3f), Expression.literal(2f)))
                )
            )
            // The place view's place: a pin with its tip on it, unlike the own position's disc; a stop's pin carries its H. The
            // names move aside for it.
            style.addSource(GeoJsonSource("place", FeatureCollection.fromFeatures(emptyArray<Feature>())))
            val pin = Expression.switchCase(Expression.get("stop"), Expression.literal(PLACE_PIN_STOP), Expression.literal(PLACE_PIN))
            style.addLayer(
                SymbolLayer("place", "place").withProperties(
                    iconImage(pin),
                    iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                    iconOffset(arrayOf(0f, PIN_EDGE_DP)),
                    iconAllowOverlap(true)
                )
            )
            style.addSource(GeoJsonSource("accuracy", FeatureCollection.fromFeatures(emptyArray<Feature>())))
            style.addLayer(FillLayer("accuracy", "accuracy").withProperties(fillColor(accent), fillOpacity(.12f), fillOutlineColor(accent)))
            style.addSource(GeoJsonSource("rider", FeatureCollection.fromFeatures(emptyArray<Feature>())))
            // The halo lies flat on the tilted map like the arrow; on the flat planning map it is the same circle as before.
            style.addLayer(
                CircleLayer("rider-halo", "rider").withProperties(
                    circleRadius(POSITION_HALO_DP),
                    circleColor(accent),
                    circleOpacity(.2f),
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
                )
            )
            // With a direction of travel the rider is an arrow turned to it, flat on the map, so it keeps pointing the way
            // of travel when the user turns the map; without one a dot.
            val turned = Expression.has(HEADING)
            style.addLayer(
                CircleLayer("rider", "rider").withFilter(Expression.not(turned))
                    .withProperties(
                        circleRadius(POSITION_DOT_DP),
                        circleColor(accent),
                        circleStrokeColor(casing),
                        circleStrokeWidth(POSITION_RIM_DP)
                    )
            )
            style.addLayer(
                SymbolLayer(RIDER_ARROW, "rider").withFilter(turned).withProperties(
                    iconImage(RIDER_ARROW),
                    iconRotate(Expression.toNumber(Expression.get(HEADING))),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )
            addRouteMarks(style, colors, stopText)
            // While a route is followed the map is quiet: place symbols only once zoomed far in, as in the car; stops stay.
            if (latestState.navigation != null) PLACE_SYMBOL_LAYERS.forEach { style.getLayer(it)?.minZoom = QUIET_PLACE_ZOOM }
            if (fixedView != null) PLACE_NAME_LAYERS.forEach { style.getLayer(it)?.setProperties(visibility(Property.NONE)) }
            val shown = latestState.mapRoute
            updateMap(style, latestState, shown, colors)
            carBand.follow(shown)
            map?.let { carBand.widen(style, it) }
            capsules[0] = null
            stopsAtZoom(style, map, colors)
            routeNames.reset()
            map?.let { fitLabels(style, it) }
            pillsInView(style, map, fresh = true)
            updatePlace(style, latestState.placeView)
            showStops(style, latestWalkCenter, latestStartMap, latestMasts, latestStopLook)
            readyStyle = style
        }
    }
    val rider = state.navigation?.shownPosition
    val heading = state.navigation?.progress?.bearing
    // While navigating, a fix too coarse to guide by is still shown, with its circle, as where the rider is now.
    val position = if (navigating) state.navigation?.roughFix else state.position
    // Only the rider on the route has a direction of travel; a coarse fix drawn instead of it stays a dot.
    val arrow = state.navigation?.heading?.takeIf { position == null }
    // On board the rider is the vehicle, in the line's colours, instead of the dot.
    // Made once per composition: the route, its pills, labels and vehicle all come from it.
    val route = state.mapRoute
    val vehicle = route.vehicle.takeIf { position == null }
    // The dot with its halo, which the route's names and pills keep clear of.
    val ownDot = state.ownDot(route.vehicle != null)
    LaunchedEffect(readyStyle, ownDot, position, arrow, vehicle) {
        val style = readyStyle ?: return@LaunchedEffect
        updateVehicle(style, vehicle, colors, resources.displayMetrics.densityDpi)
        style.getSourceAs<GeoJsonSource>("rider")?.setGeoJson(
            FeatureCollection.fromFeatures(
                listOfNotNull(ownDot).map {
                    Feature.fromGeometry(
                        Point.fromLngLat(it.longitude, it.latitude)
                    ).apply { if (arrow != null) addNumberProperty(HEADING, arrow) }
                }.toTypedArray()
            )
        )
        val area = position?.let { fix ->
            fix.accuracyMeters?.takeIf {
                it.isFinite() && it > 0f
            }?.let { accuracyCircle(fix.point, it.toDouble()) }
        }
        style.getSourceAs<GeoJsonSource>(
            "accuracy"
        )?.setGeoJson(FeatureCollection.fromFeatures(listOfNotNull(area).map(Feature::fromGeometry).toTypedArray()))
    }
    // While a guidance runs the stops off the route step back in grey, so the route is the only colour on the map.
    LaunchedEffect(readyStyle, navigating, colors) {
        readyStyle?.let { setStopImages(it, resources.displayMetrics.densityDpi, colors, quiet = navigating) }
    }
    val placeView = state.placeView
    LaunchedEffect(readyStyle, placeView?.place?.point, placeView?.isStop) { readyStyle?.let { updatePlace(it, placeView) } }
    // A place opened from the search may lie anywhere; the map moves to it once, unless it is already on free map.
    val placePoint = placeView?.place?.point
    LaunchedEffect(map, placePoint, placeCover) {
        if (placePoint == null) {
            shownPlace = null
            return@LaunchedEffect
        }
        val loaded = map ?: return@LaunchedEffect
        // Waits until the place card has been measured, so the place does not end up under it.
        val free = placeCover ?: return@LaunchedEffect
        val key = "${placePoint.latitude},${placePoint.longitude}"
        if (shownPlace == key) return@LaunchedEffect
        shownPlace = key
        val own = latestState.position?.takeIf { !it.approximate }
        val size = Size(view.width.toFloat(), view.height.toFloat())
        showPlace(loaded, size, density, ShownPlace(placePoint, placeView?.tapped == true, own?.point, own?.accuracyMeters), free)
    }
    val recenter = state.recenter
    LaunchedEffect(map, recenter?.id) {
        val loaded = map ?: return@LaunchedEffect
        val request = recenter ?: return@LaunchedEffect
        // Handed back at once: a map recreated by a rotation or design change must not move to the position again.
        latestOnRecentered(request.id)
        if (request.start) {
            // The first view never takes the map from the user, a framed route or anything else that moved it since.
            val now = loaded.cameraPosition
            val before = startCamera
            val moved = before?.target == null ||
                now.target == null ||
                now.target!!.distanceTo(before.target!!) > 1.0 ||
                abs(now.zoom - before.zoom) > .01
            if (touched || framed != 0 || moved) {
                latestOnTouched()
                return@LaunchedEffect
            }
            val free = if (request.walk) freeMap() else null
            if (touched || framed != 0) {
                latestOnTouched()
                return@LaunchedEffect
            }
            val zoom = request.zoom ?: now.zoom
            val update = if (request.walk) {
                aroundPoint(loaded, MapSize(view.width.toFloat(), view.height.toFloat(), density), request.point, free) { fit ->
                    walkStartZoom(fit, zoom)
                }
            } else {
                CameraUpdateFactory.newLatLngZoom(request.point.latLng(), zoom)
            }
            loaded.moveCamera(update)
            startCamera = loaded.cameraPosition
            walkStart = if (request.walk) doubleArrayOf(request.point.latitude, request.point.longitude, zoom) else null
            return@LaunchedEffect
        }
        walkStart = null
        val update = if (request.walk) {
            aroundPoint(loaded, MapSize(view.width.toFloat(), view.height.toFloat(), density), request.point, freeMap()) { fit ->
                request.zoom ?: maxOf(loaded.cameraPosition.zoom, walkStartZoom(fit, POSITION_WALK_ZOOM))
            }
        } else {
            CameraUpdateFactory.newLatLngZoom(
                request.point.latLng(),
                request.zoom ?: maxOf(loaded.cameraPosition.zoom, POSITION_WALK_ZOOM)
            )
        }
        loaded.animateCamera(update, 600)
    }
    // A rotation while the first view is still untouched shows the five minutes on foot whole in the new shape of the map as well, and so
    // does a free map that changes once the system bars are known.
    LaunchedEffect(map, mapSize, cover) {
        val loaded = map ?: return@LaunchedEffect
        val shown = walkStart ?: return@LaunchedEffect
        if (touched || framed != 0 || !latestState.idle || latestState.placeView != null) {
            walkStart = null
            return@LaunchedEffect
        }
        val free = freeMap()
        if (touched || framed != 0) {
            walkStart = null
            return@LaunchedEffect
        }
        val point = MapPoint(shown[0], shown[1])
        val update = aroundPoint(loaded, MapSize(view.width.toFloat(), view.height.toFloat(), density), point, free) { fit ->
            walkStartZoom(fit, shown[2])
        }
        loaded.moveCamera(update)
        startCamera = loaded.cameraPosition
    }
    // A finger on the map stops the following until "Zur Position": no jerk back while looking around.
    val following = navigating && follow
    // The zoom the following camera last took; a new following starts from street level.
    var followZoom by remember(following) { mutableStateOf<Double?>(null) }
    val riding = route.vehicle
    val offered = route.legs.any { it.look == RouteLook.OFFERED }
    LaunchedEffect(map, following, rider, heading, state.navigation?.route, cover, riding, route.labels, stopText, offered, route.turn) {
        val loaded = map ?: return@LaunchedEffect
        if (!following) return@LaunchedEffect
        val textPx = stopText * density
        val frame =
            nextStopFrame(route, rider, heading, density) {
                FramedName(it.at, routeNames.sizeOf(it, textPx), LABEL_OFFSET * textPx)
            }
        if (frame != null && loaded.followFrame(frame, Size(view.width.toFloat(), view.height.toFloat()), cover, density, offered)) {
            return@LaunchedEffect
        }
        val target = rider ?: state.navigation?.route?.points?.firstOrNull() ?: return@LaunchedEffect
        // The rider sits in the lower third of the map between the step at the top and the bar at the bottom, so more of
        // the road ahead shows; also in landscape, where little map is left between them.
        val top = cover?.top?.toDouble() ?: 0.0
        val bottom = cover?.bottom?.toDouble() ?: 0.0
        val free = maxOf(0.0, view.height - top - bottom)
        val padTop = top + free * RIDER_LOW
        val reach = state.navigation?.let(FollowReach::of)
        val turn = route.turn
        val wanted = if (reach != null && turn != null && rider != null) {
            val middle = (padTop + view.height - bottom) / 2
            val half = view.width / 2f - maxOf(cover?.left ?: 0f, cover?.right ?: 0f)
            val room =
                FollowView(
                    2 * half,
                    view.height.toFloat(),
                    (middle - top).toFloat(),
                    (view.height - bottom - middle).toFloat(),
                    TURN_EDGE_DP * density,
                    pixelsPerMeter(0.0, rider.latitude, density)
                )
            turnZoom(rider, turn, heading ?: 0.0, room, reach)
        } else {
            FOLLOW_ZOOM
        }
        val zoom = steadyZoom(followZoom, wanted).also { followZoom = it }
        loaded.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(target.latLng())
                    .zoom(zoom).tilt(FOLLOW_TILT).bearing(heading ?: 0.0).padding(0.0, padTop, 0.0, bottom).build()
            ),
            RIDE_MOVE_MS
        )
    }
    val legs = route.legs
    LaunchedEffect(readyStyle, state.start, state.destination, route, navigating) {
        val style = readyStyle ?: return@LaunchedEffect
        updateMap(style, state, route, colors)
        carBand.follow(route)
        map?.let { carBand.widen(style, it) }
        capsules[0] = null
        stopsAtZoom(style, map, colors)
        routeNames.reset()
        map?.let { fitLabels(style, it) }
        pillsInView(style, map, fresh = true)
    }
    // A card put over the map, a new free map or another font size: the names fit anew, and the pills keep to the free map.
    LaunchedEffect(readyStyle, map, nameCover, stopText) {
        val style = readyStyle ?: return@LaunchedEffect
        map?.let { refit(style, it) }
    }
    // A control shown or moved over the map: the names and pills keep clear of it once it rests. While the window changes, as
    // the keyboard opens or the screen turns, the controls move every frame; a fit each frame would hold up the main thread.
    LaunchedEffect(readyStyle, map, obstacles) {
        val style = readyStyle ?: return@LaunchedEffect
        val loaded = map ?: return@LaunchedEffect
        snapshotFlow { obstacles?.on(Offset.Zero) }.drop(1).collectLatest {
            delay(OBSTACLE_REST_MS)
            refit(style, loaded)
        }
    }
    // The position moves: the names and pills keep clear of its halo, though a name changes its side at most once a second, and
    // a stop beside its disc loses its mark. While the camera follows the rider, each fix moves it and its rest fits them already.
    val lastDotFit = remember { longArrayOf(0L) }
    LaunchedEffect(readyStyle, map, ownDot, following) {
        val style = readyStyle ?: return@LaunchedEffect
        val loaded = map ?: return@LaunchedEffect
        if (following) return@LaunchedEffect
        val wait = lastDotFit[0] + DOT_REFIT_MS - SystemClock.uptimeMillis()
        if (wait > 0) delay(wait)
        lastDotFit[0] = SystemClock.uptimeMillis()
        stopsAtZoom(style, loaded, latestColors)
        refit(style, loaded)
    }
    // [frameKey] frames anew when the edges change without the map's size: across, the status bar's height arrives after the
    // first frame, while the map beside the column keeps its size.
    LaunchedEffect(map, state.start, state.destination, legs, mapSize, frameKey, fixedView) {
        val loaded = map ?: return@LaunchedEffect
        if (fixedView != null) {
            if (mapSize.width > 0 && mapSize.height > 0) {
                val bounds = LatLngBounds.fromLatLngs(fixedView.points.map { it.latLng() })
                val side = (FIXED_VIEW_PADDING_DP * density).toInt()
                loaded.moveCamera(
                    CameraUpdateFactory.newLatLngBounds(
                        bounds,
                        side,
                        (fixedView.top * density).toInt(),
                        side,
                        (fixedView.bottom * density).toInt()
                    )
                )
            }
            return@LaunchedEffect
        }
        // While navigating the camera follows the rider or stays where the user moved it; framing a new route would fight both.
        if (navigating || mapSize.width == 0 || mapSize.height == 0) return@LaunchedEffect
        val points = legs.flatMap { it.points }.ifEmpty { listOfNotNull(state.start?.point, state.destination?.point) }
        // Saved with the size, so a recreated map of the same size keeps where the user left it.
        val key = 31 * (31 * points.hashCode() + mapSize.hashCode()) + frameKey
        if (points.isEmpty() || key == framed) return@LaunchedEffect
        // Only the way from the strip back to the large map of bicycle or car fills it; a rotation keeps the user's own view.
        val size = mapSize.hashCode()
        val fromStrip = stripSize != 0 && !latestStrip && size != stripSize && latestState.mode != TravelMode.TRANSIT
        // The map view takes its new size in the layout pass after the one that reported it.
        withFrameNanos { }
        // Marked only once framed: a run cancelled while waiting for the frame (new legs, new size) leaves it to the next run.
        framed = key
        if (latestStrip) {
            stripSize = size
        } else if (fromStrip) {
            stripSize = 0
        }
        // A move still running, e.g. to the place just opened, would end after this check and leave the start off the map.
        loaded.cancelTransitions()
        // A destination without a start yet, now that a hit goes straight to the planning, is shown as the place view showed
        // the hit: on free map, zoomed in to the streets, also from a map of the whole country. A point tapped on the map
        // is in sight already and stays where it is.
        val destination = state.destination
        if (state.start == null && destination != null && legs.isEmpty()) {
            val own = latestState.position?.takeIf { !it.approximate }
            showPlace(
                loaded,
                Size(view.width.toFloat(), view.height.toFloat()),
                density,
                ShownPlace(destination.point, tapped = destination.label == null, own?.point, own?.accuracyMeters),
                latestCover ?: MapCover(230 * density, 310 * density)
            )
        } else {
            // The own position as the start shows its accuracy around it; the circle is framed with it.
            val own = latestState.position?.takeIf { !it.approximate && it.point == state.start?.point }
            val reach = own?.accuracyMeters?.takeIf { it.isFinite() && it > 0f }?.let { circleReach(own.point, it.toDouble()) }.orEmpty()
            // The chosen trip holds the names of where its rides begin and end beside its inset, not only its points.
            val textPx = latestStopText * density
            val ends = if (latestTrip) {
                route.endLabels.map {
                    FramedName(it.at, routeNames.sizeOf(it, textPx), LABEL_OFFSET * textPx, latestNameCover.last)
                }
            } else {
                emptyList()
            }
            val trip = NameFrame(points + reach, ends, pointEdge = FRAME_SYMBOL_DP * density, nameEdge = NAME_EDGE_DP * density)
            if (ends.isNotEmpty() && frameTrip(loaded, Size(view.width.toFloat(), view.height.toFloat()), trip, latestCover, density)) {
                return@LaunchedEffect
            }
            keepVisibleBetweenOverlays(
                loaded,
                view.width.toFloat(),
                view.height.toFloat(),
                density,
                points + reach,
                // The start's name keeps out of the status bar's fade only where the start is the northernmost point.
                latestCover?.takeIf { points.first().latitude < points.maxOf { it.latitude } }?.copy(fade = 0f) ?: latestCover,
                fillWhenSmall = fromStrip || latestTrip
            )
        }
    }
}

private fun MapPoint.latLng() = LatLng(latitude, longitude)

/**
 * What the guidance of a trip keeps in view: on board the vehicle and what [rideFrame] names, on the way to a stop the rider, the
 * walk there and the stop; with the name of the stop acted at next ([StopLabel.next]) whole beside it, never across a walk. Null
 * outside a trip's guidance, where the camera follows the rider as before. [named] places a name as the map sets it.
 */
private fun nextStopFrame(
    route: MapRoute,
    rider: MapPoint?,
    heading: Double?,
    density: Float,
    named: (StopLabel) -> FramedName
): NameFrame? {
    val next = route.labels.firstOrNull { it.next }
    val vehicle = route.vehicle
    val (walks, rides) = route.legs.partition { it.look.walked }
    val points = when {
        vehicle != null -> rideFrame(vehicle)
        rider != null && next != null -> {
            // The walk ahead that leads to the stop, not the one after the rides.
            val toStop = route.legs.firstOrNull {
                it.look == RouteLook.WALK && it.points.isNotEmpty() && metersBetween(it.points.last(), next.at) < WALK_TO_STOP_METERS
            }?.points
            listOf(rider) + toStop.orEmpty()
        }
        else -> return null
    }
    return NameFrame(
        points + listOfNotNull(next?.at) + offerFrame(route, vehicle?.at ?: rider),
        listOfNotNull(next?.let(named)?.copy(from = vehicle?.at)),
        FrameCourse(walks.map { it.points }, rides.map { it.points } + listOfNotNull(vehicle?.ahead)),
        bearing = vehicle?.heading ?: heading ?: 0.0,
        pointEdge = RIDE_EDGE_DP * density,
        nameEdge = NAME_EDGE_DP * density
    )
}

/**
 * While an offer is open, what the frame holds beside the vehicle or the position [from]: the walk to where the offered ride is
 * boarded, that stop, and the start of the offered track, a share of the way there long, so that a piece of it shows in its
 * lighter stroke. None without an offer.
 */
internal fun offerFrame(route: MapRoute, from: MapPoint?): List<MapPoint> {
    val offered = route.legs.firstOrNull { it.look == RouteLook.OFFERED }?.points?.takeIf { it.size >= 2 } ?: return emptyList()
    val boarding = offered.first()
    val walk = route.legs.filter { it.look == RouteLook.WALK && metersBetween(it.points.last(), boarding) < WALK_TO_STOP_METERS }
        .flatMap { it.points }
    val reach = maxOf(OFFER_TRACK_METERS, (from?.let { metersBetween(it, boarding) } ?: 0.0) * OFFER_TRACK_SHARE)
    return walk + offered.within(reach)
}

/** The least of the offered track the frame holds, in metres. */
private const val OFFER_TRACK_METERS = 150.0

/**
 * The share of the way from the vehicle to the offer's stop that the frame holds of the offered track: framed so, that way spans
 * about the free map, and the share shows well over 48 dp of the track.
 */
private const val OFFER_TRACK_SHARE = .3

/**
 * Moves the map's camera, flat and turned the way the rider goes, to hold [frame] inside the free map under [cover] of a map of [size];
 * no closer than street level, and while an offer is open ([offered]) no closer than [OFFER_LEAST_METERS] across the free map's
 * shorter side, so where the offered ride goes shows. False where there is nothing to frame.
 */
private fun MapLibreMap.followFrame(frame: NameFrame, size: Size, cover: MapCover?, density: Float, offered: Boolean): Boolean {
    val left = cover?.left ?: 0f
    val top = cover?.top ?: 0f
    val right = cover?.right ?: 0f
    val bottom = cover?.bottom ?: 0f
    val free = Size(size.width - left - right, size.height - top - bottom)
    val latitude = frame.points.firstOrNull()?.latitude ?: 0.0
    val most = if (offered) zoomShowing(OFFER_LEAST_METERS, free.minDimension, latitude, density) else FRAME_MAX_ZOOM
    val fit = frameName(frame.onFree(free, density), free, density, minOf(most, FRAME_MAX_ZOOM)) ?: return false
    val camera = CameraPosition.Builder().target(fit.target.latLng()).zoom(fit.zoom).tilt(0.0).bearing(frame.bearing)
        .padding(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble()).build()
    animateCamera(CameraUpdateFactory.newCameraPosition(camera), RIDE_MOVE_MS)
    return true
}

/** The zoom at which [meters] at [latitude] take [pixels] on the screen. */
internal fun zoomShowing(meters: Double, pixels: Float, latitude: Double, density: Float): Double =
    log2(pixels / (meters * pixelsPerMeter(0.0, latitude, density)))

/** While an offer is open, the frame shows at least this much across the free map's shorter side, in metres. */
internal const val OFFER_LEAST_METERS = 300.0

/** A pill only where this much of its leg besides it is on the map, and this far past the stop where its ride is boarded, in dp. */
private const val PILL_LEAST_DP = 24f

/** Between the boxes of two pills, in dp, as at a fork where an offered ride leaves the stop of a cancelled one. */
private const val PILL_APART_DP = 24f

/** The room a pill keeps from the dots of a walk, in dp. */
private const val PILL_WALK_DP = 8f

/** The room a pill keeps to every edge of the free map, in dp; the status bar's strip counts as covered. */
private const val PILL_EDGE_DP = 8f

/** How far a cancelled ride's pill keeps from a ride over its track, and every pill from the position's halo and the start, in dp. */
private const val PILL_CLEAR_DP = 16f

/** The radius of the halo around the own position, in dp. */

/** How far the route's names and pills keep from the position's halo and the controls over the map, in dp. */
private const val OBSTACLE_CLEAR_DP = 8f

/** How far apart the list's map keeps the stops it names, and from the start and the position, in dp. */
private const val LIST_NAME_APART_DP = 24f

/** A stop closer than this to the start, in dp, has no dot of its own on the list's map. */
private const val AT_START_DP = 8f

/** A stop whose dot lies closer than this to the position's disc, in dp, has no mark of its own on a map of the whole trip. */
private const val AT_POSITION_DP = 12f

/** The radius of the position's dot as the `rider` layer draws it, and the rim around it, in dp. */
private const val POSITION_DOT_DP = 9f
private const val POSITION_RIM_DP = 3f

/** A name moves aside for the moving position at most this often. */
private const val DOT_REFIT_MS = 1_000L
private const val OBSTACLE_REST_MS = 150L

/**
 * Moves the camera to hold the chosen trip's [frame] in the free map under [cover] of a map of [size], below the card the cover
 * holds at its top, no closer than street level. False where it cannot be worked out or not every name fits.
 */
private fun frameTrip(map: MapLibreMap, size: Size, frame: NameFrame, cover: MapCover?, density: Float): Boolean {
    val left = cover?.left ?: 0f
    val top = maxOf(cover?.top ?: 0f, cover?.held ?: 0f)
    val right = cover?.right ?: 0f
    val bottom = cover?.bottom ?: 0f
    val turned = NameFrame(frame.points, frame.names, frame.course, map.cameraPosition.bearing, frame.pointEdge, frame.nameEdge)
    // Where a name fits nowhere, this frame would hold the points alone: the usual framing keeps the names whole or leaves them out.
    val fit = frameName(turned, Size(size.width - left - right, size.height - top - bottom), density, FRAME_MAX_ZOOM)
        ?.takeIf { it.sides.size == frame.names.size } ?: return false
    val camera = CameraPosition.Builder().target(fit.target.latLng()).zoom(fit.zoom).bearing(turned.bearing).tilt(0.0)
        .padding(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble()).build()
    map.animateCamera(CameraUpdateFactory.newCameraPosition(camera), CAMERA_MOVE_MS)
    return true
}

/** On board and on the way to a stop, the least room between the vehicle or the rider and the edges of the free map. */
private const val RIDE_EDGE_DP = 48f

/** The least room between the next stop's name and the edges of the free map. */
private const val NAME_EDGE_DP = 16f

/** How close to the stop a walk must end to be the way there. */
private const val WALK_TO_STOP_METERS = 200.0

/** As long as the camera takes to follow the rider; long enough that a change of zoom eases in rather than jumps. */
private const val RIDE_MOVE_MS = 900

/** The least room between the next turn and the free map's side and lower edges. */
private const val TURN_EDGE_DP = 24f

/**
 * Where the following camera puts the rider between the overlays: the middle of the padded view, which starts this share of the
 * free map below its top edge, so the rider sits at about 72 % of the free height.
 */
private const val RIDER_LOW = .45

/** The property of the rider's feature that holds the direction of travel in degrees from north, when there is one. */
internal const val HEADING = "heading"

/** The northern, eastern, southern and western points of a circle of [meters] around [center]. */
internal fun circleReach(center: MapPoint, meters: Double): List<MapPoint> {
    val north = meters / METERS_PER_DEGREE_LATITUDE
    val east = meters / metersPerDegreeLongitude(center.latitude)
    return listOf(
        MapPoint(center.latitude + north, center.longitude),
        MapPoint(center.latitude, center.longitude + east),
        MapPoint(center.latitude - north, center.longitude),
        MapPoint(center.latitude, center.longitude - east)
    )
}

private const val ACCURACY_RING_STEPS = 48

private fun accuracyCircle(center: MapPoint, meters: Double): Polygon {
    val north = meters / METERS_PER_DEGREE_LATITUDE
    val east = meters / metersPerDegreeLongitude(center.latitude)
    val ring = (0..ACCURACY_RING_STEPS).map { step ->
        val angle = 2 * Math.PI * step / ACCURACY_RING_STEPS
        Point.fromLngLat(center.longitude + east * sin(angle), center.latitude + north * cos(angle))
    }
    return Polygon.fromLngLats(listOf(ring))
}

/** A map view's size in pixels and its screen density. */
private class MapSize(val width: Float, val height: Float, val density: Float)

/**
 * The camera that shows [point] in the middle of the free map at the zoom [zoomFor] picks; [zoomFor] is handed the zoom at which
 * five minutes on foot around it fit there whole, or null where that cannot be worked out.
 */
private fun aroundPoint(
    map: MapLibreMap,
    size: MapSize,
    point: MapPoint,
    cover: MapCover?,
    zoomFor: (fit: Double?) -> Double
): CameraUpdate {
    val now = map.cameraPosition.zoom
    // Worked out instead of read from the projection, which a map just recreated does not have the right size for yet.
    val perMeter = pixelsPerMeter(now, point.latitude, size.density)
    if (size.width <= 0f || size.height <= 0f || perMeter <= 0.0) return CameraUpdateFactory.newLatLngZoom(point.latLng(), zoomFor(null))
    val top = cover?.top ?: 0f
    val bottom = size.height - (cover?.bottom ?: 0f)
    val right = size.width - (cover?.right ?: 0f)
    val zoom = zoomFor(walkZoom(now, perMeter, right, bottom - top, WALK_MARGIN_DP * size.density))
    // The camera looks at the middle of the view: it is moved by as much as the middle of the free map lies beside it.
    val scale = perMeter * 2.0.pow(zoom - now)
    val dx = right / 2 - size.width / 2
    val dy = (top + bottom) / 2 - size.height / 2
    val target = LatLng(
        point.latitude + dy / scale / METERS_PER_DEGREE_LATITUDE,
        point.longitude - dx / scale / metersPerDegreeLongitude(point.latitude)
    )
    return CameraUpdateFactory.newLatLngZoom(target, zoom)
}

/**
 * The zoom of a view on the own position with five minutes on foot around it: where they fit with room to spare, at most
 * [most]; never below zoom 14, where the map would lose its street names, places and stops: there they are cut off.
 */
internal fun walkStartZoom(fit: Double?, most: Double): Double = fit?.coerceIn(minOf(WALK_LEAST_ZOOM, most), most) ?: most

/**
 * The zoom at which a circle of five minutes on foot fits whole into a free map of [freeWidth] × [freeHeight] pixels, measured
 * at its shorter side with [margin] to spare. [pixelsPerMeter] holds at [zoom]; null where there is no room or nothing is measured.
 */
internal fun walkZoom(zoom: Double, pixelsPerMeter: Double, freeWidth: Float, freeHeight: Float, margin: Float): Double? {
    val radius = minOf(freeWidth, freeHeight) / 2 - margin
    if (radius <= 0f || pixelsPerMeter <= 0.0) return null
    return zoom + log2(radius / (pixelsPerMeter * WALK_METERS))
}

/** How many screen pixels a metre takes at [zoom] and [latitude]: MapLibre's tiles are 512 dp at zoom 0, around the equator. */
internal fun pixelsPerMeter(zoom: Double, latitude: Double, density: Float): Double =
    density * WORLD_DP_AT_ZOOM_0 * 2.0.pow(zoom) / (EARTH_CIRCUMFERENCE_METERS * cos(Math.toRadians(latitude)))

private const val WORLD_DP_AT_ZOOM_0 = 512.0
private const val EARTH_CIRCUMFERENCE_METERS = 40_075_016.686

/** Room between five minutes on foot around the position and the edge of the free map. */
private const val WALK_MARGIN_DP = 16f

/** Below this the map has only the tiles of zoom 13: hardly a street name, no places and no stops. */
private const val WALK_LEAST_ZOOM = 14.0

/** The own position is shown at street level, unless five minutes on foot around it need the map to zoom out. */
private const val POSITION_WALK_ZOOM = 15.0

private fun keepVisibleBetweenOverlays(
    map: MapLibreMap,
    width: Float,
    height: Float,
    density: Float,
    points: List<MapPoint>,
    cover: MapCover?,
    fillWhenSmall: Boolean = false
) {
    if (width <= 0f || height <= 0f) return
    val side = FRAME_SIDE_DP * density
    // The bounds hold the points' centres; the symbols and a small gap must fit as well: the own position as the start is the widest,
    // with its halo of 20 dp.
    val symbol = FRAME_SYMBOL_DP * density
    val top = frameTop(cover, symbol, height, density)
    val bottom = minOf((cover?.bottom ?: (UNMEASURED_BOTTOM_DP * density)) + symbol, height * FRAME_BOTTOM_MAX_SHARE)
    val right = side + (cover?.right ?: 0f)
    // A card beside the route brings its own gap.
    val left = cover?.left?.takeIf { it > 0f } ?: side
    val screen = points.map { map.projection.toScreenLocation(it.latLng()).let { at -> at.x to at.y } }
    val zoom = map.cameraPosition.zoom
    // Back from the strip to the large map a route filling the strip looks lost, so it is framed anew below half the free map.
    val share = if (fillWhenSmall) FRAME_FILL_SHARE else FRAME_MIN_SHARE
    if (!needsFraming(screen, left, top, width - right, height - bottom, zoomedIn = zoom >= FRAME_MAX_ZOOM, minShare = share)) return
    if (points.toSet().size == 1) {
        map.animateCamera(CameraUpdateFactory.newLatLng(points[0].latLng()), CAMERA_MOVE_MS)
        return
    }
    val padding = intArrayOf(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
    // The same camera CameraUpdateFactory.newLatLngBounds would move to.
    val fit = map.getCameraForLatLngBounds(LatLngBounds.fromLatLngs(points.map { it.latLng() }), padding) ?: return
    // A short walk would fill the screen at house level; the camera stops at street level, or where the user already is.
    val limit = maxOf(zoom, FRAME_MAX_ZOOM)
    val update = CameraUpdateFactory.newCameraPosition(if (fit.zoom > limit) CameraPosition.Builder(fit).zoom(limit).build() else fit)
    map.animateCamera(update, CAMERA_MOVE_MS)
}

/**
 * The room framing keeps at the top of a map [height] pixels high: [cover]'s top or a guess before it is measured, with the
 * [symbol]'s room and the cover's fade; never more than a share of the map, never less than the cover holds.
 */
internal fun frameTop(cover: MapCover?, symbol: Float, height: Float, density: Float): Float {
    val top = (cover?.top ?: (UNMEASURED_TOP_DP * density)) + symbol + (cover?.fade ?: 0f)
    return maxOf(minOf(top, height * FRAME_TOP_MAX_SHARE), cover?.held ?: 0f)
}

/**
 * Whether points at these [screen] positions need the camera: one lies outside the free map between [left], [top], [right]
 * and [bottom], or several are squeezed into less than a quarter of it both ways, as on a map still showing the whole
 * country after a fresh start. A map already [zoomedIn] to street level is not zoomed further for a short route,
 * and a route that already fills a good part of the free map stays where it is, so switching between connections does not jerk.
 */
internal fun needsFraming(
    screen: List<Pair<Float, Float>>,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    zoomedIn: Boolean,
    minShare: Float = FRAME_MIN_SHARE
): Boolean {
    if (screen.isEmpty()) return false
    if (screen.any { (x, y) -> x !in left..right || y !in top..bottom }) return true
    if (zoomedIn) return false
    val width = screen.maxOf { it.first } - screen.minOf { it.first }
    val height = screen.maxOf { it.second } - screen.minOf { it.second }
    // A single point (both spans 0) has no size to show larger; it only has to be on free map.
    if (width == 0f && height == 0f) return false
    return width < (right - left) * minShare && height < (bottom - top) * minShare
}

/** Room around a framed point: the own position's halo (20 dp) and a gap, so start and destination lie whole on free map. */
internal const val FRAME_SYMBOL_DP = 24f

/** Below this share of the free map in both directions a route is too small to read, and the map zooms in to it. */
private const val FRAME_MIN_SHARE = .25f

/** Back from the strip above the connections, a route spanning less than half the free map both ways is framed anew. */
private const val FRAME_FILL_SHARE = .5f

/** Framing a route never zooms in beyond street level. */
private const val FRAME_MAX_ZOOM = 17.0

/** The gap framed points keep from the map's sides. */
private const val FRAME_SIDE_DP = 32f

/** Before the overlays are measured, room for the usual search bar above and panel below. */
private const val UNMEASURED_TOP_DP = 230f
private const val UNMEASURED_BOTTOM_DP = 310f

/** Capped so that a tall overlay, e.g. with large system fonts, still leaves a fifth of the map for the route. */
private const val FRAME_TOP_MAX_SHARE = .35f
private const val FRAME_BOTTOM_MAX_SHARE = .45f
private const val CAMERA_MOVE_MS = 600

/** Room below a place on the free map, as for a place symbol drawn around it. */
private const val PLACE_SYMBOL_DP = 20f

/** About a finger's width around a tap. */
private const val TAP_REACH_DP = 16f

/**
 * A place to show on the map: its [point], whether it was [tapped] as a symbol, and the [own] position to keep whole or off, with
 * the radius of its accuracy circle, [accuracy] metres.
 */
private class ShownPlace(val point: MapPoint, val tapped: Boolean, val own: MapPoint?, val accuracy: Float?) {
    /** The radius of the accuracy circle at [zoom], in pixels; none without a known accuracy. */
    fun circle(zoom: Double, density: Float): Float = own?.let { own ->
        accuracy?.takeIf { it.isFinite() && it > 0f }?.let { (it * pixelsPerMeter(zoom, own.latitude, density)).toFloat() }
    } ?: 0f
}

/**
 * Where a place opened on the map may stand, in pixels from the map's edges: clear of the place card above ([top]), of the
 * controls below ([bottom]) and of the sides, with the pin above the place and room for its symbol.
 */
private class PlaceRoom(view: Size, private val density: Float, cover: MapCover) {
    val side = FRAME_SIDE_DP * density
    val symbol = PLACE_SYMBOL_DP * density
    val bottom = minOf(cover.bottom + symbol, view.height * FRAME_BOTTOM_MAX_SHARE)

    // The pin stands above its place. A tall place card (large system fonts) still leaves a strip of map for the place above the
    // controls below.
    val top = minOf(cover.top + PIN_BOX_HEIGHT_DP * density, view.height - bottom - symbol - PIN_BOX_HEIGHT_DP * density)
        .coerceAtLeast(0f)
    val right = side + cover.right
    val area = Rect(side, top, view.width - right, view.height - bottom)

    /** The free map the own position's disc is kept whole on or off. */
    private val free = Rect(cover.left, cover.top, view.width - cover.right, view.height - cover.bottom)

    /**
     * How far the map shifts so the [own] position, now at [ownNow] with the place at [placeNow], is whole or off once the place
     * stands at [placeAt] and the map is [scale] times as large, its disc with an accuracy [circle] of that many pixels then. The
     * place stays in [area], where its pin stands whole.
     */
    fun shift(ownNow: PointF?, placeNow: Offset, placeAt: Offset, scale: Float, circle: Float): Offset = ownNow?.let {
        positionOffset(placeAt + (Offset(it.x, it.y) - placeNow) * scale, placeAt, free, area, DiscRoom.of(density, circle))
    } ?: Offset.Zero
}

/**
 * Moves the map so the place lies on free map between [cover]'s top (the place card) and bottom, zoomed in to street level;
 * a place already there stays where it is if it was tapped as a symbol, or the map is close enough to show place symbols.
 * On a map zoomed out further, e.g. to the whole country after a fresh start, nearly every search hit lies "there" as a dot.
 * The own position's disc is then whole on the free map or wholly off it: where a frame would cut it at an edge, the map
 * shifts a little, never zooms, with the place kept in view.
 */
private fun showPlace(map: MapLibreMap, view: Size, density: Float, place: ShownPlace, cover: MapCover) {
    if (view.width <= 0f || view.height <= 0f) return
    val room = PlaceRoom(view, density, cover)
    val now = map.cameraPosition
    val screen = map.projection.toScreenLocation(place.point.latLng()).let { Offset(it.x, it.y) }
    val stays = (place.tapped || now.zoom >= PLACE_SYMBOL_ZOOM) && room.area.contains(screen)
    val zoom = if (stays) now.zoom else maxOf(now.zoom, PLACE_ZOOM)
    // Where the place and the position will lie: the place where it is, or in the middle of the frame.
    val scale = 2.0.pow(zoom - now.zoom).toFloat()
    val placeAt = if (stays) screen else room.area.center
    val shift = room.shift(
        place.own?.let { map.projection.toScreenLocation(it.latLng()) },
        screen,
        placeAt,
        scale,
        place.circle(zoom, density)
    )
    if (stays && shift == Offset.Zero) return
    // The camera's target is shown where it is now, less the shift, at the zoom it is now.
    val from = if (stays) map.projection.toScreenLocation(now.target ?: place.point.latLng()) else PointF(screen.x, screen.y)
    val target = map.projection.fromScreenLocation(PointF(from.x - shift.x / scale, from.y - shift.y / scale))
    val builder = CameraPosition.Builder(now).target(target).zoom(zoom)
    if (!stays) builder.padding(room.side.toDouble(), room.top.toDouble(), room.right.toDouble(), room.bottom.toDouble())
    map.animateCamera(CameraUpdateFactory.newCameraPosition(builder.build()), CAMERA_MOVE_MS)
}

/** Close enough to see the streets around a place opened from the search. */
private const val PLACE_ZOOM = 15.0

/** From here on the map shows the major place symbols (`poi-major` in [WORLD_LAYERS]), so a place on screen can be seen as one. */
private const val PLACE_SYMBOL_ZOOM = 13.0

private fun updatePlace(style: Style, view: PlaceView?) {
    style.getSourceAs<GeoJsonSource>("place")?.setGeoJson(
        FeatureCollection.fromFeatures(
            listOfNotNull(view).map {
                Feature.fromGeometry(
                    Point.fromLngLat(it.place.point.longitude, it.place.point.latitude)
                ).also { feature -> feature.addBooleanProperty("stop", it.isStop) }
            }.toTypedArray()
        )
    )
}

/** A stop tapped on the map, which the place view shows with its departures. */
private val PlaceView.isStop get() = board != null

/** The start as the map draws it: not while a guidance runs. */
private val PlannerState.drawnStart get() = start?.takeIf { navigation == null }

/**
 * Where the own position's disc with its halo stands, as the map draws it: the precise fix, or while navigating the rider; none
 * for an approximate fix, which is only an area, nor on board, where the vehicle stands instead.
 */
private fun PlannerState.ownDot(aboard: Boolean): MapPoint? {
    val nav = navigation
    val position = if (nav != null) nav.roughFix else position
    return when {
        position != null -> position.takeUnless { it.approximate }?.point
        aboard -> null
        else -> nav?.shownPosition
    }
}

/**
 * Sets the route and its ends. While a guidance runs the start is not drawn: next to the position it would be a second mark for
 * "here", and the walked dots in grey show where one came from.
 */
private fun updateMap(style: Style, state: PlannerState, route: MapRoute, colors: Palette) {
    updateRoute(style, route, colors)
    val start = state.drawnStart
    // A trip that ends with a ride ends at the stop it is left at: the destination's dot stands there, at the end of the track.
    val end = route.destinationMark(state.destination?.point)
    val points = listOfNotNull(start?.let { PointKind.START to it.point }, end?.let { PointKind.DESTINATION to it })
    style.getSourceAs<GeoJsonSource>("points")?.setGeoJson(
        FeatureCollection.fromFeatures(
            points.map { (kind, point) ->
                Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).also { it.addStringProperty("kind", kind.key) }
            }.toTypedArray()
        )
    )
}

/**
 * The connection's stops at [zoom]: the dots where rides are boarded and left, and the transfers whose two stops read as one place
 * as capsules; a transfer farther apart is the two stops' own dots. The dots at the points [left] are left out, and the capsules
 * with both ends there.
 */
private fun updateStops(style: Style, stops: List<MapStop>, colors: Palette, zoom: Double, left: Set<MapPoint> = emptySet()) {
    // Each stop carries its number, so that a stop cut in pieces by the tiles is still one stop.
    style.getSourceAs<GeoJsonSource>(RIDE_STOPS)?.setGeoJson(
        FeatureCollection.fromFeatures(
            dotStops(stops, zoom).filter { it.point !in left }.mapIndexed { n, stop ->
                Feature.fromGeometry(Point.fromLngLat(stop.point.longitude, stop.point.latitude)).also { feature ->
                    feature.addNumberProperty("n", n)
                    feature.addBooleanProperty("passed", stop.passed)
                    // A line colour that would vanish on the white dot's ring is drawn in ink instead.
                    val ring = when {
                        stop.ridden -> colors.ridden.toArgb()
                        stop.line!!.edged(colors.dark) -> colors.text.toArgb()
                        else -> stop.line.background
                    }
                    feature.addStringProperty("color", ring.cssHex())
                }
            }.toTypedArray()
        )
    )
    style.getSourceAs<GeoJsonSource>(TRANSFERS)?.setGeoJson(
        FeatureCollection.fromFeatures(
            capsuleStops(stops, zoom).filter { it.point !in left || it.transfer!!.point !in left }.mapIndexed { n, stop ->
                val to = stop.transfer!!.point
                val from = Point.fromLngLat(stop.point.longitude, stop.point.latitude)
                // A line of no length draws nothing; the same stop, or one too close to keep its line, is a ring instead.
                (
                    if (metersBetween(stop.point, to) < 1.0 || capsuleAsRing(stop, zoom)) {
                        Feature.fromGeometry(from)
                    } else {
                        Feature.fromGeometry(LineString.fromLngLats(listOf(from, Point.fromLngLat(to.longitude, to.latitude))))
                    }
                    ).also { it.addNumberProperty("n", n) }
            }.toTypedArray()
        )
    )
}

/** The stops' H and dot in the sign's colours, or [quiet] in the ridden grey while a guidance runs. */
private fun setStopImages(style: Style, densityDpi: Int, colors: Palette, quiet: Boolean) {
    val ridden = colors.ridden.toArgb()
    // Quiet, the H is drawn in the map's ground on a grey disc, the dot grey all over: the route is the only colour then.
    val (sign, dot) = if (quiet) StopInk(ridden, colors.surface.toArgb()) to StopInk(ridden, ridden) else SIGN_INK to SIGN_INK
    style.addImage(STOP_IMAGE, stopSymbol(densityDpi, dark = colors.dark, ink = sign))
    style.addImage(STOP_DOT, stopDot(densityDpi, dot))
}

/** What a point in the `points` source stands for; the map draws each kind like its search field. */
internal enum class PointKind(val key: String) { START("start"), DESTINATION("destination") }

/** The place symbol layers of [WORLD_LAYERS], stops first, as they lie above the other places. */
private val PLACE_LAYERS = arrayOf("stops-near", "stops", "stops-dot", "poi-major", "poi", "poi-shop", "poi-other")

private const val RIDE_STOPS = "ride-stops"

private const val TRANSFERS = "transfers"

/** About five minutes on foot. */
internal const val WALK_METERS = 400.0

/** How far the user walks before the stops in walking distance are measured anew. */
private const val WALK_STEP_METERS = 50.0

/** The size of the stops' names at the device's normal font size, as in [STOPS_NEAR_LAYER]. */
private const val STOP_TEXT_SP = 12f

/** The size of the stops' names at the device's [fontScale]: they grow with it up to 1.3. */
internal fun stopTextSize(fontScale: Float) = STOP_TEXT_SP * fontScale.coerceIn(1f, STOP_TEXT_MAX_SCALE)

private const val STOP_TEXT_MAX_SCALE = 1.3f

/** From this zoom on the tiles hold every stop. */
private const val STOP_ZOOM = 14.0
private const val START_STOP_DOT_MAX_ZOOM = 16f
private const val MAP_MAX_ZOOM = 24f

/** The size of the stops' names, and where a stop is selected in the place view, whose H then stands in the pin. */
internal data class StopLook(val nameSize: Float = STOP_TEXT_SP, val selected: MapPoint? = null)

/** Marks the stop the place view shows. */
private const val SELECTED = "selected"

/** How far a stop's name stands from its point, in its text size: beside the H as in the style, or beside the wider pin. */
private const val BESIDE_H_EM = 1.1f
private const val BESIDE_PIN_EM = 1.8f

/** The stop masts in the tiles loaded last, and the free part of the map they were read for. */
internal data class StopsRead(val masts: List<StopMast>, val area: MapArea?)

/**
 * The stops on the map. On the start map with a precise position: the stops within five minutes on foot of
 * [center] as H with their name, the others as dots and, from zoom 16, as H. On the start map without one: dots,
 * and H from zoom 16. The H stand for all masts of a stop ([groupStops]) as [read] in the tiles, so dots are left
 * out where H are drawn. Once a destination is chosen the stops step back to dots, so the route is the only thing
 * in colour.
 */
internal fun showStops(style: Style, center: MapPoint?, startMap: Boolean, read: StopsRead, look: StopLook = StopLook()) {
    val walkCenter = center?.takeIf { startMap }
    val stops = groupStops(read.masts, walkCenter, area = read.area)
    val selected = selectedStop(stops, look.selected)
    style.getSourceAs<GeoJsonSource>(STOPS_SOURCE)?.setGeoJson(
        FeatureCollection.fromFeatures(
            stops.map { stop ->
                Feature.fromGeometry(Point.fromLngLat(stop.point.longitude, stop.point.latitude)).also { feature ->
                    stop.name?.let { feature.addStringProperty("name", it) }
                    stop.label?.let { feature.addStringProperty("name:de", it) }
                    feature.addBooleanProperty("near", stop.near)
                    feature.addBooleanProperty(SELECTED, stop === selected)
                }
            }.toTypedArray()
        )
    )
    // The selected stop's H stands in the place pin's head; on the map only its name stays, beside the pin, which is wider than the H.
    val sign = iconImage(Expression.switchCase(Expression.get(SELECTED), Expression.literal(""), Expression.literal(STOP_IMAGE)))
    val beside = textRadialOffset(
        Expression.switchCase(Expression.get(SELECTED), Expression.literal(BESIDE_PIN_EM), Expression.literal(BESIDE_H_EM))
    )
    style.getLayer("stops-near")?.setProperties(
        visibility(if (walkCenter != null) Property.VISIBLE else Property.NONE),
        textSize(look.nameSize),
        sign,
        beside
    )
    style.getLayer("stops")?.setProperties(
        visibility(if (startMap) Property.VISIBLE else Property.NONE),
        textSize(look.nameSize),
        sign,
        beside
    )
    // Dots only where no H stands: beyond walking distance, and on the start map below zoom 16.
    style.getLayer("stops-dot")?.maxZoom = if (startMap) START_STOP_DOT_MAX_ZOOM else MAP_MAX_ZOOM
}

/**
 * The part of the map not covered by the search card above and the sheet below, where a stop's H or dot can be seen; with the
 * map turned, the whole view.
 */
private fun freeArea(map: MapLibreMap, width: Float, height: Float, cover: MapCover?): MapArea {
    val turned = map.cameraPosition.bearing != 0.0 || map.cameraPosition.tilt != 0.0
    if (cover == null || turned || width <= 0f || cover.top + cover.bottom >= height) {
        return map.projection.visibleRegion.latLngBounds.let {
            MapArea(
                it.latitudeSouth,
                it.longitudeWest,
                it.latitudeNorth,
                it.longitudeEast
            )
        }
    }
    val northWest = map.projection.fromScreenLocation(PointF(0f, cover.top))
    val southEast = map.projection.fromScreenLocation(PointF(width, height - cover.bottom))
    return MapArea(southEast.latitude, northWest.longitude, northWest.latitude, southEast.longitude)
}

/** The stop features of the world tiles loaded now (in tests the world source is plain GeoJSON). */
private fun stopMasts(style: Style): List<StopMast> {
    val filter = Expression.raw(STOP_FILTER)
    val features = when (val source = style.getSource("world")) {
        is VectorSource -> source.querySourceFeatures(arrayOf("poi"), filter)
        is GeoJsonSource -> source.querySourceFeatures(filter)
        else -> emptyList()
    }
    fun Feature.text(key: String) = runCatching { getStringProperty(key) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    return features.mapNotNull { feature ->
        val point = feature.geometry() as? Point ?: return@mapNotNull null
        StopMast(feature.text("name"), feature.text("name:de") ?: feature.text("name:latin"), MapPoint(point.latitude(), point.longitude()))
    }.sortedWith(compareBy<StopMast>({ it.label ?: "" }, { it.point.latitude }, { it.point.longitude })).distinct()
}

/** A place symbol under the finger: its OSM name, its position, and whether it is a stop. */
private class TappedPlace(val name: String, val point: MapPoint, val stop: Boolean)

/**
 * The name and position of a place symbol within a finger's width of [tap], or null. The OSM name goes to the search, which
 * knows the place by it; a symbol without one is ignored, as the map shows no label for it either.
 */
private fun tappedPlace(map: MapLibreMap, tap: LatLng, density: Float): TappedPlace? {
    val screen = map.projection.toScreenLocation(tap)
    val reach = TAP_REACH_DP * density
    val area = RectF(screen.x - reach, screen.y - reach, screen.x + reach, screen.y + reach)
    // Stops first, as they lie above the other places; asked apart, so a hit there is known to be a stop.
    val (stops, places) = PLACE_LAYERS.partition { it in STOP_LAYERS }
    return listOf(stops to true, places to false).firstNotNullOfOrNull { (ids, stop) ->
        val layers = ids.filter { map.style?.getLayer(it) != null }.takeIf { it.isNotEmpty() } ?: return@firstNotNullOfOrNull null
        layers.flatMap { map.queryRenderedFeatures(area, it) }.firstNotNullOfOrNull { feature ->
            val name = listOf("name", "name:de", "name:latin").firstNotNullOfOrNull { key ->
                runCatching { feature.getStringProperty(key) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            } ?: return@firstNotNullOfOrNull null
            val position = (feature.geometry() as? Point)?.let { MapPoint(it.latitude(), it.longitude()) }
                ?: MapPoint(tap.latitude, tap.longitude)
            TappedPlace(name, position, stop)
        }
    }
}
