package de.quervia.app

import android.graphics.Bitmap
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.HttpPlanningService
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.data.validateEndpoint
import de.quervia.app.map.ENDPOINTS_ROOM
import de.quervia.app.map.FOUNTAIN_WORDS
import de.quervia.app.map.LABEL
import de.quervia.app.map.RIDER_ROOM
import de.quervia.app.map.STOP_LAYERS
import de.quervia.app.map.WORLD_LAYERS
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.geojson.Feature

/**
 * Only against a release with the whole world (instrumentation argument worldTiles=true): every continent shows a
 * labelled map from the own endpoint. Screenshots land in the app's external files folder for the evidence.
 */
@RunWith(AndroidJUnit4::class)
class WorldMapTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun withoutLocation() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = NoLocation
    }

    @After fun locationBack() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = null
    }

    private val labelLayers =
        arrayOf(
            "road-labels",
            "water-labels",
            "place-labels-local",
            "place-labels-district",
            "place-labels",
            "state-labels",
            "country-labels"
        )
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val places = listOf(
        "koeln" to (LatLng(50.94, 6.96) to 11.0),
        "tokio" to (LatLng(35.68, 139.69) to 10.0),
        "new-york" to (LatLng(40.71, -74.0) to 11.0),
        "rio" to (LatLng(-22.91, -43.17) to 10.0),
        "kairo" to (LatLng(30.04, 31.24) to 10.0),
        "moskau" to (LatLng(55.755, 37.62) to 14.0),
        "welt" to (LatLng(30.0, 10.0) to 1.5)
    )

    @Test fun everyContinentShowsALabelledMapFromTheOwnEndpoint() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("worldTiles") == "true")
        val hosts = Collections.synchronizedSet(mutableSetOf<String>())
        val statuses = Collections.synchronizedList(mutableListOf<Int>())
        HttpRequestUtil.setOkHttpClient(
            OkHttpClient.Builder().addInterceptor { chain ->
                chain.request().url.let { hosts += "${it.host}:${it.port}" }
                chain.proceed(chain.request()).also { statuses += it.code }
            }.build()
        )
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "world-map").apply {
            deleteRecursively()
            mkdirs()
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            val map = AtomicReference<MapLibreMap>()
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
            compose.waitUntil(5_000) { map.get() != null }
            val unreadable = mutableMapOf<String, List<String>>()
            for ((name, camera) in places) {
                val centerTile = tileAt(camera.first, camera.second)
                val rendererReachedCamera = AtomicBoolean(false)
                val idle = CountDownLatch(1)
                // An idle can still come from a frame rendered before the move; only the renderer requesting the tile
                // under the new center proves the frames that follow show this camera.
                val tileListener = MapView.OnTileActionListener { _, x, y, z, _, _, _ ->
                    if (Triple(x, y, z) == centerTile) rendererReachedCamera.set(true)
                }
                val idleListener = MapView.OnDidBecomeIdleListener { if (rendererReachedCamera.get()) idle.countDown() }
                scenario.onActivity { activity ->
                    findMapView(activity.window.decorView)!!.apply {
                        addOnTileActionListener(tileListener)
                        addOnDidBecomeIdleListener(idleListener)
                    }
                    map.get().moveCamera(CameraUpdateFactory.newLatLngZoom(camera.first, camera.second))
                }
                assertTrue("$name: map did not finish loading tile $centerTile", idle.await(30, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                File(
                    folder,
                    "$name.png"
                ).outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    view.removeOnTileActionListener(tileListener)
                    view.removeOnDidBecomeIdleListener(idleListener)
                    val labels = map.get().queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), *labelLayers)
                    if (labels.isEmpty()) unreadable[name] = listOf("no labels at all")
                    labels.filter { feature -> latinName(feature)?.all(::hasGlyph) != true }
                        .map { it.getStringProperty("name") ?: it.properties().toString() }
                        .takeIf { it.isNotEmpty() }?.let { unreadable[name] = it }
                }
            }
            assertEquals("missing labels or labels without bundled glyphs", emptyMap<String, List<String>>(), unreadable)
            assertEquals("tile requests slowed down by the rate limiter", 0, statuses.count { it == 429 })
            println("WorldMapTest: ${statuses.size} tile requests, statuses ${statuses.groupingBy { it }.eachCount()}")
            assertEquals(
                setOf(
                    validateEndpoint(BuildConfig.DEFAULT_ENDPOINT).substringAfter("://").let {
                        if (':' in it) it else "$it:443"
                    }
                ),
                hosts.toSet()
            )
        } finally {
            scenario.close()
            HttpRequestUtil.setOkHttpClient(null)
        }
    }

    /**
     * On the real map the start (the own position) and the destination of Köln–Bonn no longer lie on the names of their towns;
     * the names move beside them or yield. Upright in the strip above the connections, on the bicycle's large map, and across.
     */
    @Test fun startAndDestinationKeepTheNamesOfTheirTownsReadable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("worldTiles") == "true")
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        // Public places, no personal position.
        val neumarkt = MapPoint(50.9359, 6.9476)
        val bonn = Place("Bonn Hauptbahnhof", "Bonn", "Bahnhof", MapPoint(50.7320, 7.0972))
        val zone = java.time.ZoneId.of("Europe/Berlin")
        fun at(hour: Int, minute: Int) = java.time.LocalDateTime.of(2026, 11, 18, hour, minute).atZone(zone).toInstant()
        val ride = TransitConnection(
            at(8, 20),
            at(8, 48),
            listOf(
                TransitLeg(
                    "RAIL", "RE5", null, null, "Koblenz Hbf", TransitStop("Köln Hbf", null), TransitStop("Bonn Hbf", null),
                    at(8, 20), at(8, 48), 30_000.0, listOf(neumarkt, MapPoint(50.8300, 7.0400), bonn.point)
                )
            )
        )
        val fix = LocationOutcome.Fix(neumarkt, 10f, false)
        val world = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        application.testClock = { java.time.LocalDateTime.of(2026, 11, 18, 8, 0).atZone(zone) }
        application.testService = object : PlanningService {
            // The real map from the own endpoint; only the answers to search and planning are fixed.
            override val mapStyle = world.mapStyle
            override suspend fun search(query: String) = listOf(bonn)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 31_000.0, 6_900.0)
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ) = listOf(ride)
        }
        application.testLocation = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = fix
            override fun fixes(): kotlinx.coroutines.flow.Flow<LocationOutcome> = kotlinx.coroutines.flow.flowOf(fix)
        }
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "endpoint-labels").apply {
            deleteRecursively()
            mkdirs()
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            var map = compose.loadedMap(scenario)
            compose.onNodeWithTag("destinationField").performTextInput("Bonn Hauptbahnhof")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("searchResult")[0].performClick()
            compose.waitUntil(
                5_000
            ) { compose.onAllNodesWithTag("modeTransitDuration", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            val problems = mutableListOf<String>()
            for (across in listOf(false, true)) {
                if (across) {
                    scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                    compose.waitUntil(10_000) {
                        val size = AtomicReference<IntArray>()
                        scenario.onActivity { size.set(intArrayOf(it.window.decorView.width, it.window.decorView.height)) }
                        size.get()[0] > size.get()[1]
                    }
                    map = compose.loadedMap(scenario)
                }
                for (mode in listOf("modeTransit", "modeBicycle")) {
                    compose.onNodeWithTag(mode).performClick()
                    val name = "${if (across) "quer" else "hoch"}-$mode"
                    awaitRenderedLabels(scenario, map, name)
                    File(
                        folder,
                        "$name.png"
                    ).outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
                    scenario.onActivity { activity ->
                        val view = findMapView(activity.window.decorView)!!
                        val dp = activity.resources.displayMetrics.density
                        val shown = map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), *townLayers)
                            .mapNotNull { it.getStringProperty("name:de") ?: it.getStringProperty("name") }
                        if (shown.isEmpty()) problems += "$name: keine Ortsnamen auf der Karte"
                        // The route lies below every name of the map, so it cuts no letters out of them; start, destination and the own
                        // position with the room they keep lie above all of them.
                        val order = map.style!!.layers.map { it.id }
                        val firstName =
                            map.style!!.layers.indexOfFirst { it is org.maplibre.android.style.layers.SymbolLayer && it.id in worldNames }
                        for (id in listOf(
                            "route-casing",
                            "bicycle-route",
                            "walk-route",
                            "transfer-casing",
                            "transfer",
                            "transfer-stop",
                            "ride-stops"
                        )) {
                            if (order.indexOf(
                                    id
                                ) !in 0 until firstName
                            ) {
                                problems += "$name: $id liegt nicht unter den Namen (Ebene ${order.indexOf(
                                    id
                                )}, Namen ab $firstName)"
                            }
                        }
                        for (id in listOf("endpoints", "rider", ENDPOINTS_ROOM, RIDER_ROOM)) {
                            if (order.indexOf(id) < order.indexOf("stops-near")) problems += "$name: $id liegt unter den Namen"
                        }
                        for (point in listOf(neumarkt, bonn.point)) {
                            val screen = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
                            // The own position's dot with its edge reaches 12 dp around its middle, the destination's 10 dp.
                            val dot = RectF(screen.x - 12 * dp, screen.y - 12 * dp, screen.x + 12 * dp, screen.y + 12 * dp)
                            val covered = map.queryRenderedFeatures(
                                dot,
                                *townLayers
                            ).mapNotNull { it.getStringProperty("name:de") ?: it.getStringProperty("name") }
                            if (covered.isNotEmpty()) problems += "$name: Punkt $point liegt auf $covered (gezeigt: $shown)"
                        }
                    }
                }
            }
            assertEquals("Start oder Ziel verdecken Ortsnamen", emptyList<String>(), problems)
        } finally {
            scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            scenario.close()
            application.testService = null
            application.testClock = null
        }
    }

    /**
     * On the real map: the start map around Köln Neumarkt names no fountain in the blue of water; close up at the Dom the
     * fountains are named in grey. At Bonn's bus station the masts named by their platform are one stop on the map.
     */
    @Test fun fountainsComeLateInGreyAndABusStationIsOneStop() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("worldTiles") == "true")
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        // Public places, no personal position.
        val neumarkt = MapPoint(50.9359, 6.9476)
        val fix = LocationOutcome.Fix(neumarkt, 10f, false)
        application.testLocation = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = fix
            override fun fixes(): kotlinx.coroutines.flow.Flow<LocationOutcome> = kotlinx.coroutines.flow.flowOf(fix)
        }
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "map-quiet").apply {
            deleteRecursively()
            mkdirs()
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        fun names(map: MapLibreMap, vararg layers: String): List<String> {
            val found = AtomicReference<List<String>>()
            scenario.onActivity { activity ->
                val view = findMapView(activity.window.decorView)!!
                found.set(
                    map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), *layers)
                        .mapNotNull { runCatching { it.getStringProperty("name") }.getOrNull() }
                )
            }
            return found.get()
        }
        fun show(map: MapLibreMap, name: String, at: LatLng, zoom: Double) {
            scenario.onActivity { map.moveCamera(CameraUpdateFactory.newLatLngZoom(at, zoom)) }
            awaitRenderedLabels(scenario, map, name)
            File(
                folder,
                "$name.png"
            ).outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        try {
            val map = compose.loadedMap(scenario)
            // The start map with its ring, as the app opens it on the own position.
            compose.waitUntil(15_000) { names(map, "stops-near").isNotEmpty() }
            awaitRenderedLabels(scenario, map, "start")
            File(
                folder,
                "start.png"
            ).outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
            val water = names(map, "water-labels", "fountain-labels")
            assertTrue(
                "Brunnen auf der Startkarte bei Zoom ${map.cameraPosition.zoom}: $water",
                water.none { word ->
                    FOUNTAIN_WORDS.any {
                        it in word.lowercase()
                    }
                }
            )

            // Close up at the Dom the Domfontäne and its neighbours are named, in the grey layer.
            show(map, "dom-nah", LatLng(50.9413, 6.9580), 17.5)
            val fountains = names(map, "fountain-labels")
            assertTrue("keine Brunnennamen nah am Dom", fountains.isNotEmpty())
            assertTrue(
                "Brunnen in Blau: ${names(map, "water-labels")}",
                names(map, "water-labels").none { word ->
                    FOUNTAIN_WORDS.any {
                        it in word.lowercase()
                    }
                }
            )

            // Bonn's bus station: one point for all its platforms.
            val zob = LatLng(50.7320, 7.0995)
            show(map, "bonn-zob", zob, 15.5)
            // Named as on the map (name:de), so the tram stop „Hauptbahnhof“ beside it stays apart; the station's own name joins the
            // bus station's masts, which share it.
            fun busStation(): List<String> {
                val found = AtomicReference<List<String>>()
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    found.set(
                        map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), *STOP_LAYERS.toTypedArray())
                            .mapNotNull {
                                runCatching {
                                    it.getStringProperty(
                                        "name:de"
                                    )
                                }.getOrNull()
                            }.filter { it.startsWith("Bonn Hauptbahnhof") }
                    )
                }
                return found.get()
            }
            // The masts are gathered once the map stands still; the points follow in the next frame.
            runCatching { compose.waitUntil(10_000) { busStation().size == 1 } }
            val station = busStation()
            File(folder, "bonn-zob.png").outputStream().use {
                instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            assertEquals("Punkte des Bonner Hauptbahnhofs: $station", 1, station.size)
        } finally {
            scenario.close()
        }
    }

    private val townLayers = arrayOf("place-labels", "place-labels-district")

    /** The symbol layers of the map itself, from [WORLD_LAYERS]. */
    private val worldNames = org.json.JSONArray(WORLD_LAYERS.replace("LABEL", LABEL)).let { layers ->
        (0 until layers.length()).map {
            layers.getJSONObject(
                it
            )
        }.filter { it.getString("type") == "symbol" }.map { it.getString("id") }.toSet()
    }

    /** Waits until the camera stands still and the map has drawn every tile of it, so the names are placed for good. */
    private fun awaitRenderedLabels(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, name: String) {
        compose.waitForStillCamera(scenario, map)
        val idle = CountDownLatch(1)
        val listener = MapView.OnDidBecomeIdleListener { idle.countDown() }
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            view.addOnDidBecomeIdleListener(listener)
            // A map already idle reports it only after the next frame.
            view.invalidate()
            map.triggerRepaint()
        }
        try {
            assertTrue("$name: Karte nicht fertig geladen", idle.await(30, TimeUnit.SECONDS))
        } finally {
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.removeOnDidBecomeIdleListener(listener) }
        }
        instrumentation.waitForIdleSync()
    }

    private fun latinName(feature: Feature) = listOf("name:de", "name:latin").firstNotNullOfOrNull { key ->
        feature.getStringProperty(key)?.takeIf { it.isNotBlank() }
    }

    /** The world source has 512 px vector tiles, so MapLibre covers a camera zoom with tiles of its floor. */
    private fun tileAt(center: LatLng, zoom: Double): Triple<Int, Int, Int> {
        val z = floor(zoom).toInt()
        val n = 1 shl z
        val latitude = Math.toRadians(center.latitude)
        val x = floor((center.longitude + 180) / 360 * n).toInt()
        val y = floor((1 - ln(tan(latitude) + 1 / cos(latitude)) / PI) / 2 * n).toInt()
        return Triple(x, y, z)
    }

    private fun hasGlyph(char: Char) = char.code < 0x300 || char.code in 0x1E00..0x1EFF || char.code in 0x2000..0x20FF

    private fun findMapView(view: View): MapView? {
        if (view is MapView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findMapView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
