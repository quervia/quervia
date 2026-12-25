package de.quervia.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How the list and the open trip tell late, on time, cancelled and not known apart, while live data grow old and come back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class LiveStateScreenTest {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private var elapsed = 0L

    /** What the service says of the rides it is asked about; null without fresh live data. */
    private var told: ((TripRef) -> TripStatus)? = null

    private var asked = 0

    private fun at(hour: Int, minute: Int): Instant = LocalDateTime.of(2026, 11, 18, hour, minute).atZone(PlanningZone).toInstant()

    private fun tram(line: String, departure: Instant, arrival: Instant) = TransitLeg(
        mode = "TRAM",
        line = line,
        lineName = null,
        tripName = null,
        headsign = "Thielenbruch",
        from = TransitStop("Bonn UN Campus", "1", "nv:a$line"),
        to = TransitStop("Köln Zoo/Flora", null, "nv:b$line"),
        departure = departure,
        arrival = arrival,
        meters = 27_000.0,
        points = listOf(bonn.point, zoo.point),
        trip = "nv:$line",
        serviceDate = "2026-11-18"
    )

    private fun of(vararg legs: TransitLeg) = TransitConnection(legs.first().departure, legs.last().arrival, legs.toList(), live = true)

    private val late = tram("16", at(8, 8), at(9, 4)).copy(departureDelay = 240, arrivalDelay = 240)
    private var connections = listOf(
        of(late),
        of(tram("18", at(8, 10), at(9, 10)).copy(departureDelay = 0, arrivalDelay = 0)),
        of(tram("5", at(8, 12), at(9, 15)).copy(cancelled = true)),
        of(tram("9", at(8, 20), at(9, 25)))
    )

    @Before fun answer() {
        application.testElapsed = { elapsed }
        application.testClock = { LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone).plusSeconds(elapsed / 1_000) }
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = if (query.startsWith("Bonn")) listOf(bonn) else listOf(zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            override suspend fun transitConnections(start: MapPoint, destination: MapPoint, time: ZonedDateTime, arriveBy: Boolean) =
                connections
            override suspend fun tripStatus(trips: List<TripRef>): List<TripStatus?>? {
                asked++
                return told?.let { trips.map(it) }
            }
        }
    }

    @After fun reset() {
        application.testService = null
        application.testClock = null
        application.testElapsed = null
        application.clearSavedDestinations()
    }

    private fun pass(millis: Long) {
        elapsed += millis
        compose.mainClock.advanceTimeBy(millis + 1_000)
        compose.waitForIdle()
    }

    private fun listed(check: (ActivityScenario<MainActivity>) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.awaitMap()
            compose.searchAndPick("destinationField", "Köln Zoo")
            compose.searchAndPick("startField", "Bonn UN Campus")
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            check(scenario)
        }
    }

    private fun words(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map {
        it.config[SemanticsProperties.Text].joinToString(" ")
    }.filter { it.isNotEmpty() }

    /** How many rows stand with these [times]. */
    private fun rows(times: String) = compose.onAllNodesWithTag("connection").fetchSemanticsNodes()
        .count { times in it.config[SemanticsProperties.Text].joinToString() }

    /** What a screen reader hears of row [index] beside its texts. */
    private fun heard(index: Int) = compose.onAllNodesWithTag("connection").fetchSemanticsNodes()[index]
        .config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    @Test fun aListThatIsNotAskedAboutGoesBackToItsTimetableAndSaysSo() = listed {
        assertEquals(listOf("4\u00A0Min. später", "pünktlich"), words("punctuality"))
        assertEquals("the 9, of which nothing is told", listOf("ohne Live-Daten"), words("noLive"))
        assertEquals(listOf("Fällt aus"), words("cancelledRides"))
        assertEquals(1, rows("08:08 – 09:04"))

        pass(LiveRides.MAX_AGE_MS)
        assertEquals(emptyList<String>(), words("punctuality"))
        assertEquals("never running for want of data", listOf("Fällt aus (Stand\u00A007:55)"), words("cancelledRides"))
        assertEquals(1, rows("08:04 – 09:00"))
        // With no live data in any row the line below the list says it once; a screen reader hears it in each row.
        assertEquals(emptyList<String>(), words("noLive"))
        assertEquals(listOf(true, true, false, true), (0..3).map { "ohne Live-Daten" in heard(it) })
        compose.onNodeWithTag("scheduleNotice", useUnmergedTree = true)
            .assertTextEquals("Gerade keine Live-Daten – nach Fahrplan, Verspätungen sind nicht berücksichtigt.")
    }

    @Test fun aListOfWhichNothingIsKnownSaysSoThoughTheServiceHasLiveData() {
        connections = listOf(of(tram("9", at(8, 20), at(9, 25))), of(tram("7", at(8, 25), at(9, 30))))
        listed {
            assertEquals(emptyList<String>(), words("noLive"))
            compose.onNodeWithTag("scheduleNotice", useUnmergedTree = true)
                .assertTextEquals("Gerade keine Live-Daten – nach Fahrplan, Verspätungen sind nicht berücksichtigt.")
        }
    }

    @Test fun besideACancelledRowTheOtherSaysThatItIsNotKnown() {
        connections = listOf(of(tram("5", at(8, 12), at(9, 15)).copy(cancelled = true)), of(tram("9", at(8, 20), at(9, 25))))
        listed {
            assertEquals(listOf("ohne Live-Daten"), words("noLive"))
            compose.onNodeWithTag(
                "scheduleNotice",
                useUnmergedTree = true
            ).assertTextEquals("Ausgefallene Fahrten sind als solche markiert.")
        }
    }

    @Test fun theOpenTripSaysWhenNothingIsKnownAndTakesFreshDataByItself() = listed {
        told = { TripStatus(false, 360, 420) }
        compose.onAllNodesWithTag("connection")[0].performScrollTo().performClick()
        compose.waitForIdle()
        // The search told its state just now: the service is not asked again within the minute.
        assertEquals(listOf("4\u00A0Min. später"), words("tripLive"))
        pass(LiveRides.ASK_EVERY_MS)
        assertEquals(listOf("7\u00A0Min. später"), words("tripLive"))
        compose.onNodeWithTag("tripTimes", useUnmergedTree = true).assertTextEquals("08:10 – 09:07")

        told = null
        repeat(5) { pass(LiveRides.ASK_EVERY_MS) }
        compose.onNodeWithTag("tripTimes", useUnmergedTree = true).assertTextEquals("08:04 – 09:00")
        compose.onNodeWithTag("tripLive", useUnmergedTree = true).assertIsDisplayed().assertTextEquals("ohne Live-Daten")

        told = { TripStatus(false, 0, 0) }
        pass(LiveRides.ASK_EVERY_MS)
        assertEquals(listOf("pünktlich"), words("tripLive"))

        told = { TripStatus(true, null, null) }
        pass(LiveRides.ASK_EVERY_MS)
        assertEquals(listOf("Fällt aus"), words("cancelledRides"))
        compose.onNodeWithTag("guideConnection").assertDoesNotExist()
    }

    @Test fun turningThePhoneKeepsTheStateAndAsksForNothingMore() = listed { scenario ->
        told = { TripStatus(false, 360, 420) }
        compose.onAllNodesWithTag("connection")[0].performScrollTo().performClick()
        pass(LiveRides.ASK_EVERY_MS)
        assertEquals(1, asked)
        for (across in listOf(true, false)) {
            compose.turnTo(scenario, across)
            assertEquals(listOf("7\u00A0Min. später"), words("tripLive"))
        }
        assertEquals(1, asked)
        pass(LiveRides.ASK_EVERY_MS)
        assertEquals("asked about again once the minute is over", 2, asked)
    }
}
