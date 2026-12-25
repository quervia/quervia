package de.quervia.app.map

import android.graphics.PointF
import android.graphics.RectF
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.quervia.app.data.MAX_LATITUDE
import de.quervia.app.data.MAX_LONGITUDE
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.MapStop
import de.quervia.app.planner.PlaceView
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.StopLabel
import de.quervia.app.transit.cssHex
import de.quervia.app.ui.Palette
import de.quervia.app.ui.Quervia
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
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
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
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
    val latestCover by rememberUpdatedState(cover)
    val navigating = state.navigation != null
    val mapReady = LocalMapReady.current
    val fixedView = LocalFixedView.current
    // Looked up from the screen's hoisted state so a rotation across upright/landscape layouts keeps the camera.
    val saved = LocalMapStates.current[saveKey] ?: rememberSaveable(saver = RouteMapState.saver) { RouteMapState() }
    val density = LocalDensity.current.density
    val colors = Quervia.colors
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
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    val startCamera = remember { mutableStateOf<CameraPosition?>(null) }
    val readyStyle = remember { mutableStateOf<Style?>(null) }
    // Where the route's stop names may stand: the free map under the cover, unless the caller names its own room for them.
    val nameCover = LocalNameCover.current ?: NameCover(cover)
    // Only the stops' names grow with the device's font size, up to 1.3 like the rest of the map's text would crowd it.
    val stopText = stopTextSize(LocalDensity.current.fontScale)
    val shownNames = LocalShownNames.current
    val routeNames = remember(shownNames, density) { RouteNames(shownNames, density) }
    // The controls laid over this map, and where the map lies in the window, which their boxes are measured in. A fixed map in a
    // card has none over it.
    val obstacles = LocalMapObstacles.current.takeIf { fixedView == null }
    val overlayInputs = rememberUpdatedState(OverlayInputs(state, colors, nameCover, stopText, trip, fixedView != null))
    val sync = remember(context, view, density, routeNames, obstacles) {
        MapOverlaySync(context, view, density, routeNames, obstacles, overlayInputs)
    }
    val latestSync = rememberUpdatedState(sync)
    val callbacks = rememberUpdatedState(
        MapGestureCallbacks(onPoint, onPlace, LocalStopTap.current, onCenter, { if (navigating) onGesture() }, onTouched)
    )
    MapLifecycleEffect(view, owner) { map?.let { saveCamera(it, view, saved) } }
    AndroidView(
        factory = {
            view.apply {
                getMapAsync { loaded ->
                    attachMap(loaded, view, saved, startCamera, density, fixedView != null, latestSync, readyStyle, callbacks)
                    map = loaded
                    mapReady(loaded)
                }
            }
        },
        modifier = modifier.onSizeChanged {
            mapSize = it
        }.onGloballyPositioned {
            sync.mapOrigin = it.positionInWindow()
        }.semantics { contentDescription = if (readyStyle.value != null) "Karte bereit" else "Karte lädt" }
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
    LaunchedEffect(readyStyle.value, walkCenter, startMap, masts, stopLook) {
        readyStyle.value?.let { showStops(it, walkCenter, startMap, masts, stopLook) }
    }
    DisposableEffect(view, map) {
        val loaded = map
        val listener = MapView.OnDidBecomeIdleListener {
            val style = loaded?.style?.takeIf { it.isFullyLoaded && loaded.cameraPosition.zoom >= STOP_ZOOM }
            if (style != null) {
                masts = StopsRead(stopMasts(style), freeArea(loaded, view.width.toFloat(), view.height.toFloat(), latestCover))
            }
        }
        if (loaded != null) view.addOnDidBecomeIdleListener(listener)
        onDispose { view.removeOnDidBecomeIdleListener(listener) }
    }
    LaunchedEffect(map, themedStyle) {
        readyStyle.value = null
        val densityDpi = resources.displayMetrics.densityDpi
        val builder = buildMapStyle(themedStyle, colors, densityDpi)
        map?.setStyle(builder) { style ->
            installMapLayers(style, MapStyleSetup(colors, densityDpi, stopText, latestState.navigation != null, fixedView != null))
            val current = latestState
            sync.syncRoute(style, map, current, current.mapRoute, colors)
            updatePlace(style, current.placeView)
            showStops(style, latestWalkCenter, latestStartMap, latestMasts, latestStopLook)
            readyStyle.value = style
        }
    }
    // Made once per composition: the route, its pills, labels and vehicle all come from it.
    val route = state.mapRoute
    MapOverlayEffects(readyStyle, map, state, route, colors, sync, nameCover, stopText, obstacles, navigating && follow)
    MapCameraEffects(
        view, map, state, route, saved, startCamera, cover, placeCover, nameCover, stopText, density, mapSize,
        follow, strip, trip, frameKey, fixedView, routeNames, onRecentered, onTouched
    )
}

private class MapGestureCallbacks(
    val onPoint: (MapPoint) -> Unit,
    val onPlace: ((String, MapPoint) -> Unit)?,
    val onStop: ((String, MapPoint) -> Unit)?,
    val onCenter: (MapPoint) -> Unit,
    val onGesture: () -> Unit,
    val onTouched: () -> Unit
)

private fun saveCamera(loaded: MapLibreMap, view: MapView, saved: RouteMapState) {
    val position = loaded.cameraPosition
    // Framing leaves a padding in the camera, so its target is the middle of the free area, not of the view.
    // The padding is not restored, so the point in the middle of the view is kept: the map looks the same after recreation.
    val padded = position.padding?.any { it != 0.0 } == true && view.width > 0 && view.height > 0
    val rawTarget = if (padded) {
        loaded.projection.fromScreenLocation(PointF(view.width / 2f, view.height / 2f))
    } else {
        position.target ?: return
    }
    val target = rawTarget.toMapPoint() ?: return
    saved.camera.value = doubleArrayOf(target.latitude, target.longitude, position.zoom, position.tilt, position.bearing)
}

@Suppress("LongParameterList") // Internal wiring between RouteMap's AndroidView factory and MapLibre callbacks.
private fun attachMap(
    loaded: MapLibreMap,
    view: MapView,
    saved: RouteMapState,
    startCamera: MutableState<CameraPosition?>,
    density: Float,
    fixedView: Boolean,
    sync: State<MapOverlaySync>,
    readyStyle: State<Style?>,
    callbacks: State<MapGestureCallbacks>
) {
    loaded.uiSettings.isAttributionEnabled = false // Attribution is persistently visible in Compose.
    loaded.uiSettings.isLogoEnabled = false
    // The app's own north needle stands where the map is turned (NorthNeedle).
    loaded.uiSettings.isCompassEnabled = false
    if (fixedView) loaded.uiSettings.setAllGesturesEnabled(false)
    val initial = saved.camera.value
    loaded.cameraPosition = CameraPosition.Builder()
        .target(LatLng(initial[CAM_LAT], initial[CAM_LON]))
        .zoom(initial[CAM_ZOOM])
        .tilt(initial[CAM_TILT])
        .bearing(initial[CAM_BEARING])
        .build()
    startCamera.value = loaded.cameraPosition
    loaded.addOnCameraMoveListener { readyStyle.value?.let { sync.value.carBand.widen(it, loaded) } }
    loaded.addOnCameraIdleListener {
        readyStyle.value?.let {
            sync.value.fitLabels(it, loaded)
            sync.value.stopsAtZoom(it, loaded)
            sync.value.pillsInView(it, loaded)
        }
        saveCamera(loaded, view, saved)
        loaded.cameraPosition.target?.toMapPoint()?.let(callbacks.value.onCenter)
    }
    loaded.addOnMapClickListener { point ->
        val current = callbacks.value
        // A named place symbol under the finger opens the place view; anywhere else the point is taken as before.
        val place = current.onPlace?.let { tappedPlace(loaded, point, density) }
        if (place != null) {
            (current.onStop.takeIf { place.stop } ?: current.onPlace)?.invoke(place.name, place.point)
        } else {
            point.toMapPoint()?.let(current.onPoint)
        }
        true
    }
    attachGestureListeners(loaded, saved, callbacks)
}

private fun attachGestureListeners(loaded: MapLibreMap, saved: RouteMapState, callbacks: State<MapGestureCallbacks>) {
    // Only the user's own finger counts. The gesture listeners are told directly: the camera's "move started" is
    // dropped while a following animation runs, and with a fix every second one nearly always does.
    val gesture = {
        if (!saved.touched.value) {
            saved.touched.value = true
            callbacks.value.onTouched()
        }
        callbacks.value.onGesture()
    }
    // Restored after the app was ended in the background: the user had moved the map before.
    if (saved.touched.value) callbacks.value.onTouched()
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
}

internal class FrameRouteArgs(
    val state: PlannerState,
    val cover: MapCover?,
    val nameCover: NameCover,
    val stopText: Float,
    val trip: Boolean,
    val routeNames: RouteNames
)

@Suppress("LongParameterList") // Internal bridge between FollowCameraEffect and MapLibre camera animation.
internal fun followStreetCamera(
    loaded: MapLibreMap,
    state: PlannerState,
    route: MapRoute,
    viewSize: Size,
    cover: MapCover?,
    density: Float,
    target: MapPoint,
    previousZoom: Double?
): Double {
    val rider = state.navigation?.shownPosition
    val heading = state.navigation?.progress?.bearing
    // The rider sits in the lower third of the map between the step at the top and the bar at the bottom, so more of
    // the road ahead shows; also in landscape, where little map is left between them.
    val top = cover?.top?.toDouble() ?: 0.0
    val bottom = cover?.bottom?.toDouble() ?: 0.0
    val free = maxOf(0.0, viewSize.height - top - bottom)
    val padTop = top + free * RIDER_LOW
    val reach = state.navigation?.let(FollowReach::of)
    val turn = route.turn
    val wanted = if (reach != null && turn != null && rider != null) {
        val middle = (padTop + viewSize.height - bottom) / 2
        val half = viewSize.width / 2f - maxOf(cover?.left ?: 0f, cover?.right ?: 0f)
        val room = FollowView(
            2 * half,
            viewSize.height,
            (middle - top).toFloat(),
            (viewSize.height - bottom - middle).toFloat(),
            TURN_EDGE_DP * density,
            pixelsPerMeter(0.0, rider.latitude, density)
        )
        turnZoom(rider, turn, heading ?: 0.0, room, reach)
    } else {
        FOLLOW_ZOOM
    }
    val zoom = steadyZoom(previousZoom, wanted)
    val camera = CameraPosition.Builder().target(target.latLng())
        .zoom(zoom).tilt(FOLLOW_TILT).bearing(heading ?: 0.0).padding(0.0, padTop, 0.0, bottom).build()
    loaded.followTo(camera, RIDE_MOVE_MS)
    return zoom
}

internal fun applyPlannedRouteFrame(flight: FramingFlight, viewSize: Size, density: Float, plan: RouteFramePlan, args: FrameRouteArgs) {
    // A move still running, e.g. to the place just opened, would end after the checks below and leave the start off the map.
    flight.cancel()
    if (plan.showAsPlace) {
        val destination = args.state.destination ?: return
        val own = args.state.position?.takeIf { !it.approximate }
        showPlace(
            flight,
            viewSize,
            density,
            ShownPlace(destination.point, tapped = destination.label == null, own?.point, own?.accuracyMeters),
            args.cover ?: MapCover(UNMEASURED_TOP_DP * density, UNMEASURED_BOTTOM_DP * density)
        )
    } else {
        val own = args.state.position?.takeIf { !it.approximate && it.point == args.state.start?.point }
        val reach = own?.accuracyMeters?.takeIf { it.isFinite() && it > 0f }?.let { circleReach(own.point, it.toDouble()) }.orEmpty()
        val textPx = args.stopText * density
        val ends = if (args.trip) {
            args.state.mapRoute.endLabels.map {
                FramedName(it.at, args.routeNames.sizeOf(it, textPx), LABEL_OFFSET * textPx, args.nameCover.last)
            }
        } else {
            emptyList()
        }
        val points = framePoints(plan.points, reach)
        // NameFrame works in canonical coordinates. Use continuous camera bounds across the date line.
        if (ends.isNotEmpty() && points.all { it.longitude in -MAX_LONGITUDE..MAX_LONGITUDE }) {
            val tripFrame = NameFrame(
                plan.points + reach.mapNotNull { it.toMapPoint() },
                ends,
                pointEdge = FRAME_SYMBOL_DP * density,
                nameEdge = NAME_EDGE_DP * density
            )
            if (frameTrip(flight, viewSize, tripFrame, args.cover, density)) return
        }
        keepVisibleBetweenOverlays(
            flight,
            MapSize(viewSize.width, viewSize.height, density),
            points,
            // The start's name keeps out of the status bar's fade only where the start is the northernmost point.
            args.cover?.takeIf { plan.points.first().latitude < plan.points.maxOf { p -> p.latitude } }?.copy(fade = 0f) ?: args.cover,
            fillWhenSmall = plan.fromStrip || args.trip
        )
    }
}

private const val CAM_LAT = 0
private const val CAM_LON = 1
private const val CAM_ZOOM = 2
private const val CAM_TILT = 3
private const val CAM_BEARING = 4

/**
 * What the guidance of a trip keeps in view: on board the vehicle and what [rideFrame] names, on the way to a stop the rider, the
 * walk there and the stop; with the name of the stop acted at next ([StopLabel.next]) whole beside it, never across a walk. Null
 * outside a trip's guidance, where the camera follows the rider as before. [named] places a name as the map sets it.
 */
internal fun nextStopFrame(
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
internal fun MapLibreMap.followFrame(frame: NameFrame, size: Size, cover: MapCover?, density: Float, offered: Boolean): Boolean {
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
    followTo(camera, RIDE_MOVE_MS)
    return true
}

/** The zoom at which [meters] at [latitude] take [pixels] on the screen. */
internal fun zoomShowing(meters: Double, pixels: Float, latitude: Double, density: Float): Double =
    log2(pixels / (meters * pixelsPerMeter(0.0, latitude, density)))

/** While an offer is open, the frame shows at least this much across the free map's shorter side, in metres. */
internal const val OFFER_LEAST_METERS = 300.0

/** A pill only where this much of its leg besides it is on the map, and this far past the stop where its ride is boarded, in dp. */
internal const val PILL_LEAST_DP = 24f

/** Between the boxes of two pills, in dp, as at a fork where an offered ride leaves the stop of a cancelled one. */
internal const val PILL_APART_DP = 24f

/** The room a pill keeps from the dots of a walk, in dp. */
internal const val PILL_WALK_DP = 8f

/** The room a pill keeps to every edge of the free map, in dp; the status bar's strip counts as covered. */
internal const val PILL_EDGE_DP = 8f

/** How far a cancelled ride's pill keeps from a ride over its track, and every pill from the position's halo and the start, in dp. */
internal const val PILL_CLEAR_DP = 16f

/** How far the route's names and pills keep from the position's halo and the controls over the map, in dp. */
internal const val OBSTACLE_CLEAR_DP = 8f

/** How far apart the list's map keeps the stops it names, and from the start and the position, in dp. */
internal const val LIST_NAME_APART_DP = 24f

/** A stop closer than this to the start, in dp, has no dot of its own on the list's map. */
internal const val AT_START_DP = 8f

/** A stop whose dot lies closer than this to the position's disc, in dp, has no mark of its own on a map of the whole trip. */
internal const val AT_POSITION_DP = 12f

/** The radius of the position's dot as the `rider` layer draws it, and the rim around it, in dp. */
internal const val POSITION_DOT_DP = 9f
internal const val POSITION_RIM_DP = 3f

/** A name moves aside for the moving position at most this often. */
internal const val DOT_REFIT_MS = 1_000L
internal const val OBSTACLE_REST_MS = 150L

/**
 * Moves the camera to hold the chosen trip's [frame] in the free map under [cover] of a map of [size], below the card the cover
 * holds at its top, no closer than street level. False where it cannot be worked out or not every name fits.
 */
internal fun frameTrip(flight: FramingFlight, size: Size, frame: NameFrame, cover: MapCover?, density: Float): Boolean {
    val left = cover?.left ?: 0f
    val top = maxOf(cover?.top ?: 0f, cover?.held ?: 0f)
    val right = cover?.right ?: 0f
    val bottom = cover?.bottom ?: 0f
    val turned = NameFrame(frame.points, frame.names, frame.course, flight.map.cameraPosition.bearing, frame.pointEdge, frame.nameEdge)
    // Where a name fits nowhere, this frame would hold the points alone: the usual framing keeps the names whole or leaves them out.
    val fit = frameName(turned, Size(size.width - left - right, size.height - top - bottom), density, FRAME_MAX_ZOOM)
        ?.takeIf { it.sides.size == frame.names.size } ?: return false
    val camera = CameraPosition.Builder().target(fit.target.latLng()).zoom(fit.zoom).bearing(turned.bearing).tilt(0.0)
        .padding(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble()).build()
    flight.start(CameraUpdateFactory.newCameraPosition(camera))
    return true
}

/** On board and on the way to a stop, the least room between the vehicle or the rider and the edges of the free map. */
private const val RIDE_EDGE_DP = 48f

/** The least room between the next stop's name and the edges of the free map. */
internal const val NAME_EDGE_DP = 16f

/** How close to the stop a walk must end to be the way there. */
private const val WALK_TO_STOP_METERS = 200.0

/** As long as the camera takes to follow the rider; long enough that a change of zoom eases in rather than jumps. */
internal const val RIDE_MOVE_MS = 900

/** The least room between the next turn and the free map's side and lower edges. */
internal const val TURN_EDGE_DP = 24f

/**
 * Where the following camera puts the rider between the overlays: the middle of the padded view, which starts this share of the
 * free map below its top edge, so the rider sits at about 72 % of the free height.
 */
internal const val RIDER_LOW = .45

/** The property of the rider's feature that holds the direction of travel in degrees from north, when there is one. */
internal const val HEADING = "heading"

/** How many degrees of longitude [meters] span at [latitude], at most half the world. */
private fun degreesEast(latitude: Double, meters: Double): Double {
    val perLon = metersPerDegreeLongitude(latitude)
    return if (perLon <= 0.0) MAX_LONGITUDE else (meters / perLon).coerceAtMost(MAX_LONGITUDE)
}

/** The northern, eastern, southern and western points of a circle of [meters] around [center]. */
internal fun circleReach(center: MapPoint, meters: Double): List<LatLng> {
    if (!meters.isFinite() || meters < 0.0) return listOf(center.latLng())
    val north = meters / METERS_PER_DEGREE_LATITUDE
    val east = degreesEast(center.latitude, meters)
    return listOf(
        LatLng((center.latitude + north).coerceAtMost(MAX_LATITUDE), center.longitude),
        LatLng(center.latitude, center.longitude + east),
        LatLng((center.latitude - north).coerceAtLeast(-MAX_LATITUDE), center.longitude),
        LatLng(center.latitude, center.longitude - east)
    )
}

private const val ACCURACY_RING_STEPS = 48

internal fun accuracyCircle(center: MapPoint, meters: Double): Polygon {
    val north = meters / METERS_PER_DEGREE_LATITUDE
    val east = degreesEast(center.latitude, meters)
    val ring = (0 until ACCURACY_RING_STEPS).map { step ->
        val angle = 2 * Math.PI * step / ACCURACY_RING_STEPS
        val lat = (center.latitude + north * cos(angle)).coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
        val lon = center.longitude + east * sin(angle)
        Point.fromLngLat(lon, lat)
    }
    return Polygon.fromLngLats(listOf(ring + ring.first()))
}

/** A map view's size in pixels and its screen density. */
internal class MapSize(val width: Float, val height: Float, val density: Float)

/**
 * The camera that shows [point] in the middle of the free map at the zoom [zoomFor] picks; [zoomFor] is handed the zoom at which
 * five minutes on foot around it fit there whole, or null where that cannot be worked out.
 */
internal fun aroundPoint(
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
internal const val POSITION_WALK_ZOOM = 15.0

/** The share of the free map below which a route is framed anew. */
private fun leastShare(interrupted: Boolean, fillWhenSmall: Boolean): Float = when {
    // Where a flight was cut short is no view anyone chose, so the route is framed however large it already is.
    interrupted -> Float.POSITIVE_INFINITY
    // Back from the strip to the large map a route filling the strip looks lost, so it is framed anew below half the free map.
    fillWhenSmall -> FRAME_FILL_SHARE
    else -> FRAME_MIN_SHARE
}

private fun keepVisibleBetweenOverlays(
    flight: FramingFlight,
    size: MapSize,
    points: List<LatLng>,
    cover: MapCover?,
    fillWhenSmall: Boolean = false
) {
    val map = flight.map
    val width = size.width
    val height = size.height
    val density = size.density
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
    val screen = points.map { map.projection.toScreenLocation(it).let { at -> at.x to at.y } }
    val zoom = map.cameraPosition.zoom
    val share = leastShare(flight.interrupted, fillWhenSmall)
    if (!needsFraming(screen, left, top, width - right, height - bottom, zoomedIn = zoom >= FRAME_MAX_ZOOM, minShare = share)) return
    val update = if (points.toSet().size == 1) {
        CameraUpdateFactory.newLatLng(points[0])
    } else {
        val padding = intArrayOf(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
        // The same camera CameraUpdateFactory.newLatLngBounds would move to.
        val fit = map.getCameraForLatLngBounds(LatLngBounds.fromLatLngs(points), padding)
        // A short walk would fill the screen at house level; the camera stops at street level, or where the user already is.
        val limit = maxOf(zoom, FRAME_MAX_ZOOM)
        fit?.let { CameraUpdateFactory.newCameraPosition(if (it.zoom > limit) CameraPosition.Builder(it).zoom(limit).build() else it) }
    }
    if (update != null) flight.start(update)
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
internal const val UNMEASURED_TOP_DP = 230f
internal const val UNMEASURED_BOTTOM_DP = 310f

/** Capped so that a tall overlay, e.g. with large system fonts, still leaves a fifth of the map for the route. */
private const val FRAME_TOP_MAX_SHARE = .35f
private const val FRAME_BOTTOM_MAX_SHARE = .45f
internal const val CAMERA_MOVE_MS = 600

/** Room below a place on the free map, as for a place symbol drawn around it. */
private const val PLACE_SYMBOL_DP = 20f

/** About a finger's width around a tap. */
private const val TAP_REACH_DP = 16f

/**
 * A place to show on the map: its [point], whether it was [tapped] as a symbol, and the [own] position to keep whole or off, with
 * the radius of its accuracy circle, [accuracy] metres.
 */
internal class ShownPlace(val point: MapPoint, val tapped: Boolean, val own: MapPoint?, val accuracy: Float?) {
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
internal fun showPlace(flight: FramingFlight, view: Size, density: Float, place: ShownPlace, cover: MapCover) {
    val map = flight.map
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
    flight.start(CameraUpdateFactory.newCameraPosition(builder.build()))
}

/** Close enough to see the streets around a place opened from the search. */
private const val PLACE_ZOOM = 15.0

/** From here on the map shows the major place symbols (`poi-major` in [WORLD_LAYERS]), so a place on screen can be seen as one. */
private const val PLACE_SYMBOL_ZOOM = 13.0

internal fun updatePlace(style: Style, view: PlaceView?) {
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
internal val PlaceView.isStop get() = board != null

/** The start as the map draws it: not while a guidance runs. */
internal val PlannerState.drawnStart get() = start?.takeIf { navigation == null }

/**
 * Where the own position's disc with its halo stands, as the map draws it: the precise fix, or while navigating the rider; none
 * for an approximate fix, which is only an area, nor on board, where the vehicle stands instead.
 */
internal fun PlannerState.ownDot(aboard: Boolean): MapPoint? {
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
internal fun updateMap(style: Style, state: PlannerState, route: MapRoute, colors: Palette) {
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
internal fun updateStops(style: Style, stops: List<MapStop>, colors: Palette, zoom: Double, left: Set<MapPoint> = emptySet()) {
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
internal fun setStopImages(style: Style, densityDpi: Int, colors: Palette, quiet: Boolean) {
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

internal const val RIDE_STOPS = "ride-stops"

internal const val TRANSFERS = "transfers"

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
private fun freeArea(map: MapLibreMap, width: Float, height: Float, cover: MapCover?): MapArea? {
    val turned = map.cameraPosition.bearing != 0.0 || map.cameraPosition.tilt != 0.0
    if (cover == null || turned || width <= 0f || cover.top + cover.bottom >= height) {
        return map.projection.visibleRegion?.latLngBounds?.let {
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
        val point = (feature.geometry() as? Point)?.toMapPoint() ?: return@mapNotNull null
        StopMast(feature.text("name"), feature.text("name:de") ?: feature.text("name:latin"), point)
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
            val position = (feature.geometry() as? Point)?.toMapPoint() ?: tap.toMapPoint() ?: return@firstNotNullOfOrNull null
            TappedPlace(name, position, stop)
        }
    }
}
