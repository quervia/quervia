package de.quervia.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CAR_ROUTE
import de.quervia.app.data.Place
import de.quervia.app.data.PlaceDetails
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.data.WALK_TOO_FAR
import de.quervia.app.data.notPlannable
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule

/** The switch's fields in their order, where the service plans ways on foot. */
internal val MODE_FIELDS = listOf("modeTransit", "modeBicycle", "modeWalk", "modeCar")

/** Waits until the field [tag] of the switch shows [text] below its name. */
internal fun ComposeTestRule.waitForDuration(tag: String, text: String) = waitUntil(5_000) {
    onAllNodes(hasTestTag("${tag}Duration") and hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
}

/**
 * What the tests of the header and the switch share, on the device and on the JVM: a trip from Bonn UN Campus to Köln Zoo whose
 * modes answer when the test lets them. Only the planning boundary is fixed.
 */
internal abstract class ModeSwitchTestBase {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    protected val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    protected val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    protected val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))

    // A place with opening hours, open all the time: the header of the column says nothing about them.
    protected val cafe = Place(
        "Café Flora",
        "Riehl, Köln",
        "Café",
        MapPoint(50.9585, 6.9720),
        details = PlaceDetails(openingHours = "24/7")
    )

    @Volatile protected var regionalOffered = false
    private fun at(hour: Int, minute: Int): Instant = LocalDateTime.of(2026, 11, 18, hour, minute).atZone(PlanningZone).toInstant()

    // 45 minutes by tram.
    private val connection = TransitConnection(
        at(8, 20),
        at(9, 5),
        listOf(
            TransitLeg("TRAM", "16", null, null, null, null, null, at(8, 20), at(9, 5), 27_000.0, listOf(bonn.point, zoo.point))
        )
    )

    @Volatile private var transitAnswer = listOf(connection)

    // Ten trams every ten minutes from 08:00, north to south, three at a time and more with "Später"; each tells itself apart by its times.
    private val manyConnections = (0 until 10).map { i ->
        val departure = at(8, 0).plusSeconds(600L * i)
        val arrival = departure.plusSeconds(45 * 60)
        TransitConnection(
            departure,
            arrival,
            listOf(
                TransitLeg(
                    "TRAM", "16", null, null, "Köln Sebastianstr.",
                    TransitStop(
                        "Bonn UN Campus",
                        null
                    ),
                    TransitStop("Köln Zoo/Flora", null),
                    departure, arrival, 27_000.0, listOf(bonn.point, MapPoint(50.8300, 7.0400), zoo.point)
                )
            )
        )
    }

    protected val bicycleGate = CompletableDeferred<Unit>()
    protected val transitGate = CompletableDeferred<Unit>()
    protected val carGate = CompletableDeferred<Unit>()
    protected val walkGate = CompletableDeferred<Unit>()
    private val gates = listOf(bicycleGate, transitGate, carGate, walkGate)
    protected val bicycles = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())
    protected val transits = AtomicInteger()
    protected val cars = AtomicInteger()
    protected val walks = AtomicInteger()

    // The gateway's answer for a destination its roads do not reach.
    protected val carRefusal = notPlannable(
        JSONObject("""{"error": "outside_area", "points": ["destination"], "area": "Deutschland"}"""),
        PlanningException(NO_CAR_ROUTE),
        "Autorouten planen"
    )

    @Before fun setUp() {
        application.testLocation = NoLocation
        application.testClock = { LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone) }
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun dataStatus() = DataStatus(
                false, "r", null, null, null, null, planningArea = "Deutschland", carArea = "Deutschland",
                regionalOnly = regionalOffered, walk = true
            )
            override suspend fun search(query: String) = listOf(
                when {
                    query.startsWith("Bonn") -> bonn
                    query.startsWith("Café") -> cafe
                    else -> zoo
                }
            )
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                bicycles += start to destination
                bicycleGate.await()
                // 20 minutes.
                return BicycleRoute(listOf(start, destination), 4_800.0, 1_200.0)
            }
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                transits.incrementAndGet()
                transitGate.await()
                // The many trams answer like a timetable: from the asked time on, so "Später" pages through them.
                return if (transitAnswer === manyConnections) {
                    transitAnswer.filter {
                        !it.departure.isBefore(
                            time.toInstant()
                        )
                    }
                } else {
                    transitAnswer
                }
            }
            override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                cars.incrementAndGet()
                carGate.await()
                throw carRefusal
            }

            // About 27 km, more than the service walks.
            override suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                walks.incrementAndGet()
                walkGate.await()
                throw PlanningException(WALK_TOO_FAR, Recovery.CHANGE_MODE)
            }
        }
    }

    @After fun reset() {
        everyModeAnswers()
        application.testService = null
        application.testClock = null
        application.testLocation = null
    }

    protected fun everyModeAnswers() = gates.forEach { it.complete(Unit) }

    protected fun launchAndChoose(): ActivityScenario<MainActivity> {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        for ((field, query) in listOf("destinationField" to "Köln Zoo", "startField" to "Bonn UN Campus")) {
            compose.searchAndPick(field, query)
        }
        return scenario
    }

    /** Every mode answers at once, bus and train with [manyConnections]; no destination saved yet. */
    protected fun acrossFixture() {
        everyModeAnswers()
        transitAnswer = manyConnections
        application.clearSavedDestinations()
    }

    protected fun choose(field: String, query: String) = compose.searchAndPick(field, query)

    protected fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow

    protected fun density(scenario: ActivityScenario<MainActivity>): Float {
        val density = AtomicReference<Float>()
        scenario.onActivity { density.set(it.resources.displayMetrics.density) }
        return density.get()
    }
}
