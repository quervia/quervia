package de.quervia.app.map

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RouteLook
import de.quervia.app.transit.TravelMode
import kotlin.math.abs
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

/** Camera target and zoom captured for deciding whether the user moved the map since first open. */
internal data class CameraSnapshot(val target: MapPoint?, val zoom: Double)

/** Inputs to [planRouteFrame] describing the framing state across layout transitions. */
internal data class RouteFrameContext(val framed: Int, val stripSize: Int, val strip: Boolean, val frameKey: Int)

/** Pure result of deciding whether and how to frame the current route or destination on the map. */
internal data class RouteFramePlan(
    val key: Int,
    val points: List<MapPoint>,
    val nextStripSize: Int,
    val fromStrip: Boolean,
    val showAsPlace: Boolean
)

/**
 * Whether an automatic start-screen recenter may move the camera: only while the map is still untouched, unframed,
 * and resting where it first opened.
 */
internal fun shouldApplyStartRecenter(touched: Boolean, framed: Int, now: CameraSnapshot?, before: CameraSnapshot?): Boolean {
    val currentTarget = now?.target
    val initialTarget = before?.target
    return !touched &&
        framed == 0 &&
        currentTarget != null &&
        initialTarget != null &&
        metersBetween(currentTarget, initialTarget) <= START_MOVE_TOLERANCE_METERS &&
        abs(now.zoom - before.zoom) <= START_ZOOM_TOLERANCE
}

/** Whether a first-view walk frame may still adjust to a layout or system-bar change. */
internal fun shouldKeepWalkStart(touched: Boolean, framed: Int, idle: Boolean, hasPlaceView: Boolean): Boolean =
    !touched && framed == 0 && idle && !hasPlaceView

/**
 * Pure decision for framing the planner's route or destination: returns null while navigating, before the view has a size,
 * when there is nothing to frame, or when this exact route/size/frameKey was already framed.
 */
internal fun planRouteFrame(state: PlannerState, size: IntSize, context: RouteFrameContext): RouteFramePlan? {
    val legs = state.mapRoute.legs
    val points = legs.flatMap { it.points }.ifEmpty { listOfNotNull(state.start?.point, state.destination?.point) }
    val sizeHash = size.hashCode()
    val key = KEY_MULTIPLIER * (KEY_MULTIPLIER * points.hashCode() + sizeHash) + context.frameKey
    val skip = state.navigation != null || size.width == 0 || size.height == 0 || points.isEmpty() || key == context.framed
    if (skip) return null
    // Only the way from the strip back to the large map of bicycle or car fills it; a rotation keeps the user's own view.
    val fromStrip = context.stripSize != 0 && !context.strip && sizeHash != context.stripSize && state.mode != TravelMode.TRANSIT
    val nextStripSize = when {
        context.strip -> sizeHash
        fromStrip -> 0
        else -> context.stripSize
    }
    val showAsPlace = state.start == null && state.destination != null && legs.isEmpty()
    return RouteFramePlan(key, points, nextStripSize, fromStrip, showAsPlace)
}

/** The flights of [map]'s camera to a place or a route. */
internal class FramingFlight(val map: MapLibreMap) {
    private var underWay: MapLibreMap.CancelableCallback? = null

    /** Whether the last [cancel] stopped such a flight before it had arrived. */
    var interrupted = false
        private set

    fun start(update: CameraUpdate) {
        // MapLibre posts the end of a flight, so that of the one before may arrive after this one has begun.
        val flight = object : MapLibreMap.CancelableCallback {
            override fun onCancel() = end(this)
            override fun onFinish() = end(this)
        }
        underWay = flight
        map.animateCamera(update, CAMERA_MOVE_MS, flight)
    }

    /** Stops whatever moves the camera. */
    fun cancel() {
        interrupted = underWay != null
        map.cancelTransitions()
    }

    private fun end(flight: MapLibreMap.CancelableCallback) {
        if (underWay === flight) underWay = null
    }
}

/** Coordinates place framing, recentering, walk-start refitting, navigation following and route framing. */
@Composable
internal fun MapCameraEffects(
    view: MapView,
    map: MapLibreMap?,
    state: PlannerState,
    route: MapRoute,
    saved: RouteMapState,
    startCamera: MutableState<CameraPosition?>,
    cover: MapCover?,
    placeCover: MapCover?,
    nameCover: NameCover,
    stopText: Float,
    density: Float,
    mapSize: IntSize,
    follow: Boolean,
    strip: Boolean,
    trip: Boolean,
    frameKey: Int,
    fixedView: FixedView?,
    routeNames: RouteNames,
    onRecentered: (Int) -> Unit,
    onTouched: () -> Unit
) {
    val latestCover by rememberUpdatedState(cover)
    val flight = remember(map) { map?.let(::FramingFlight) }
    // The free part of the map once the controls around it have been measured; the whole map if they never are.
    val freeMap: suspend () -> MapCover? = {
        withTimeoutOrNull(FREE_MAP_TIMEOUT_MS) { snapshotFlow { latestCover }.filterNotNull().first() }
    }
    PlaceViewEffect(view, flight, state, saved, placeCover, density)
    RecenterEffect(view, map, state, saved, startCamera, density, freeMap, onRecentered, onTouched)
    WalkStartEffect(view, map, mapSize, cover, state, saved, startCamera, density, freeMap)
    FollowCameraEffect(view, map, state, route, cover, stopText, density, follow, routeNames)
    RouteFramingEffect(
        view, flight, state, route, saved, cover, nameCover, stopText, density, mapSize, strip, trip, frameKey, fixedView, routeNames
    )
}

@Composable
private fun PlaceViewEffect(
    view: MapView,
    flight: FramingFlight?,
    state: PlannerState,
    saved: RouteMapState,
    placeCover: MapCover?,
    density: Float
) {
    val latestState by rememberUpdatedState(state)
    val placeView = state.placeView
    val placePoint = placeView?.place?.point
    // A place opened from the search may lie anywhere; the map moves to it once, unless it is already on free map.
    LaunchedEffect(flight, placePoint, placeCover) {
        if (placePoint == null) {
            saved.shownPlace.value = null
            return@LaunchedEffect
        }
        val loaded = flight ?: return@LaunchedEffect
        // Waits until the place card has been measured, so the place does not end up under it.
        val free = placeCover ?: return@LaunchedEffect
        val key = "${placePoint.latitude},${placePoint.longitude}"
        if (saved.shownPlace.value == key) return@LaunchedEffect
        saved.shownPlace.value = key
        val own = latestState.position?.takeIf { !it.approximate }
        val size = Size(view.width.toFloat(), view.height.toFloat())
        showPlace(loaded, size, density, ShownPlace(placePoint, placeView?.tapped == true, own?.point, own?.accuracyMeters), free)
    }
}

@Composable
private fun RecenterEffect(
    view: MapView,
    map: MapLibreMap?,
    state: PlannerState,
    saved: RouteMapState,
    startCamera: MutableState<CameraPosition?>,
    density: Float,
    freeMap: suspend () -> MapCover?,
    onRecentered: (Int) -> Unit,
    onTouched: () -> Unit
) {
    val latestOnRecentered by rememberUpdatedState(onRecentered)
    val latestOnTouched by rememberUpdatedState(onTouched)
    val recenter = state.recenter
    LaunchedEffect(map, recenter?.id) {
        val loaded = map ?: return@LaunchedEffect
        val request = recenter ?: return@LaunchedEffect
        // Handed back at once: a map recreated by a rotation or design change must not move to the position again.
        latestOnRecentered(request.id)
        if (request.start) {
            val now = loaded.cameraPosition
            val mayRecenter = shouldApplyStartRecenter(
                saved.touched.value,
                saved.framed.intValue,
                CameraSnapshot(now.target?.toMapPoint(), now.zoom),
                startCamera.value?.let { CameraSnapshot(it.target?.toMapPoint(), it.zoom) }
            )
            if (!mayRecenter) {
                latestOnTouched()
                return@LaunchedEffect
            }
            val free = if (request.walk) freeMap() else null
            if (saved.touched.value || saved.framed.intValue != 0) {
                latestOnTouched()
                return@LaunchedEffect
            }
            val zoom = request.zoom ?: now.zoom
            val update = recenterUpdate(loaded, view, density, request.point, request.walk, free) { fit -> walkStartZoom(fit, zoom) }
            loaded.moveCamera(update)
            startCamera.value = loaded.cameraPosition
            saved.walkStart.value = if (request.walk) doubleArrayOf(request.point.latitude, request.point.longitude, zoom) else null
            return@LaunchedEffect
        }
        saved.walkStart.value = null
        val free = if (request.walk) freeMap() else null
        val update = recenterUpdate(loaded, view, density, request.point, request.walk, free) { fit ->
            request.zoom ?: maxOf(loaded.cameraPosition.zoom, walkStartZoom(fit, POSITION_WALK_ZOOM))
        }
        loaded.animateCamera(update, CAMERA_MOVE_MS)
    }
}

@Suppress("LongParameterList") // Internal helper shared by start and explicit recenter flows.
private fun recenterUpdate(
    loaded: MapLibreMap,
    view: MapView,
    density: Float,
    point: MapPoint,
    walk: Boolean,
    free: MapCover?,
    zoomFor: (fit: Double?) -> Double
) = if (walk) {
    aroundPoint(loaded, MapSize(view.width.toFloat(), view.height.toFloat(), density), point, free, zoomFor)
} else {
    CameraUpdateFactory.newLatLngZoom(point.latLng(), zoomFor(null))
}

@Composable
private fun WalkStartEffect(
    view: MapView,
    map: MapLibreMap?,
    mapSize: IntSize,
    cover: MapCover?,
    state: PlannerState,
    saved: RouteMapState,
    startCamera: MutableState<CameraPosition?>,
    density: Float,
    freeMap: suspend () -> MapCover?
) {
    val latestState by rememberUpdatedState(state)
    // A rotation while the first view is still untouched shows the five minutes on foot whole in the new shape of the map as well, and so
    // does a free map that changes once the system bars are known.
    LaunchedEffect(map, mapSize, cover) {
        val loaded = map ?: return@LaunchedEffect
        val shown = saved.walkStart.value ?: return@LaunchedEffect
        if (!shouldKeepWalkStart(saved.touched.value, saved.framed.intValue, latestState.idle, latestState.placeView != null)) {
            saved.walkStart.value = null
            return@LaunchedEffect
        }
        val free = freeMap()
        if (saved.touched.value || saved.framed.intValue != 0) {
            saved.walkStart.value = null
            return@LaunchedEffect
        }
        val point = MapPoint(shown[0], shown[1])
        val update = aroundPoint(loaded, MapSize(view.width.toFloat(), view.height.toFloat(), density), point, free) { fit ->
            walkStartZoom(fit, shown[2])
        }
        loaded.moveCamera(update)
        startCamera.value = loaded.cameraPosition
    }
}

@Composable
private fun FollowCameraEffect(
    view: MapView,
    map: MapLibreMap?,
    state: PlannerState,
    route: MapRoute,
    cover: MapCover?,
    stopText: Float,
    density: Float,
    follow: Boolean,
    routeNames: RouteNames
) {
    val following = state.navigation != null && follow
    // The zoom the following camera last took; a new following starts from street level.
    var followZoom by remember(following) { mutableStateOf<Double?>(null) }
    val rider = state.navigation?.shownPosition
    val heading = state.navigation?.progress?.bearing
    val riding = route.vehicle
    val offered = route.legs.any { it.look == RouteLook.OFFERED }
    LaunchedEffect(map, following, rider, heading, state.navigation?.route, cover, riding, route.labels, stopText, offered, route.turn) {
        val loaded = map ?: return@LaunchedEffect
        if (!following) return@LaunchedEffect
        val textPx = stopText * density
        val frame = nextStopFrame(route, rider, heading, density) {
            FramedName(it.at, routeNames.sizeOf(it, textPx), LABEL_OFFSET * textPx)
        }
        val viewSize = Size(view.width.toFloat(), view.height.toFloat())
        if (frame != null && loaded.followFrame(frame, viewSize, cover, density, offered)) return@LaunchedEffect
        val target = rider ?: state.navigation?.route?.points?.firstOrNull() ?: return@LaunchedEffect
        val zoom = followStreetCamera(loaded, state, route, viewSize, cover, density, target, followZoom)
        followZoom = zoom
    }
}

@Composable
private fun RouteFramingEffect(
    view: MapView,
    flight: FramingFlight?,
    state: PlannerState,
    route: MapRoute,
    saved: RouteMapState,
    cover: MapCover?,
    nameCover: NameCover,
    stopText: Float,
    density: Float,
    mapSize: IntSize,
    strip: Boolean,
    trip: Boolean,
    frameKey: Int,
    fixedView: FixedView?,
    routeNames: RouteNames
) {
    val latestState by rememberUpdatedState(state)
    val latestCover by rememberUpdatedState(cover)
    val latestNameCover by rememberUpdatedState(nameCover)
    val latestStopText by rememberUpdatedState(stopText)
    val latestStrip by rememberUpdatedState(strip)
    val latestTrip by rememberUpdatedState(trip)
    // [frameKey] frames anew when the edges change without the map's size: across, the status bar's height arrives after the
    // first frame, while the map beside the column keeps its size.
    LaunchedEffect(flight, state.start, state.destination, route.legs, mapSize, frameKey, fixedView) {
        val loaded = flight ?: return@LaunchedEffect
        if (fixedView != null) {
            if (mapSize.width > 0 && mapSize.height > 0) {
                val side = (FIXED_VIEW_PADDING_DP * density).toInt()
                loaded.map.moveCamera(
                    CameraUpdateFactory.newLatLngBounds(
                        LatLngBounds.fromLatLngs(fixedView.points.map { it.latLng() }),
                        side,
                        (fixedView.top * density).toInt(),
                        side,
                        (fixedView.bottom * density).toInt()
                    )
                )
            }
            return@LaunchedEffect
        }
        val context = RouteFrameContext(saved.framed.intValue, saved.stripSize.intValue, latestStrip, frameKey)
        val plan = planRouteFrame(latestState, mapSize, context) ?: return@LaunchedEffect
        // The map view takes its new size in the layout pass after the one that reported it.
        withFrameNanos { }
        // Marked only once framed: a run cancelled while waiting for the frame (new legs, new size) leaves it to the next run.
        saved.framed.intValue = plan.key
        saved.stripSize.intValue = plan.nextStripSize
        // A move still running, e.g. to the place just opened, would end after this check and leave the start off the map.
        loaded.cancel()
        applyPlannedRouteFrame(
            loaded,
            Size(view.width.toFloat(), view.height.toFloat()),
            density,
            plan,
            FrameRouteArgs(latestState, latestCover, latestNameCover, latestStopText, latestTrip, routeNames)
        )
    }
}

private const val START_MOVE_TOLERANCE_METERS = 1.0
private const val START_ZOOM_TOLERANCE = .01
private const val KEY_MULTIPLIER = 31
private const val FREE_MAP_TIMEOUT_MS = 2_000L
