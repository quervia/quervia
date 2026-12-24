package de.quervia.app.map

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalResources
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RoutePill
import de.quervia.app.planner.Vehicle
import de.quervia.app.transit.TravelMode
import de.quervia.app.ui.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** Snapshot of composable inputs read by [MapOverlaySync] inside effects and MapLibre callbacks. */
internal class OverlayInputs(
    val state: PlannerState,
    val colors: Palette,
    val nameCover: NameCover,
    val stopText: Float,
    val trip: Boolean,
    val fixedView: Boolean
) {
    val listMap get() = state.navigation == null && !trip && !fixedView
}

/**
 * Synchronizes route labels, stop markers, line pills, car band width and rider/accuracy overlays with MapLibre
 * without re-pushing unchanged stop or pill sets when the camera settles.
 */
internal class MapOverlaySync(
    private val context: Context,
    private val view: MapView,
    private val density: Float,
    private val routeNames: RouteNames,
    private val obstacles: MapObstacles?,
    private val inputs: State<OverlayInputs>
) {
    val carBand = CarBand()
    var mapOrigin: Offset = Offset.Zero

    // Which transfers were drawn as capsules, and which of those as rings, at the zoom last drawn at, so a camera at rest redraws
    // the stops only when that changes.
    private var capsules: Pair<List<Pair<Boolean, Boolean>>, List<MapPoint>>? = null

    // The pills drawn at the camera last at rest, so that they are set anew only when that changes.
    private var shownPills: List<RoutePill>? = null
    private val pillSizes = pillSizes(context)

    private fun screenOf(loaded: MapLibreMap, point: MapPoint) =
        loaded.projection.toScreenLocation(point.latLng()).let { Offset(it.x, it.y) }

    private fun controls(): List<Rect> = obstacles?.on(mapOrigin).orEmpty().map { it.inflate(OBSTACLE_CLEAR_DP * density) }

    fun fitLabels(style: Style, loaded: MapLibreMap) {
        val current = inputs.value
        val now = current.state
        val route = now.mapRoute
        val listMap = current.listMap
        // On the list's map the names keep apart from the start, the position and each other.
        val spread = if (listMap && now.mode == TravelMode.TRANSIT) {
            val marks = listOfNotNull(now.drawnStart?.point, now.ownDot(aboard = false))
            Spread(marks.map { screenOf(loaded, it) }, LIST_NAME_APART_DP * density)
        } else {
            null
        }
        val halo = now.ownDot(route.vehicle != null)
            ?.let { Rect(screenOf(loaded, it), POSITION_HALO_DP * density) }
            ?.inflate(OBSTACLE_CLEAR_DP * density)
        val room = current.nameCover.room(view.width, view.height)?.around(NamesAround(controls(), spread, halo))
        routeNames.fit(style, loaded, route, room, current.stopText * density)
    }

    fun stopsAtZoom(style: Style, loaded: MapLibreMap?, colors: Palette = inputs.value.colors) {
        val zoom = loaded?.cameraPosition?.zoom ?: 0.0
        val current = inputs.value
        val now = current.state
        val stops = now.mapStops
        val listMap = current.listMap
        // On the list's map a stop right at the start is not drawn as a mark of its own: the start marks it. On a map of the whole
        // trip, the list's or the chosen trip's, neither is a stop close to the position's disc, which marks "here".
        val start = now.drawnStart?.point?.takeIf { listMap }
        val own = now.ownDot(aboard = false)?.takeIf { now.navigation == null && !current.fixedView }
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
        if (drawn == capsules) return
        capsules = drawn
        updateStops(style, stops, colors, zoom, left.toSet())
    }

    fun pillsInView(style: Style, loaded: MapLibreMap?, fresh: Boolean = false) {
        if (fresh) shownPills = null
        val current = inputs.value
        val now = current.state
        val route = now.mapRoute
        val pills = if (loaded == null || view.width == 0) {
            route.pills
        } else {
            val screen = { point: MapPoint -> screenOf(loaded, point) }
            // No pill beside the position, its halo, the start or the destination's dot, which MapLibre would drop it beside; none
            // over a stop's name, which the map would hide it behind, as the names are set first, nor under a control over the map.
            val halo = now.ownDot(route.vehicle != null)?.let { Rect(screen(it), POSITION_HALO_DP * density) }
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
                    current.nameCover.room(view.width, view.height)?.free,
                    pillSizes,
                    PILL_EDGE_DP * density,
                    // MapLibre keeps a pill and a name their paddings apart, or drops the pill.
                    KeepOff(
                        marks,
                        listOfNotNull(halo),
                        routeNames.boxes.map { it.inflate((LABEL_PADDING + PILL_PADDING) * density) } + controls() +
                            listOfNotNull(current.nameCover.keepClear),
                        (PILL_WALK_DP + WALK_DOT_DP / 2) * density,
                        PILL_APART_DP * density,
                        current.nameCover.lines
                    )
                ),
                loaded.seenArea()
            )
        }
        if (pills == shownPills) return
        shownPills = pills
        setPills(style, pills, route.boardingPills(), current.colors, context)
    }

    // The names first: the pills keep off them.
    fun refit(style: Style, loaded: MapLibreMap) {
        fitLabels(style, loaded)
        pillsInView(style, loaded)
    }

    fun syncRoute(style: Style, loaded: MapLibreMap?, state: PlannerState, route: MapRoute, colors: Palette) {
        updateMap(style, state, route, colors)
        carBand.follow(route)
        loaded?.let { carBand.widen(style, it) }
        capsules = null
        stopsAtZoom(style, loaded, colors)
        routeNames.reset()
        loaded?.let { fitLabels(style, it) }
        pillsInView(style, loaded, fresh = true)
    }

    fun syncRider(style: Style, rider: RiderLook, colors: Palette, densityDpi: Int) {
        val arrow = rider.arrow
        updateVehicle(style, rider.vehicle, colors, densityDpi)
        style.getSourceAs<GeoJsonSource>("rider")?.setGeoJson(
            FeatureCollection.fromFeatures(
                listOfNotNull(rider.ownDot).map {
                    Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude))
                        .apply { if (arrow != null) addNumberProperty(HEADING, arrow) }
                }.toTypedArray()
            )
        )
        val area = rider.position?.let { fix ->
            fix.accuracyMeters?.takeIf { it.isFinite() && it > 0f }?.let { accuracyCircle(fix.point, it.toDouble()) }
        }
        style.getSourceAs<GeoJsonSource>("accuracy")?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(area).map(Feature::fromGeometry).toTypedArray())
        )
    }
}

/** How the rider is drawn: a coarse fix with its circle, the arrow on the route, the vehicle on board, and the dot. */
internal data class RiderLook(val position: LocationOutcome.Fix?, val arrow: Double?, val vehicle: Vehicle?, val ownDot: MapPoint?) {
    companion object {
        fun of(state: PlannerState, route: MapRoute): RiderLook {
            // While navigating, a fix too coarse to guide by is still shown, with its circle, as where the rider is now.
            val navigation = state.navigation
            val position = if (navigation != null) navigation.roughFix else state.position
            // Only the rider on the route has a direction of travel; a coarse fix drawn instead of it stays a dot.
            val arrow = navigation?.heading?.takeIf { position == null }
            // On board the rider is the vehicle, in the line's colours, instead of the dot.
            val vehicle = route.vehicle.takeIf { position == null }
            return RiderLook(position, arrow, vehicle, state.ownDot(route.vehicle != null))
        }
    }
}

// setStyle invalidates the previous style immediately, before recomposition cancels pending effects.
@Composable
internal fun MapOverlayEffects(
    readyStyle: State<Style?>,
    map: MapLibreMap?,
    state: PlannerState,
    route: MapRoute,
    colors: Palette,
    sync: MapOverlaySync,
    nameCover: NameCover,
    stopText: Float,
    obstacles: MapObstacles?,
    following: Boolean
) {
    val densityDpi = LocalResources.current.displayMetrics.densityDpi
    val navigating = state.navigation != null
    val rider = RiderLook.of(state, route)
    LaunchedEffect(readyStyle.value, rider) {
        readyStyle.value?.let { sync.syncRider(it, rider, colors, densityDpi) }
    }
    // While a guidance runs the stops off the route step back in grey, so the route is the only colour on the map.
    LaunchedEffect(readyStyle.value, navigating, colors) {
        readyStyle.value?.let { setStopImages(it, densityDpi, colors, quiet = navigating) }
    }
    val placeView = state.placeView
    LaunchedEffect(readyStyle.value, placeView?.place?.point, placeView?.isStop) {
        readyStyle.value?.let { updatePlace(it, placeView) }
    }
    LaunchedEffect(readyStyle.value, state.start, state.destination, route, navigating) {
        readyStyle.value?.let { sync.syncRoute(it, map, state, route, colors) }
    }
    MapRefitEffects(readyStyle, map, sync, nameCover, stopText, obstacles, rider.ownDot, following)
}

@Composable
private fun MapRefitEffects(
    readyStyle: State<Style?>,
    map: MapLibreMap?,
    sync: MapOverlaySync,
    nameCover: NameCover,
    stopText: Float,
    obstacles: MapObstacles?,
    ownDot: MapPoint?,
    following: Boolean
) {
    // A card put over the map, a new free map or another font size: the names fit anew, and the pills keep to the free map.
    LaunchedEffect(readyStyle.value, map, nameCover, stopText) {
        val style = readyStyle.value ?: return@LaunchedEffect
        map?.let { sync.refit(style, it) }
    }
    // A control shown or moved over the map: the names and pills keep clear of it once it rests. While the window changes, as
    // the keyboard opens or the screen turns, the controls move every frame; a fit each frame would hold up the main thread.
    LaunchedEffect(readyStyle.value, map, obstacles) {
        val style = readyStyle.value ?: return@LaunchedEffect
        val loaded = map ?: return@LaunchedEffect
        snapshotFlow { obstacles?.on(Offset.Zero) }.drop(1).collectLatest {
            delay(OBSTACLE_REST_MS)
            if (readyStyle.value !== style) return@collectLatest
            sync.refit(style, loaded)
        }
    }
    // The position moves: the names and pills keep clear of its halo, though a name changes its side at most once a second, and
    // a stop beside its disc loses its mark. While the camera follows the rider, each move of theirs that shows moves it, and its rest
    // fits them already.
    val lastDotFit = remember { longArrayOf(0L) }
    LaunchedEffect(readyStyle.value, map, ownDot, following) {
        val style = readyStyle.value ?: return@LaunchedEffect
        val loaded = map ?: return@LaunchedEffect
        if (following) return@LaunchedEffect
        val wait = lastDotFit[0] + DOT_REFIT_MS - SystemClock.uptimeMillis()
        if (wait > 0) delay(wait)
        if (readyStyle.value !== style) return@LaunchedEffect
        lastDotFit[0] = SystemClock.uptimeMillis()
        sync.stopsAtZoom(style, loaded)
        sync.refit(style, loaded)
    }
}
