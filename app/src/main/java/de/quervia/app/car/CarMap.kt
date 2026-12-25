package de.quervia.app.car

import android.app.Presentation
import android.graphics.Rect
import android.hardware.display.DisplayManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.compose.ui.graphics.toArgb
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.Pace
import de.quervia.app.map.DOT_ROOM
import de.quervia.app.map.ENDPOINTS_ROOM
import de.quervia.app.map.HEADING
import de.quervia.app.map.PLACE_SYMBOL_LAYERS
import de.quervia.app.map.PoiKind
import de.quervia.app.map.QUIET_PLACE_ZOOM
import de.quervia.app.map.RIDER_ARROW
import de.quervia.app.map.RIDER_ARROW_DP
import de.quervia.app.map.RIDER_ROOM
import de.quervia.app.map.STOP_LAYERS
import de.quervia.app.map.darkMapStyle
import de.quervia.app.map.dotRoom
import de.quervia.app.map.followTo
import de.quervia.app.map.poiSymbol
import de.quervia.app.map.riderArrow
import de.quervia.app.transit.cssHex
import de.quervia.app.ui.paletteFor
import kotlin.math.ln
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

internal class CarSurfaceResources {
    private val cleanup = ArrayDeque<() -> Unit>()

    fun setup(create: CarSurfaceResources.() -> Unit) {
        try {
            create()
        } catch (_: RuntimeException) {
            // The host can withdraw the display even while the presentation is being shown.
            release()
        }
    }

    fun onRelease(action: () -> Unit) {
        cleanup.addFirst(action)
    }

    fun release() {
        while (cleanup.isNotEmpty()) {
            try {
                cleanup.removeFirst().invoke()
            } catch (_: RuntimeException) {
                // A detached window must not prevent release of the display beneath it.
            }
        }
    }
}

/**
 * Draws the map into the surface Android Auto lends the app. MapLibre draws only into views, so the map view lives on a
 * private virtual display whose output is that surface. Same style, offline tiles and route colours as the phone's
 * [de.quervia.app.map.RouteMap]; while navigating the map follows the car in its direction of travel, until the driver pans.
 */
internal class CarMap(
    private val carContext: CarContext,
    private val styleJson: () -> String,
    /** Called when following starts or ends, so the screen can show or hide its recenter button. */
    private val onFollowingChanged: () -> Unit
) : SurfaceCallback,
    CarMapControls {
    private val resources = CarSurfaceResources()
    private var view: MapView? = null
    internal var map: MapLibreMap? = null
        private set
    private var style: Style? = null
    private var styledDark: Boolean? = null
    private var visible: Rect? = null

    /** What stays free while the car's own controls come and go. */
    private var stable: Rect? = null
    private var navigation: Navigation? = null
    private var previewed: BicycleRoute? = null

    /** The route on the map: the one planned in the car, else the one being driven. */
    internal val route get() = previewed ?: navigation?.route
    override var following = true
        private set

    /** The zoom while following; the zoom buttons and pinching change it for the rest of the drive. */
    private var followZoom = 16.0

    /** Where the map opens without a navigation; kept for a surface the car hands over again. */
    private var start = CameraPosition.Builder().target(LatLng(50.94, 6.96)).zoom(12.0).build()

    /** Set once the driver moved the map by hand; from then on the first view no longer follows their position. */
    private var touched = false

    /** Set once the driver moved the previewed route by hand; it then stays where they put it. */
    private var previewMoved = false

    private val leading get() = following && previewed == null && navigation != null

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val surface = container.surface ?: return
        release()
        resources.setup {
            MapLibre.getInstance(carContext.applicationContext)
            val virtual = carContext.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "Quervia-Auto",
                container.width,
                container.height,
                container.dpi,
                surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            ) ?: return@setup
            onRelease(virtual::release)
            val shown = Presentation(carContext, virtual.display)
            onRelease(shown::dismiss)
            val mapView = MapView(shown.context)
            onRelease(mapView::onDestroy)
            // Belongs to this map view, and every surface gets a new one.
            mapView.setMaximumFps(MOST_FRAMES)
            mapView.onCreate(null)
            shown.setContentView(mapView)
            shown.show()
            mapView.onStart()
            onRelease(mapView::onStop)
            mapView.onResume()
            onRelease(mapView::onPause)
            view = mapView
            // What the driver had moved by hand went with the map before.
            previewMoved = false
            keepFollowing()
            onRelease {
                view = null
                map = null
                style = null
                styledDark = null
            }
            mapView.getMapAsync { loaded ->
                if (view !== mapView) return@getMapAsync
                loaded.uiSettings.isAttributionEnabled = false // The phone app shows the attribution; the car display has no room.
                loaded.uiSettings.isLogoEnabled = false
                loaded.uiSettings.isCompassEnabled = false
                loaded.cameraPosition = start
                map = loaded
                applyStyle()
            }
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) = areaTold { visible = Rect(visibleArea) }

    override fun onStableAreaChanged(stableArea: Rect) = areaTold { stable = Rect(stableArea) }

    /** Moves the map only when what [take] takes over changes the area it is framed in; the car tells the same one again and again. */
    private fun areaTold(take: () -> Unit) {
        val before = view?.let(::frame)
        take()
        if (view?.let(::frame) == before) return
        // A move to the area before would go on where the new one needs none.
        if (leading) map?.cancelTransitions()
        aim(animate = true)
    }

    override fun onSurfaceDestroyed(container: SurfaceContainer) = release()

    override fun onScroll(distanceX: Float, distanceY: Float) {
        val loaded = map ?: return
        movedByHand()
        if (leading) {
            following = false
            onFollowingChanged()
        }
        loaded.scrollBy(-distanceX, -distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val loaded = map ?: return
        movedByHand()
        val steps = ln(scaleFactor.toDouble()) / ln(2.0)
        // While following, the car stays in place; without a focus (a rotary knob) the map zooms around its middle.
        if (leading) {
            followZoom = (followZoom + steps).coerceIn(MIN_ZOOM, MAX_ZOOM)
            follow(animate = false)
        } else if (focusX < 0 || focusY < 0) {
            loaded.moveCamera(CameraUpdateFactory.zoomBy(steps))
        } else {
            loaded.moveCamera(CameraUpdateFactory.zoomBy(steps, android.graphics.Point(focusX.toInt(), focusY.toInt())))
        }
    }

    override fun recenter() {
        if (following) return
        keepFollowing()
        follow(animate = true)
    }

    override fun zoomBy(steps: Double) {
        movedByHand()
        if (leading) {
            followZoom = (followZoom + steps).coerceIn(MIN_ZOOM, MAX_ZOOM)
            follow(animate = true)
        } else {
            map?.animateCamera(CameraUpdateFactory.zoomBy(steps), ZOOM_MOVE_MS)
        }
    }

    private fun movedByHand() {
        touched = true
        previewMoved = previewed != null
    }

    private fun keepFollowing() {
        if (following) return
        following = true
        onFollowingChanged()
    }

    /**
     * Opens the map at [point]: only while nothing is navigated or previewed and the driver has not moved the map;
     * a map not drawn yet opens there.
     */
    fun startAt(point: MapPoint, zoom: Double) {
        if (touched || navigation != null || previewed != null) return
        start = CameraPosition.Builder().target(LatLng(point.latitude, point.longitude)).zoom(zoom).build()
        map?.moveCamera(CameraUpdateFactory.newCameraPosition(start))
    }

    /** Light or dark as the car asks, e.g. after dusk or in a tunnel. */
    fun setDark(dark: Boolean) {
        if (styledDark != dark) applyStyle()
    }

    /**
     * A planned route before "Los": drawn and framed in the free area. Null returns to the navigation, also from a map moved by
     * hand, as that view is gone, or to the plain map.
     */
    fun preview(route: BicycleRoute?) {
        if (route == null && previewed == null) return
        previewed = route
        previewMoved = false
        style?.let(::drawRoute)
        if (route == null) keepFollowing()
        aim(animate = true)
    }

    /** The phone's guidance. Only one by car leads the car's map; under any other it stays plain. */
    fun show(guidance: Navigation?) {
        val next = guidance?.takeIf { it.pace == Pace.CAR }
        // The phone tells of its other guidances every second; the plain map has nothing to draw then.
        if (next == null && navigation == null) return
        val routeChanged = next?.route != navigation?.route
        navigation = next
        if (next == null) keepFollowing()
        style?.let { if (routeChanged) drawRoute(it) else drawCar(it) }
        follow(animate = true)
    }

    private fun applyStyle() {
        val loaded = map ?: return
        val dark = carContext.isDarkMode
        styledDark = dark
        style = null
        val palette = paletteFor(dark)
        val accent = palette.accent.toArgb().cssHex()
        val casing = palette.surface.toArgb().cssHex()
        val json = styleJson().let { if (dark) darkMapStyle(it) else it }
        val builder = Style.Builder().fromJson(json)
        val dpi = view?.resources?.displayMetrics?.densityDpi ?: carContext.resources.displayMetrics.densityDpi
        PoiKind.entries.forEach { builder.withImage(it.image, poiSymbol(it, dpi, dark = dark)) }
        builder.withImage(DOT_ROOM, dotRoom(dpi))
        // The phone's arrow, larger to be read at arm's length.
        builder.withImage(RIDER_ARROW, riderArrow(dpi, palette.accent.toArgb(), palette.surface.toArgb(), RIDER_ARROW_DP * CAR_ARROW_SCALE))
        loaded.setStyle(builder) { ready ->
            if (map !== loaded || styledDark != dark) return@setStyle
            // Stops are for finding the way on foot; in the car they would only crowd the road.
            STOP_LAYERS.forEach { ready.getLayer(it)?.setProperties(visibility(Property.NONE)) }
            // Place symbols only once zoomed far in: at the following zoom the road and the route speak alone.
            PLACE_SYMBOL_LAYERS.forEach { ready.getLayer(it)?.minZoom = QUIET_PLACE_ZOOM }
            ready.addCarLayers(accent, casing)
            style = ready
            drawRoute(ready)
            aim(animate = false)
        }
    }

    @Suppress("MagicNumber") // Widths and sizes of the layers are design values, as in Compose layout code.
    private fun Style.addCarLayers(accent: String, casing: String) {
        val names = carRouteAnchor(layers.asSequence().filterIsInstance<SymbolLayer>().map { it.id })
        fun underNames(layer: LineLayer) = if (names != null) addLayerBelow(layer, names) else addLayer(layer)
        addSource(GeoJsonSource("route", FeatureCollection.fromFeatures(emptyArray<Feature>())))
        underNames(
            LineLayer("route-casing", "route").withProperties(lineColor(casing), lineWidth(12f), lineCap("round"), lineJoin("round"))
        )
        underNames(
            LineLayer("car-route", "route").withProperties(lineColor(accent), lineWidth(8f), lineCap("round"), lineJoin("round"))
        )
        addSource(GeoJsonSource("destination", FeatureCollection.fromFeatures(emptyArray<Feature>())))
        addLayer(
            CircleLayer(
                "destination",
                "destination"
            ).withProperties(circleRadius(8f), circleColor(accent), circleStrokeColor(casing), circleStrokeWidth(3f))
        )
        addSource(GeoJsonSource("car", FeatureCollection.fromFeatures(emptyArray<Feature>())))
        // Circles do not participate in symbol placement. Reserve space so names can move aside.
        addLayer(SymbolLayer(ENDPOINTS_ROOM, "destination").withProperties(iconImage(DOT_ROOM), iconAllowOverlap(true)))
        addLayer(SymbolLayer(RIDER_ROOM, "car").withProperties(iconImage(DOT_ROOM), iconAllowOverlap(true)))
        // As on the phone: an arrow flat on the map in the direction of travel while on the route, else a dot.
        addLayer(
            CircleLayer("car-halo", "car").withProperties(
                circleRadius(28f),
                circleColor(accent),
                circleOpacity(.2f),
                circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
            )
        )
        val turned = Expression.has(HEADING)
        addLayer(
            CircleLayer("car", "car").withFilter(Expression.not(turned))
                .withProperties(circleRadius(10f), circleColor(accent), circleStrokeColor(casing), circleStrokeWidth(3f))
        )
        addLayer(
            SymbolLayer(CAR_ARROW, "car").withFilter(turned).withProperties(
                iconImage(RIDER_ARROW),
                iconRotate(Expression.toNumber(Expression.get(HEADING))),
                iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                iconAllowOverlap(true),
                iconIgnorePlacement(true)
            )
        )
    }

    private fun drawRoute(ready: Style) {
        val points = route?.points.orEmpty()
        val line = points.takeIf { it.size >= 2 }?.let { Feature.fromGeometry(LineString.fromLngLats(it.map { p -> point(p) })) }
        ready.getSourceAs<GeoJsonSource>("route")?.setGeoJson(FeatureCollection.fromFeatures(listOfNotNull(line).toTypedArray()))
        ready.getSourceAs<GeoJsonSource>("destination")?.setGeoJson(
            FeatureCollection.fromFeatures(
                listOfNotNull(points.lastOrNull()).map { Feature.fromGeometry(point(it)) }.toTypedArray()
            )
        )
        drawCar(ready)
    }

    private fun drawCar(ready: Style) {
        ready.getSourceAs<GeoJsonSource>("car")?.setGeoJson(carMark(navigation))
    }

    /** Brings what the map is there for into the free area, whenever that area or the map itself is new. */
    private fun aim(animate: Boolean) {
        if (previewed == null) {
            follow(animate)
            return
        }
        val update = wholeRoute()?.let(CameraUpdateFactory::newCameraPosition) ?: return
        if (animate) map?.animateCamera(update, OVERVIEW_MOVE_MS) else map?.moveCamera(update)
    }

    /** The previewed route whole, north up and flat, whatever a guidance before it did to the map; null once moved by hand. */
    private fun wholeRoute(): CameraPosition? {
        val mapView = view?.takeUnless { previewMoved }
        val points = previewed?.points?.takeIf { it.size >= 2 }
        if (mapView == null || points == null) return null
        val free = frame(mapView)
        val margin = minOf(OVERVIEW_MARGIN_PX, free.width() / LEAST_ROUTE_SHARE, free.height() / LEAST_ROUTE_SHARE)
        val padding = intArrayOf(
            free.left + margin,
            free.top + margin,
            mapView.width - free.right + margin,
            mapView.height - free.bottom + margin
        )
        return map?.getCameraForLatLngBounds(LatLngBounds.fromLatLngs(points.map { LatLng(it.latitude, it.longitude) }), padding, 0.0, 0.0)
    }

    /**
     * Where the map shows what it is there for: what the templates leave free, and for a preview, which rests, only what stays
     * free while controls come and go. An area told for a display before this one counts only as far as it lies on it.
     */
    private fun frame(mapView: MapView): Rect {
        val whole = Rect(0, 0, mapView.width, mapView.height)
        return listOfNotNull(visible, stable.takeIf { previewed != null })
            .fold(whole) { area, told -> Rect(area).takeIf { it.intersect(told) } ?: area }
    }

    private fun follow(animate: Boolean) {
        val loaded = map ?: return
        val camera = followingCamera() ?: return
        if (animate) {
            loaded.followTo(camera, FOLLOW_MOVE_MS)
        } else {
            loaded.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
        }
    }

    /** Puts the car in the lower part of the area the templates leave free, so more of the road ahead shows; null when not following. */
    private fun followingCamera(): CameraPosition? {
        val mapView = view?.takeIf { leading }
        val target = navigation?.let { it.rider ?: it.route.points.firstOrNull() }
        if (mapView == null || target == null) return null
        val free = frame(mapView)
        val height = free.height().toDouble()
        return CameraPosition.Builder().target(LatLng(target.latitude, target.longitude))
            .zoom(followZoom).tilt(FOLLOW_TILT_DEGREES).bearing(navigation?.progress?.bearing ?: 0.0)
            .padding(
                free.left.toDouble(),
                free.top + height * FOLLOW_TOP_SHARE,
                (mapView.width - free.right).toDouble(),
                (mapView.height - free.bottom).toDouble()
            )
            .build()
    }

    fun release() = resources.release()

    private companion object {
        const val MIN_ZOOM = 10.0
        const val MAX_ZOOM = 19.0
        const val CAR_ARROW = "car-arrow"

        /** The arrow in the car is half as large again as on the phone. */
        const val CAR_ARROW_SCALE = 1.5f
        const val ZOOM_MOVE_MS = 300
        const val OVERVIEW_MOVE_MS = 600
        const val OVERVIEW_MARGIN_PX = 48

        /** On a very small free area the margins on both sides leave at least half of it to the route. */
        const val LEAST_ROUTE_SHARE = 4
        const val FOLLOW_MOVE_MS = 900

        /** A following map moves almost all the time; more frames only heat the phone. */
        const val MOST_FRAMES = 30
        const val FOLLOW_TILT_DEGREES = 45.0

        /** The car sits below the middle of the free map, so more of the road ahead shows. */
        const val FOLLOW_TOP_SHARE = .4
    }
}

private fun point(p: MapPoint) = Point.fromLngLat(p.longitude, p.latitude)

/**
 * The car on the map: where it is, and its direction of travel by the same rule as on the phone ([Navigation.heading]),
 * which draws it as an arrow instead of a dot. Empty before the first fix and without a navigation.
 */
internal fun carMark(navigation: Navigation?): FeatureCollection = FeatureCollection.fromFeatures(
    listOfNotNull(navigation?.rider).map { rider ->
        Feature.fromGeometry(point(rider)).apply { navigation?.heading?.let { addNumberProperty(HEADING, it) } }
    }.toTypedArray()
)

internal fun carRouteAnchor(symbolIds: Sequence<String>): String? = symbolIds.firstOrNull { it != "stops-dot" }
