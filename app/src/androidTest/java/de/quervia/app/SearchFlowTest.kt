package de.quervia.app

import android.graphics.RectF
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SearchFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun withoutLocation() { ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = NoLocation }
    @After fun locationBack() { ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = null }

    private val station = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Bahnhof", MapPoint(50.7319, 7.0973))
    private val platform = Place("Bonn Hauptbahnhof, Gleis 1", "Zentrum, Bonn", "Bahnsteig", MapPoint(50.7317, 7.0969))
    private val building = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Gebäude", MapPoint(50.7321, 7.0975))
    private val amHofNorth = Place("Am Hof 1", "Altstadt-Nord, Köln", "Adresse", MapPoint(50.9394, 6.9583))
    private val amHofPorz = Place("Am Hof 1", "Porz, Köln", "Adresse", MapPoint(50.8790, 7.0560))

    @Test fun chooseAmbiguousHitsAndSeeTheirRouteOnTheMap() {
        val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) =
                if (query == "Am Hof 1") listOf(amHofNorth, amHofPorz) else listOf(station, platform, building)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 27_400.0, 5_700.0)
            }
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("destinationField").performTextInput("Bonn Hauptbahnhof")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 3 }
            compose.onNodeWithText("Bahnhof · Zentrum, Bonn").assertIsDisplayed()
            compose.onNodeWithText("Bahnsteig · Zentrum, Bonn").assertIsDisplayed()
            compose.onNodeWithText("Gebäude · Zentrum, Bonn").assertIsDisplayed()
            compose.onNodeWithTag("routeDuration").assertDoesNotExist()
            assertEquals(emptyList<Pair<MapPoint, MapPoint>>(), routes.toList())

            compose.onNodeWithText("Bahnsteig · Zentrum, Bonn").performClick()
            // The hit goes straight to the planning, without the place view in between (#228).
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.onNodeWithTag("searchResults").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertTextContains("Bonn Hauptbahnhof, Gleis 1")

            compose.onNodeWithTag("startField").performTextInput("Am Hof 1")
            compose.onNodeWithTag("startFieldSearch").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithText("Adresse · Porz, Köln").assertIsDisplayed()
            compose.onNodeWithText("Adresse · Altstadt-Nord, Köln").performClick()

            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeDistance").assertTextEquals("27,4 km")
            assertEquals(listOf(amHofNorth.point to platform.point), routes.toList())
            // With both points the header names the route (#209).
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Bonn Hauptbahnhof, Gleis 1")
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Am Hof 1")

            val map = AtomicReference<MapLibreMap>()
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
            compose.waitUntil(5_000) { map.get() != null }
            compose.waitUntil(10_000) {
                val shown = AtomicBoolean(false)
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    val bounds = map.get().projection.visibleRegion.latLngBounds
                    val endpointsVisible = listOf(amHofNorth, platform).all { bounds.contains(LatLng(it.point.latitude, it.point.longitude)) }
                    val routeDrawn = map.get().queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), "bicycle-route").isNotEmpty()
                    shown.set(endpointsVisible && routeDrawn)
                }
                shown.get()
            }
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    @Test fun typingShowsSuggestionsWithoutPressingSearchAndPrefersTheShownArea() {
        val asked = Collections.synchronizedList(mutableListOf<Pair<String, MapPoint?>>())
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = search(query, null)
            override suspend fun search(query: String, near: MapPoint?): List<Place> {
                asked += query to near
                return if (query.startsWith("Neum")) listOf(Place("Neumarkt", "Altstadt-Süd, Köln", "Haltestelle", MapPoint(50.9359, 6.9476))) else emptyList()
            }
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("destinationField").performTextInput("Ne")
            compose.onNodeWithTag("searchResults").assertDoesNotExist()
            for (letter in "umar") compose.onNodeWithTag("destinationField").performTextInput(letter.toString())
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Haltestelle · Altstadt-Süd, Köln").assertIsDisplayed()
            compose.onNodeWithTag("destinationField").assertIsFocused()
            // The pause between requests is covered by the view model test; here each typed letter may take longer than it.
            val (query, near) = asked.last()
            assertEquals("Neumar", query)
            assertTrue(asked.none { it.first.length < 3 })
            assertEquals(50.94, near!!.latitude, 0.05)
            assertEquals(6.96, near.longitude, 0.05)
            compose.onNodeWithText("Haltestelle · Altstadt-Süd, Köln").performClick()
            compose.onNodeWithTag("destinationField").assertTextContains("Neumarkt")
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    /**
     * A hit is planned at once (#228); its place stays at hand in a line over the panel, with whether it is open now, and opens the
     * place view with opening hours and contact. Back and its button lead to the planning again.
     */
    @Test fun aHitIsPlannedAtOnceAndItsPlaceStaysAtHandInThePlanning() {
        val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())
        // Around the clock and never: the same on any day the test runs.
        val bakery = Place("Bäckerei Schmitz", "Ehrenfeld, Köln", "Bäckerei", MapPoint(50.9490, 6.9180),
            details = PlaceDetails("24/7", "+49 221 123456", "https://www.baeckerei-schmitz.de", "limited"))
        val closed = Place("Lager Nord", "Nippes, Köln", "Geschäft", MapPoint(50.9650, 6.9530), details = PlaceDetails(openingHours = "Mo-Su off"))
        val address = Place("Am Hof 1", "Altstadt-Nord, Köln", "Adresse", MapPoint(50.9394, 6.9583))
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = if (query == "Am Hof 1") listOf(address) else listOf(bakery, closed)
            override suspend fun place(name: String, point: MapPoint): Place? { asked += name; return null }
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 3_000.0, 600.0)
            }
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("destinationField").performTextInput("Bäckerei")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithText("Bäckerei · Ehrenfeld, Köln").performClick()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertTextContains("Bäckerei Schmitz")
            compose.onNodeWithTag("startField").performTextInput("Lager")
            compose.onNodeWithTag("startFieldSearch").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithText("Geschäft · Nippes, Köln").performClick()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf(closed.point to bakery.point), routes.toList())

            // The line to the place: open now, and the place view with all the hit brought, without asking the search again.
            compose.onNodeWithTag("destinationOpenState", useUnmergedTree = true).assertTextEquals("Geöffnet")
            compose.onNodeWithTag("destinationPlace").assertIsDisplayed().assertHasClickAction().performClick()
            compose.onNodeWithTag("placeName").assertIsDisplayed().assertTextEquals("Bäckerei Schmitz")
            compose.onNodeWithTag("placeKind").assertTextEquals("Bäckerei · Ehrenfeld, Köln")
            compose.onNodeWithTag("openState").assertIsDisplayed().assertTextEquals("Geöffnet")
            compose.onNodeWithTag("openingDay").assertTextContains("Mo–So", substring = true).assertTextContains("24 Stunden", substring = true)
            compose.onNodeWithTag("placeWheelchair").assertTextEquals("Eingeschränkt rollstuhlgerecht")
            compose.onNodeWithTag("placePhone").assertIsDisplayed().assertTextContains("+49 221 123456", substring = true)
            compose.onNodeWithTag("placeWebsite").assertIsDisplayed().assertTextContains("baeckerei-schmitz.de", substring = true)
            compose.onNodeWithTag("placeSource").assertTextEquals("Angaben laut OpenStreetMap, ohne Gewähr.")
            assertEquals(emptyList<String>(), asked.toList())
            // The name stands once, in the sheet; the bar at the top names what is shown (#253, #256).
            compose.onAllNodesWithText("Bäckerei Schmitz").assertCountEquals(1)
            compose.onNodeWithTag("barCaption").assertTextEquals("Ziel der Route")
            // Back returns to the planning, not out of it; so does the sheet's button.
            Espresso.closeSoftKeyboard()
            Espresso.pressBack()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Bäckerei Schmitz")
            compose.onNodeWithTag("destinationPlace").performClick()
            compose.onNodeWithTag("placeRoute").assertTextEquals("Zurück zur Route").performClick()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.onNodeWithTag("routeDuration").assertIsDisplayed()
            // From the planning, the bar names what is shown instead of an empty search field, and the caption does nothing (#256).
            compose.onNodeWithTag("destinationPlace").performClick()
            compose.onNodeWithTag("destinationField").assertDoesNotExist()
            compose.onNodeWithTag("barCaption").assertIsDisplayed().assertTextEquals("Ziel der Route").assertHasNoClickAction()
                .assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.EditableText))
            compose.onNodeWithTag("barCaption").performTouchInput { click() }
            compose.onNodeWithTag("placeView").assertIsDisplayed()
            compose.onNodeWithTag("closePlace").performClick()
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Bäckerei Schmitz")
            assertEquals(listOf(closed.point to bakery.point), routes.toList())

            // Swapped, the destination is closed at any time: the line says it for the arrival, as the only note in the planning
            // (#253), and names the source to TalkBack.
            compose.onNodeWithTag("swapEndpoints").performClick()
            compose.waitUntil(5_000) { routes.size == 2 }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("arrivalNote", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("arrivalNote", useUnmergedTree = true).assertCountEquals(1)
            compose.onNodeWithTag("arrivalNote", useUnmergedTree = true).assertTextContains("Bei Ankunft ", substring = true)
                .assertTextContains(" geschlossen", substring = true)
                .assert(SemanticsMatcher("names the source") { node ->
                    node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.any { it.endsWith("laut OpenStreetMap") } == true
                })
            compose.onNodeWithTag("destinationOpenState", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("routePanel").assert(hasAnyDescendant(hasTestTag("arrivalNote")).not())

            // An address has nothing more to show: no line.
            compose.onNodeWithTag("routeHeader").performClick()
            compose.onNodeWithTag("destinationField").performTextClearance()
            compose.onNodeWithTag("destinationField").performTextInput("Am Hof 1")
            compose.onNodeWithTag("destinationFieldSearch").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Adresse · Altstadt-Nord, Köln").performClick()
            compose.waitUntil(5_000) { routes.size == 3 }
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Am Hof 1")
            compose.onNodeWithTag("destinationPlace").assertDoesNotExist()
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    @Test fun aPlaceTappedOnTheMapOpensThePlaceViewWithWhatTheSearchKnows() {
        val reichard = Place("Café Reichard", "Altstadt-Nord, Köln", "Café", MapPoint(50.9400, 6.9600), details = PlaceDetails(openingHours = "24/7"))
        val asked = Collections.synchronizedList(mutableListOf<Pair<String, MapPoint>>())
        val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        // One place symbol in the middle of the start view (50.94, 6.96), drawn as a circle so the test needs no glyphs.
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{"world":{"type":"geojson","data":{"type":"FeatureCollection","features":[
                {"type":"Feature","geometry":{"type":"Point","coordinates":[6.96,50.94]},"properties":{"name":"Café Reichard","class":"cafe"}}]}}},
                "layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}},
                {"id":"poi","type":"circle","source":"world","paint":{"circle-radius":12,"circle-color":"#c25e14"}}]}"""
            override suspend fun search(query: String) = emptyList<Place>()
            override suspend fun place(name: String, point: MapPoint): Place {
                asked += name to point
                return reichard
            }
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
            }
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            val map = AtomicReference<MapLibreMap>()
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
            compose.waitUntil(5_000) { map.get() != null }
            // The symbol's position on screen, relative to the map view, where the finger goes.
            val symbol = AtomicReference<android.graphics.PointF>()
            compose.waitUntil(10_000) {
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    val at = map.get().projection.toScreenLocation(LatLng(50.94, 6.96))
                    if (map.get().queryRenderedFeatures(at, "poi").isNotEmpty() && at.x in 0f..view.width.toFloat()) symbol.set(at)
                }
                symbol.get() != null
            }
            val before = cameraOf(scenario, map.get())
            compose.onNodeWithTag("map").performTouchInput { click(androidx.compose.ui.geometry.Offset(symbol.get().x, symbol.get().y)) }

            compose.waitUntil(5_000) { compose.onAllNodesWithTag("placeKind").fetchSemanticsNodes().isNotEmpty() }
            // The tapped place is in sight already: the map does not move (#172), and the place is marked where it was.
            compose.assertPlaceMarkedAboveTheSheet(scenario, map.get(), MapPoint(50.94, 6.96))
            assertEquals(before, cameraOf(scenario, map.get()))
            compose.onNodeWithTag("placeName").assertIsDisplayed().assertTextEquals("Café Reichard")
            // The name stands once, in the sheet; the bar at the top is the search field with the way back (#253).
            compose.onAllNodesWithText("Café Reichard").assertCountEquals(1)
            compose.onNodeWithTag("closePlace").assertIsDisplayed()
            compose.onNodeWithTag("placeKind").assertTextEquals("Café · Altstadt-Nord, Köln")
            compose.onNodeWithTag("openState").assertTextEquals("Geöffnet")
            // The sheet's star keeps the place as a favourite and lets it go again (#227).
            val favourite = compose.onNodeWithTag("toggleFavorite")
            favourite.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "kein Favorit")).performClick()
            favourite.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "als Favorit gespeichert"))
            assertTrue(PreferencesDestinationStore(application).load().favorites.any { it.label == "Café Reichard" })
            favourite.performClick()
            assertTrue(PreferencesDestinationStore(application).load().favorites.none { it.label == "Café Reichard" })
            assertEquals("Café Reichard", asked.single().first)
            assertEquals(50.94, asked.single().second.latitude, 0.0001)
            assertEquals(6.96, asked.single().second.longitude, 0.0001)
            // Nothing is chosen by the tap itself.
            assertEquals(emptyList<Pair<MapPoint, MapPoint>>(), routes.toList())
            // The field in the bar opens the search as a list (#253); back from it, the same tap opens the place again.
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.onNodeWithTag("searchList").assertIsDisplayed()
            Espresso.closeSoftKeyboard()
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("searchList").assertDoesNotExist()
            assertEquals(before, cameraOf(scenario, map.get()))
            compose.onNodeWithTag("map").performTouchInput { click(androidx.compose.ui.geometry.Offset(symbol.get().x, symbol.get().y)) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("placeKind").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("placeRoute").assertTextEquals("Route hierhin").performClick()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertTextContains("Café Reichard")
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    /**
     * #300: after a search, a place tapped on the map no longer sits below the old search text: the field stands empty ("Wohin?"),
     * the name stands once, in the sheet (#253). Back from the place returns to the hits of that search, with its text.
     */
    @Test fun aPlaceTappedAfterASearchClearsTheFieldAndBackReturnsToTheHits() {
        val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.94, 6.96))
        val pharmacy = Place("Dom-Apotheke", "Altstadt-Nord, Köln", "Apotheke", MapPoint(50.9420, 6.9570))
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{"world":{"type":"geojson","data":{"type":"FeatureCollection","features":[
                {"type":"Feature","geometry":{"type":"Point","coordinates":[6.96,50.94]},"properties":{"name":"Kölner Dom","class":"place_of_worship"}}]}}},
                "layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}},
                {"id":"poi","type":"circle","source":"world","paint":{"circle-radius":12,"circle-color":"#c25e14"}}]}"""
            override suspend fun search(query: String) = if (query == "Dom") listOf(dom, pharmacy) else emptyList()
            override suspend fun place(name: String, point: MapPoint) = dom.takeIf { name == dom.name }
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        }
        fun field() = compose.onNodeWithTag("destinationField").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("destinationField").performTextInput("Dom")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 2 }
            // Back closes the hits; the field still says what was searched.
            Espresso.closeSoftKeyboard()
            Espresso.pressBack()
            compose.onNodeWithTag("searchList").assertDoesNotExist()
            assertEquals("Dom", field())
            // The field opened again (as a real keyboard's back leaves it focused) shows the saved destinations, not the hits; the
            // arrow closes that too. The field still names the search, and the map is free to tap.
            compose.onNodeWithTag("destinationField").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("closeSearch").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("searchResult").assertCountEquals(0)
            Espresso.closeSoftKeyboard()
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("searchList").assertDoesNotExist()
            assertEquals("Dom", field())

            val map = AtomicReference<MapLibreMap>()
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
            compose.waitUntil(5_000) { map.get() != null }
            val symbol = AtomicReference<android.graphics.PointF>()
            compose.waitUntil(10_000) {
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    val at = map.get().projection.toScreenLocation(LatLng(50.94, 6.96))
                    if (map.get().queryRenderedFeatures(at, "poi").isNotEmpty() && at.x in 0f..view.width.toFloat()) symbol.set(at)
                }
                symbol.get() != null
            }
            compose.onNodeWithTag("map").performTouchInput { click(androidx.compose.ui.geometry.Offset(symbol.get().x, symbol.get().y)) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("placeKind").fetchSemanticsNodes().isNotEmpty() }

            // The place: the old "Dom" is gone from the field, which asks "Wohin?" again; the name stands once, in the sheet.
            compose.onNodeWithTag("placeName").assertIsDisplayed().assertTextEquals("Kölner Dom")
            assertEquals("", field())
            compose.onNodeWithTag("destinationField").assertTextContains("Wohin?")
            compose.onAllNodesWithText("Kölner Dom").assertCountEquals(1)

            // Back returns to the hits for "Dom", with the search text.
            Espresso.closeSoftKeyboard()
            Espresso.pressBack()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithText("Apotheke · Altstadt-Nord, Köln").assertIsDisplayed()
            assertEquals("Dom", field())
            // And back once more closes them, as ever.
            Espresso.pressBack()
            compose.onNodeWithTag("searchList").assertDoesNotExist()
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    /**
     * The search is a list over the screen (#226): each hit with kind and place, and on the right its distance as the crow flies
     * from the own position; without a position the distance is left out. Back returns to the map.
     */
    @Test fun hitsShowTheirDistanceOnlyWithAnOwnPosition() {
        val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))
        val bonn = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Bahnhof", MapPoint(50.7319, 7.0973), station = true)
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = listOf(dom, bonn)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        }
        val neumarkt = LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 5f, approximate = false)
        fun searchDom() {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("searchList").assertIsDisplayed()
            compose.onNodeWithTag("destinationField").performTextInput("Dom")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            compose.onNodeWithTag("modeSwitch").assertDoesNotExist()
        }
        try {
            application.testLocation = object : LocationSource {
                override fun access() = LocationAccess.PRECISE
                override suspend fun currentFix() = neumarkt
            }
            var scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                searchDom()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchDistance", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
                val hits = compose.onAllNodesWithTag("searchResult")
                hits[0].assertTextContains("Kölner Dom").assertTextContains("Kirche · Altstadt-Nord, Köln").assertTextContains("950 m")
                hits[1].assertTextContains("Bonn Hauptbahnhof").assertTextContains("Bahnhof · Zentrum, Bonn").assertTextContains("24,9 km")
                Espresso.closeSoftKeyboard()
                Espresso.pressBack()
                compose.onNodeWithTag("searchList").assertDoesNotExist()
                compose.onNodeWithTag("map").assertIsDisplayed()
            } finally {
                scenario.close()
            }

            application.testLocation = NoLocation
            scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                searchDom()
                compose.onAllNodesWithTag("searchDistance", useUnmergedTree = true).assertCountEquals(0)
                compose.onAllNodesWithTag("searchResult")[0].assertTextContains("Kirche · Altstadt-Nord, Köln")
            } finally {
                scenario.close()
            }
        } finally {
            application.testService = null
            application.testLocation = null
        }
    }

    /** Back closes what is open over the map, one step at a time, and only then leaves the app (#179). */
    @Test fun backClosesTheHitsAndTheSavedDestinationsInsteadOfLeavingTheApp() {
        val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))
        val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = listOf(dom)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
            }
        }
        // A saved destination, so the search shows it in its list (#226).
        val store = PreferencesDestinationStore(application)
        store.save(SavedDestinations(favorites = listOf(Endpoint(MapPoint(50.7320, 7.0968), "Bonn Hbf", station = true))))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        // Espresso.pressBack() fails the test with NoActivityResumedException if back leaves the app.
        fun back() {
            Espresso.closeSoftKeyboard()
            Espresso.pressBack()
            compose.waitForIdle()
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            // As in the report: typed, the suggestions are open, no destination chosen yet.
            compose.onNodeWithTag("destinationField").performTextInput("Dom")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            back()
            compose.onNodeWithTag("searchResults").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertIsDisplayed()
            compose.onNodeWithTag("startField").assertDoesNotExist()

            // The field opens the search as a list with the saved destinations (#226); back returns to the map.
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("savedList").assertIsDisplayed()
            compose.onNodeWithTag("favorite").assertTextContains("Bonn Hbf")
            back()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            compose.onNodeWithTag("searchList").assertDoesNotExist()

            // With a destination, back from the hits for the start keeps it; the next back closes the planning as before.
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Kirche · Altstadt-Nord, Köln").performClick()
            compose.onNodeWithTag("destinationField").assertTextContains("Kölner Dom")
            compose.onNodeWithTag("startField").performTextInput("Dom")
            compose.onNodeWithTag("startFieldSearch").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            back()
            compose.onNodeWithTag("searchResults").assertDoesNotExist()
            compose.onNodeWithTag("startField").assertIsDisplayed()
            compose.onNodeWithTag("destinationField").assertTextContains("Kölner Dom")
            assertEquals(emptyList<Pair<MapPoint, MapPoint>>(), routes.toList())
            back()
            compose.onNodeWithTag("startField").assertDoesNotExist()
            compose.onNodeWithTag("closeRoute").assertDoesNotExist()
        } finally {
            scenario.close()
            application.testService = null
            store.save(SavedDestinations())
        }
    }

    /**
     * Back closes the search with a hardware keyboard too (#305). Off touch mode Android handed the focus that the field let go of
     * straight back to it; the focus opened the search with the saved destinations again, so back only opened and closed the
     * keyboard and the map never came back. Enter on such a keyboard leaves touch mode, as on the emulator in the report.
     */
    @Test fun backClosesTheSearchOffTouchModeToo() {
        val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = listOf(dom)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        }
        val store = PreferencesDestinationStore(application)
        store.save(SavedDestinations(favorites = listOf(Endpoint(MapPoint(50.7320, 7.0968), "Bonn Hbf", station = true))))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        fun inTouchMode(): Boolean {
            var touch = true
            scenario.onActivity { touch = it.window.decorView.isInTouchMode }
            return touch
        }
        fun back() {
            Espresso.pressBack()
            compose.waitForIdle()
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("savedList").assertIsDisplayed()
            compose.onNodeWithTag("destinationField").performTextInput("Dom")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            assertFalse("Enter on a keyboard leaves touch mode", inTouchMode())
            // With the keyboard down, so back is not used up closing it; the field keeps its focus, as after the keyboard's search key.
            Espresso.closeSoftKeyboard()
            assertFalse("still off touch mode with the keyboard down", inTouchMode())
            compose.onNodeWithTag("destinationField").assertIsFocused()
            compose.onNodeWithTag("searchList").assertIsDisplayed()

            // Back closes the hits and the search with them: the field lets go of the focus for good (it would open the keyboard and
            // the saved destinations again), and the map is back with the row at the thumb.
            back()
            assertFalse("back by key keeps the device off touch mode", inTouchMode())
            compose.onNodeWithTag("searchList").assertDoesNotExist()
            compose.onNodeWithTag("closeSearch").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertIsNotFocused()
            compose.onNodeWithTag("savedRow").assertIsDisplayed()
            compose.onNodeWithTag("map").assertIsDisplayed()
        } finally {
            scenario.close()
            application.testService = null
            store.save(SavedDestinations())
            instrumentation.setInTouchMode(true)
        }
    }

    /** A hit goes straight to the planning (#228); without a start yet the map moves to the destination as it did to the place. */
    @Test fun aHitFromTheSearchMovesTheMapToTheDestinationOnceAndMarksIt() {
        // Far outside the start view over Cologne, as the bakery in Neuehrenfeld was from the Neumarkt in #172.
        val bakery = Place("Bäckerei Kraus", "Zentrum, Bonn", "Bäckerei", MapPoint(50.7340, 7.0990), details = PlaceDetails(openingHours = "24/7"))
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = listOf(bakery)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = compose.loadedMap(scenario)
            compose.onNodeWithTag("destinationField").performTextInput("Bäckerei Kraus")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            // The hits alone do not move the map.
            compose.waitForStillCamera(scenario, map)
            assertEquals(50.94, cameraOf(scenario, map).target!!.latitude, .01)
            compose.onNodeWithText("Bäckerei · Zentrum, Bonn").performClick()
            compose.onNodeWithTag("placeView").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertTextContains("Bäckerei Kraus")

            compose.assertDestinationOnFreeMap(scenario, map, bakery.point)
            val shown = cameraOf(scenario, map)
            assertTrue("zoomed in to the streets", shown.zoom >= 15.0)
            val shownCenter = mapCenterOf(scenario, map)

            // A rotation or design change rebuilds the activity: the destination stays, the map does not jump.
            scenario.recreate()
            val restored = compose.loadedMap(scenario)
            compose.onNodeWithTag("destinationField").assertTextContains("Bäckerei Kraus")
            compose.assertDestinationOnFreeMap(scenario, restored, bakery.point)
            // Compared by the middle of the map, not the place's pixels: after ActivityScenario.recreate() the window is
            // laid out inside the system bars, unlike after a real design change, so the map view is shorter.
            val offset = offsetFromMapCenter(scenario, restored, shownCenter)
            assertEquals(0f, offset.x, 3f)
            assertEquals(0f, offset.y, 3f)
            assertEquals(shown.zoom, cameraOf(scenario, restored).zoom, .001)

            // Moved away by hand, the map stays there after the next rebuild; the move to the place ran once.
            compose.runOnIdle { restored.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(50.94, 6.96), 13.0)) }
            scenario.recreate()
            val third = compose.loadedMap(scenario)
            compose.onNodeWithTag("destinationField").assertTextContains("Bäckerei Kraus")
            compose.waitForStillCamera(scenario, third)
            val moved = mapCenterOf(scenario, third)
            assertEquals(50.94, moved.latitude, .0005)
            assertEquals(6.96, moved.longitude, .0005)
            assertEquals(13.0, cameraOf(scenario, third).zoom, .001)
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    @Test fun aHitFromTheSearchOnAMapOfTheWholeCountryZoomsInToTheDestination() {
        val bakery = Place("Bäckerei Kraus", "Zentrum, Bonn", "Bäckerei", MapPoint(50.7340, 7.0990))
        val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = listOf(bakery)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = compose.loadedMap(scenario)
            // Zoomed out to the whole country, as a fresh start can show it (#219), with Bonn a tenth of the map below its middle:
            // on free map between the fields and the controls, where the map used to leave it as a dot.
            compose.runOnIdle { map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(bakery.point.latitude, bakery.point.longitude), 5.0)) }
            scenario.onActivity { activity ->
                val view = findMapView(activity.window.decorView)!!
                val above = map.projection.fromScreenLocation(android.graphics.PointF(view.width / 2f, view.height * .4f))
                map.moveCamera(CameraUpdateFactory.newLatLng(above))
            }
            compose.onNodeWithTag("destinationField").performTextInput("Bäckerei Kraus")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Bäckerei · Zentrum, Bonn").performClick()
            compose.onNodeWithTag("destinationField").assertTextContains("Bäckerei Kraus")
            compose.assertDestinationOnFreeMap(scenario, map, bakery.point)
            val zoom = cameraOf(scenario, map).zoom
            assertTrue("zoomed in to the streets, not $zoom", zoom >= 15.0)
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    private fun cameraOf(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): CameraPosition {
        val position = AtomicReference<CameraPosition>()
        scenario.onActivity { position.set(map.cameraPosition) }
        return position.get()
    }

    private fun mapCenterOf(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): LatLng {
        val center = AtomicReference<LatLng>()
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            center.set(map.projection.fromScreenLocation(android.graphics.PointF(view.width / 2f, view.height / 2f)))
        }
        return center.get()
    }

    private fun offsetFromMapCenter(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: LatLng): android.graphics.PointF {
        val offset = AtomicReference<android.graphics.PointF>()
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            val at = map.projection.toScreenLocation(point)
            offset.set(android.graphics.PointF(at.x - view.width / 2f, at.y - view.height / 2f))
        }
        return offset.get()
    }

    private fun renderedPlaces(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): Int {
        val count = java.util.concurrent.atomic.AtomicInteger()
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            count.set(map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), "place").size)
        }
        return count.get()
    }

    /**
     * Once the camera stands still, the destination [point] is drawn on free map (#228): below the fields and the chip row, above
     * the map attribution and the button to the own position.
     */
    private fun ComposeTestRule.assertDestinationOnFreeMap(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint) {
        waitForStillCamera(scenario, map)
        // Across (#264) the fields and their chips stand in the column beside the map; there the status bar is its top edge.
        val top = if (besideColumn() != null) statusBarBottom(scenario) else onNodeWithTag("useLocation").fetchSemanticsNode().boundsInWindow.bottom
        val bottom = minOf(onNodeWithText(MAP_ATTRIBUTION).fetchSemanticsNode().boundsInWindow.top,
            onNodeWithTag("centerOnPosition").fetchSemanticsNode().boundsInWindow.top)
        val drawn = AtomicBoolean(false)
        val inWindow = AtomicReference<Float>()
        val radius = AtomicReference<Float>()
        waitUntil(5_000) {
            scenario.onActivity { activity ->
                val view = findMapView(activity.window.decorView)!!
                val origin = IntArray(2).also(view::getLocationInWindow)
                val at = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
                inWindow.set(origin[1] + at.y)
                // The destination's dot is 7 dp around the point, with its ring.
                radius.set(9 * activity.resources.displayMetrics.density)
                drawn.set(at.x in 0f..view.width.toFloat() && map.queryRenderedFeatures(at, "endpoints").isNotEmpty())
            }
            drawn.get()
        }
        assertTrue("Ziel oben ${inWindow.get()} unter den Feldern bis $top", inWindow.get() - radius.get() >= top)
        assertTrue("Ziel unten ${inWindow.get()} unter Hinweis/Standortknopf ab $bottom", inWindow.get() + radius.get() <= bottom)
    }

    /**
     * Once the camera stands still, [point] is drawn with the place mark on free map: below the bar at the top, above the place
     * sheet (#227), the map attribution and the button to the own position. Returns where it lies in the map view.
     */
    private fun ComposeTestRule.assertPlaceMarkedAboveTheSheet(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint): android.graphics.PointF {
        waitForStillCamera(scenario, map)
        waitUntil(5_000) { renderedPlaces(scenario, map) == 1 }
        // Across (#264) bar and sheet stand in the column beside the map: the map's own top is the status bar, its bottom the controls.
        val across = besideColumn() != null
        val barEnd = if (across) statusBarBottom(scenario) else onNodeWithTag("startSearchBar").fetchSemanticsNode().boundsInWindow.bottom
        val controlsTop = minOf(onNodeWithText(MAP_ATTRIBUTION).fetchSemanticsNode().boundsInWindow.top,
            onNodeWithTag("centerOnPosition").fetchSemanticsNode().boundsInWindow.top,
            if (across) Float.MAX_VALUE else onNodeWithTag("placeView").fetchSemanticsNode().boundsInWindow.top)
        val screen = AtomicReference<android.graphics.PointF>()
        val inWindow = AtomicReference<Float>()
        val radius = AtomicReference<Float>()
        val marked = AtomicBoolean(false)
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            val origin = IntArray(2).also(view::getLocationInWindow)
            val at = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
            screen.set(at)
            inWindow.set(origin[1] + at.y)
            // The mark's halo is 18 dp around the point.
            radius.set(18 * activity.resources.displayMetrics.density)
            marked.set(map.queryRenderedFeatures(at, "place").isNotEmpty() && at.x in 0f..view.width.toFloat())
        }
        val problems = listOfNotNull(
            "nicht markiert bei ${screen.get()}".takeIf { !marked.get() },
            "oben ${inWindow.get() - radius.get()} unter der Leiste bis $barEnd".takeIf { inWindow.get() - radius.get() < barEnd },
            "unten ${inWindow.get() + radius.get()} unter Tafel/Hinweis/Standortknopf ab $controlsTop".takeIf { inWindow.get() + radius.get() > controlsTop },
        )
        if (problems.isNotEmpty()) fail("Ort nicht frei sichtbar: " + problems.joinToString("; "))
        return screen.get()
    }

    private fun findMapView(view: View): MapView? {
        if (view is MapView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findMapView(view.getChildAt(i))?.let { return it }
        }
        return null
    }
}
