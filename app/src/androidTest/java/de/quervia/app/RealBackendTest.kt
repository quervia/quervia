package de.quervia.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.HttpPlanningService
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.Recovery
import de.quervia.app.data.validateEndpoint
import de.quervia.app.guidance.Turn
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.departureNow
import de.quervia.app.transit.planningTime
import de.quervia.app.transit.transferAfter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealBackendTest {
    @Test fun appPlanningAdapterReadsActualRegionalBicycleRoute() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        val route = service.bicycleRoute(MapPoint(50.943, 6.958), MapPoint(50.937, 6.974))
        assertTrue(route.meters > 0)
        assertTrue(route.seconds > 0)
        assertTrue(route.points.size > 2)
        assertTrue(kotlin.math.abs(route.points.first().latitude - 50.943) < .01)
        val tiles = org.json.JSONObject(service.mapStyle).getJSONObject("sources").getJSONObject("world").getJSONArray("tiles")
        assertEquals("${validateEndpoint(BuildConfig.DEFAULT_ENDPOINT)}/tiles/{z}/{x}/{y}", tiles.getString(0))
        assertFalse(service.mapStyle.contains("demotiles.maplibre.org"))
    }

    @Test fun appCarAdapterReadsARealCarRouteAcrossGermanyWithMotorwaySigns() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        assertEquals("Deutschland", service.dataStatus()?.carArea)
        // Köln Dom to München Marienplatz: about 550 km, over the A 3.
        val route = service.carRoute(MapPoint(50.9413, 6.9583), MapPoint(48.1374, 11.5755))
        assertTrue(route.meters.toString(), route.meters in 500_000.0..650_000.0)
        assertTrue(route.seconds.toString(), route.seconds in 4 * 3600.0..7 * 3600.0)
        assertTrue(
            route.steps.any { (it.turn == Turn.KEEP_LEFT || it.turn == Turn.KEEP_RIGHT) && it.towards != null && it.towardsRef == "A 3" }
        )
    }

    @Test fun appSearchAdapterFindsPublicPlacesInRegionAndPlansBetweenChosenHits() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        val inRegion = { place: Place -> place.point.latitude in 50.3..51.4 && place.point.longitude in 5.8..7.9 }
        val address = service.search("Berliner Platz 2, Bonn")
        assertTrue(address.isNotEmpty() && address.all(inRegion))
        val bonn = address.first { it.locality.orEmpty().contains("Bonn") }
        val station = service.search("Bonn Hauptbahnhof")
        assertTrue(station.all(inRegion))
        assertTrue(station.any { it.kind in setOf("Bahnhof", "Bahnsteig", "Bahnhofsgebäude") })
        val university = service.search("Universität Bonn").mapNotNull { it.kind }.toSet()
        assertTrue(university.containsAll(setOf("Universität", "Gebäude")))
        val cologne = service.search("Am Hof 1, Köln").first { it.locality.orEmpty().contains("Köln") }
        assertTrue(service.search("Kein Ort Xyzzyq Nirgendwo").isEmpty())
        val route = service.bicycleRoute(cologne.point, bonn.point)
        assertTrue(route.meters > 15_000)
        assertTrue(route.points.size > 2)
    }

    @Test fun halfTypedWordsFindPlacesNearTheGivenPointFirst() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        val cologne = MapPoint(50.94, 6.96)
        assertEquals("Neumarkt", service.search("Neumar", cologne).first().name)
        assertTrue(service.search("Rewe Zollst", cologne).first().locality.orEmpty().contains("Zollstock"))
        assertTrue(service.search("Aachener Str", cologne).first().locality.orEmpty().endsWith("Köln"))
        assertEquals("Bonn Hauptbahnhof", service.search("Bonn Hbf", cologne).first().name)
    }

    // Must lie inside the loaded timetable; override with -P...transitDate=YYYY-MM-DD when the feed changes.
    private fun transitDate() = InstrumentationRegistry.getArguments().getString("transitDate")?.let(java.time.LocalDate::parse)
        ?: java.time.LocalDate.now(PlanningZone).plusDays(1)

    // Public points: Bonn UN Campus area to Köln Zoo, crossing the Rhine with a change in Köln.
    private val unCampus = MapPoint(50.720, 7.115)
    private val cologneZoo = MapPoint(50.958, 6.973)

    @Test fun appTransitAdapterReadsRealRegionalConnectionsWithTransfer() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val departure = transitDate().atTime(8, 0).atZone(PlanningZone)
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        val connections = service.transitConnections(unCampus, cologneZoo, departure, arriveBy = false)
        assertTrue(connections.size in 1..3)
        for (connection in connections) {
            assertFalse(connection.departure.isBefore(departure.toInstant().minusSeconds(60)))
            assertTrue(connection.legs.zipWithNext().all { (a, b) -> !b.departure.isBefore(a.arrival) })
            assertTrue(connection.points.size >= 2)
            connection.rides.forEach { ride ->
                assertTrue(ride.lineLabel.isNotBlank())
                assertNotNull(ride.from)
            }
        }
        val transfer = connections.first { it.transfers >= 1 }
        val change = transfer.transferAfter(transfer.rides.first())!!
        assertTrue(change.seconds >= 0)
        assertTrue(transfer.rides.any { it.from!!.name.contains("Köln") || it.to!!.name.contains("Köln") })
    }

    @Test fun connectionsDepartingNowCarryLiveDataFromTheOwnService() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        assertTrue("the own service has no fresh live data", service.dataStatus()!!.realtime)
        // Köln Hbf to Barbarossaplatz: Stadtbahn lines with live data run there day and night.
        val connections = service.transitConnections(MapPoint(50.9430, 6.9590), MapPoint(50.9280, 6.9370), departureNow(), arriveBy = false)
        assertTrue(connections.all { it.live })
        val live = connections.flatMap { it.rides }.filter { it.live }
        assertTrue("no ride with live data", live.isNotEmpty())
        live.forEach { ride -> listOfNotNull(ride.departureDelay, ride.arrivalDelay).forEach { assertTrue(it in -3_600..7_200) } }
        println("live rides: " + live.joinToString { "${it.lineLabel} ${it.departureDelay}/${it.arrivalDelay}" })
    }

    @Test fun appTransitAdapterPlansChosenDepartureAndLatestArrivalOnTheTimetableDay() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val date = transitDate()
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)

        val departAt = planningTime(date.atTime(10, 30))
        val departing = service.transitConnections(unCampus, cologneZoo, departAt, arriveBy = false)
        assertTrue(departing.size in 1..3)
        for (connection in departing) {
            assertFalse(connection.departure.isBefore(departAt.toInstant().minusSeconds(60)))
            assertEquals(date, connection.departure.atZone(PlanningZone).toLocalDate())
        }

        val latest = planningTime(date.atTime(18, 0))
        val arriving = service.transitConnections(unCampus, cologneZoo, latest, arriveBy = true)
        assertTrue(arriving.size in 1..3)
        for (connection in arriving) {
            // Latest arrival: never after the chosen time, and still on a sensible trip that evening.
            assertFalse(connection.arrival.isAfter(latest.toInstant()))
            assertTrue(connection.arrival.isAfter(latest.toInstant().minusSeconds(3 * 3600)))
            assertTrue(connection.legs.zipWithNext().all { (a, b) -> !b.departure.isBefore(a.arrival) })
            assertTrue(connection.rides.isNotEmpty())
        }
    }

    @Test fun ownServiceNamesPointsOutsideItsAreaAndTimesOutsideItsTimetable() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val service = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT)
        val vienna = MapPoint(48.2082, 16.3738)
        val failure = { block: suspend () -> Unit -> runBlocking { runCatching { block() }.exceptionOrNull() as PlanningException } }

        // Bicycles and transit cover all of Germany, so only a point abroad is outside.
        val farDestination = failure { service.bicycleRoute(cologneZoo, vienna) }
        assertEquals(Recovery.CHANGE_DESTINATION, farDestination.recovery)
        val farStart =
            failure { service.transitConnections(vienna, cologneZoo, transitDate().atTime(8, 0).atZone(PlanningZone), arriveBy = false) }
        assertEquals(Recovery.CHANGE_START, farStart.recovery)

        // Long before any loadable timetable; the own gateway names the loaded period from the release.
        val past =
            failure {
                service.transitConnections(
                    unCampus,
                    cologneZoo,
                    planningTime(java.time.LocalDateTime.of(2020, 1, 15, 8, 0)),
                    arriveBy = false
                )
            }
        assertEquals(Recovery.CHANGE_TIME, past.recovery)
        assertTrue(past.userMessage, past.userMessage.contains("Geladen ist der Fahrplan von"))
        // Short enough to walk: a pure walk without timetable must not count as a connection.
        val walkable =
            failure {
                service.transitConnections(
                    MapPoint(50.7317, 7.0969),
                    MapPoint(50.7935, 7.2027),
                    planningTime(java.time.LocalDateTime.of(2020, 1, 15, 16, 30)),
                    arriveBy = false
                )
            }
        assertEquals(Recovery.CHANGE_TIME, walkable.recovery)

        val unreachable = failure { HttpPlanningService("http://127.0.0.1:1").bicycleRoute(unCampus, cologneZoo) }
        assertEquals(Recovery.RETRY, unreachable.recovery)
        assertFalse(unreachable.userMessage.contains("Gebiet"))
    }

    @Test fun ownServiceStatesItsActiveDataRelease() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val status = HttpPlanningService(BuildConfig.DEFAULT_ENDPOINT).dataStatus()!!
        assertFalse(status.maintenance)
        assertNotNull(status.releaseId)
        assertFalse(status.lastDay!!.isBefore(status.firstDay))
        assertFalse(transitDate().isBefore(status.firstDay) || transitDate().isAfter(status.lastDay))
        assertNotNull(status.osmTimestamp)
    }
}
