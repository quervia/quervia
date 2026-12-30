package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.endpointHint
import de.quervia.app.data.label
import de.quervia.app.data.validateEndpoint
import de.quervia.app.guidance.NBSP
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.switchDuration
import de.quervia.app.place.placeKind
import de.quervia.app.transit.BandPiece
import de.quervia.app.transit.LiveColumn
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Punctuality
import de.quervia.app.transit.TimeKind
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.atMostThreeRunning
import de.quervia.app.transit.bandPieces
import de.quervia.app.transit.bandWidths
import de.quervia.app.transit.clock
import de.quervia.app.transit.dayLabel
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.description
import de.quervia.app.transit.endangeredConnection
import de.quervia.app.transit.label
import de.quervia.app.transit.liveColumnOf
import de.quervia.app.transit.liveSummary
import de.quervia.app.transit.minutes
import de.quervia.app.transit.punctuality
import de.quervia.app.transit.requestLocalTime
import de.quervia.app.transit.transferAfter
import de.quervia.app.transit.wayNote
import de.quervia.app.ui.SEP
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlannerLabelsTest : PlannerTestBase() {
    @Test fun `the first steps stand at the distance from the start`() {
        val steps = listOf(
            RouteStep(Turn.DEPART, "Gottesweg", MapPoint(50.93, 6.93), 500.0),
            RouteStep(Turn.RIGHT, "Venloer Straße", MapPoint(50.934, 6.93), 60.0),
            RouteStep(Turn.LEFT, "Hansaring", MapPoint(50.94, 6.94), 300.0)
        )
        assertEquals(listOf("Start", "500 m"), firstStepPlaces(steps))
    }

    @Test fun `a second step that would stand at 0 m has no distance`() {
        val steps = listOf(
            RouteStep(Turn.DEPART, null, MapPoint(50.93, 6.93), 3.957),
            RouteStep(Turn.RIGHT, "Venloer Straße", MapPoint(50.93004, 6.93), 60.0)
        )
        assertEquals(listOf("Start", ""), firstStepPlaces(steps))
    }

    @Test fun `the switch says minutes below an hour and hours with two-digit minutes from there on`() {
        assertEquals("34${NBSP}Min.", switchDuration(34 * 60.0, transit = true))
        assertEquals("6${NBSP}Min.", switchDuration(5 * 60.0 + 1, transit = false))
        assertEquals("59${NBSP}Min.", switchDuration(59 * 60.0 + 20, transit = true))
        assertEquals("1:00${NBSP}h", switchDuration(59 * 60.0 + 20, transit = false))
        assertEquals("1:00${NBSP}h", switchDuration(3600.0, transit = false))
        assertEquals("1:01${NBSP}h", switchDuration(3660.0, transit = true))
        assertEquals("1:32${NBSP}h", switchDuration(92 * 60.0, transit = true))
        assertEquals("2:01${NBSP}h", switchDuration(121 * 60.0, transit = false))
        assertEquals("2:00${NBSP}h", switchDuration(119 * 60.0 + 30, transit = false))
        assertEquals("2:35${NBSP}h", switchDuration(155 * 60.0, transit = false))
        assertEquals("11:05${NBSP}h", switchDuration(665 * 60.0, transit = false))
    }

    @Test fun `the switch keeps to one kind of digits on a phone with other ones`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals("this locale has digits of its own", "٠٥", "%02d".format(5))
            assertEquals("1:05${NBSP}h", switchDuration(65 * 60.0, transit = true))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun `a time chosen before both points is used for the transit answer asked beside the route`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 20, 18, 15)))
        assertTrue(service.departures.isEmpty())
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertNotNull(model.state.value.route)
        assertEquals(LocalDateTime.of(2026, 11, 20, 18, 15).atZone(PlanningZone), service.departures.single())
        assertEquals(listOf(true), service.arriveBys)
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        assertEquals(1, service.departures.size)
        assertEquals(listOf(direct), model.state.value.connections)
    }

    @Test fun `late answer of a previous time choice cannot overwrite the new results`() = runTest(dispatcher) {
        val first = TransitConnection(at(8, 2), at(9, 5), direct.legs)
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                if (!arriveBy) {
                    withContext(NonCancellable) { delay(1000) }
                    return listOf(first)
                }
                return listOf(direct)
            }
        }) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        runCurrent()
        assertTrue(model.state.value.loading)
        model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 18, 9, 30))
        advanceUntilIdle()
        assertEquals(listOf(direct), model.state.value.connections)
        assertEquals(LocalDateTime.of(2026, 11, 18, 9, 30).atZone(PlanningZone), model.state.value.requestedAt)
        assertFalse(model.state.value.loading)
    }

    @Test fun `nonexistent and repeated local times are refused instead of shifted or guessed`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        val requests = service.departures.size

        val gap = model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2027, 3, 28, 2, 30))!!
        assertEquals(
            "Am So 28.03.2027 gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Sommerzeit nicht. Bitte eine andere Uhrzeit wählen.",
            gap
        )
        val overlap = model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 10, 25, 2, 30))!!
        assertTrue(overlap.startsWith("Am So 25.10.2026 gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Winterzeit zweimal."))
        advanceUntilIdle()
        assertEquals(requests, service.departures.size)
        assertEquals(TransitTime.Now, model.state.value.time)
        assertEquals(listOf(direct), model.state.value.connections)

        // The minutes right around both switches are unambiguous and keep their offset.
        assertNull(model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2027, 3, 28, 3, 0)))
        advanceUntilIdle()
        assertEquals("+02:00", service.departures.last().offset.id)
        assertEquals(LocalDateTime.of(2027, 3, 28, 3, 0), service.departures.last().toLocalDateTime())
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 10, 25, 1, 59)))
        advanceUntilIdle()
        assertEquals("+02:00", service.departures.last().offset.id)
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 10, 25, 3, 0)))
        advanceUntilIdle()
        assertEquals("+01:00", service.departures.last().offset.id)
    }

    @Test fun `now inside the repeated autumn hour is requested conservatively`() {
        val zone = PlanningZone
        val summer = java.time.ZonedDateTime.ofStrict(LocalDateTime.of(2026, 10, 25, 2, 30), java.time.ZoneOffset.ofHours(2), zone)
        val winter = java.time.ZonedDateTime.ofStrict(LocalDateTime.of(2026, 10, 25, 2, 30), java.time.ZoneOffset.ofHours(1), zone)
        assertEquals(LocalDateTime.of(2026, 10, 25, 2, 30), requestLocalTime(summer, arriveBy = false))
        // The gateway would read 02:30 as summer time, an hour too early: depart from the first unambiguous minute instead.
        assertEquals(LocalDateTime.of(2026, 10, 25, 3, 0), requestLocalTime(winter, arriveBy = false))
        assertEquals(LocalDateTime.of(2026, 10, 25, 2, 30), requestLocalTime(winter, arriveBy = true))
        // Instants given in another zone are sent as local time of the region, without seconds.
        val utc = java.time.ZonedDateTime.of(2026, 11, 18, 23, 30, 45, 0, java.time.ZoneOffset.UTC)
        assertEquals(LocalDateTime.of(2026, 11, 19, 0, 30), requestLocalTime(utc, arriveBy = false))
    }

    @Test fun `results are marked relative to the chosen date across midnight`() {
        val chosen = LocalDateTime.of(2026, 11, 19, 0, 10).atZone(PlanningZone).toInstant()
        // Latest arrival shortly after midnight: a departure the evening before is marked as the previous day.
        assertEquals("23:40 (-1)", clock(at(23, 40), chosen))
        assertEquals("00:05", clock(at(0, 5, plusDays = 1), chosen))
        // Departure late in the evening: the arrival after midnight is marked as the next day.
        assertEquals("00:20 (+1)", clock(at(0, 20, plusDays = 1), at(23, 50)))
        assertEquals(
            "Abfahrt Do 31.12. 23:50",
            TransitTime.DepartAt(LocalDateTime.of(2026, 12, 31, 23, 50).atZone(PlanningZone)).description()
        )
        assertEquals("Fr 01.01.2027", dayLabel(java.time.LocalDate.of(2027, 1, 1), year = true))
    }

    @Test fun `the button above the list names the time in short and another day than today`() {
        val today = morning.toLocalDate()
        assertEquals("Ab jetzt", TransitTime.Now.label(today))
        assertEquals("Ab 08:30", TransitTime.DepartAt(morning.withHour(8).withMinute(30)).label(today))
        assertEquals("An 18:00", TransitTime.ArriveBy(morning.withHour(18)).label(today))
        assertEquals("Ab morgen 07:55", TransitTime.DepartAt(LocalDateTime.of(2026, 11, 19, 7, 55).atZone(PlanningZone)).label(today))
        assertEquals("An Fr 20.11. 07:55", TransitTime.ArriveBy(LocalDateTime.of(2026, 11, 20, 7, 55).atZone(PlanningZone)).label(today))
        assertEquals(
            "Ankunft bis Do 19.11. 07:55",
            TransitTime.ArriveBy(LocalDateTime.of(2026, 11, 19, 7, 55).atZone(PlanningZone)).description()
        )
    }

    @Test fun `the line band has a pill per ride and cycled stretch and dots for walks that take the waiting along`() {
        // Walk 8 min, RB 26 30 min, walk 5 min plus 4 min waiting, tram 18 9 min, walk 7 min.
        assertEquals(
            listOf(null to 8, "RB 26" to 30, null to 9, "18" to 9, null to 7),
            withTransfer.bandPieces().map { it.leg?.lineLabel to (it.seconds / 60).toInt() }
        )
        // A wait at the stop without walking is no piece: bicycle 10 min, RE 5 13 min, walk 4 min.
        assertEquals(
            listOf("BICYCLE" to 10, "RAIL" to 13, null to 4),
            quickBikeAndRide.bandPieces().map {
                it.leg?.mode to (it.seconds / 60).toInt()
            }
        )
        assertEquals(listOf("16" to 41), direct.bandPieces().map { it.leg?.lineLabel to (it.seconds / 60).toInt() })
        val onFoot = TransitConnection(at(8, 0), at(8, 20), listOf(leg("WALK", null, null, at(8, 0)..at(8, 20))))
        assertEquals(listOf(BandPiece(null, 20 * 60L)), onFoot.bandPieces())
    }

    @Test fun `band widths follow the durations and a pill never gets narrower than its number`() {
        assertEquals(listOf(10, 30, 60), bandWidths(listOf(10L, 30L, 60L), listOf(0, 0, 0), 100))
        // The short ride keeps the width of its number, the others share the rest in proportion.
        assertEquals(listOf(30, 35, 35), bandWidths(listOf(1L, 50L, 50L), listOf(30, 0, 0), 100))
        // Rounding never loses a pixel.
        val widths = bandWidths(listOf(480L, 1_800L, 540L, 540L, 420L), listOf(12, 40, 12, 28, 12), 301)
        assertEquals(301, widths.sum())
        assertTrue("RB 26 (30 min) is the longest: $widths", widths[1] == widths.max())
        assertTrue("$widths", widths[1] > 3 * widths[3])
        // Nothing fits: the minimums stand, the band clips.
        assertEquals(listOf(60, 60), bandWidths(listOf(1L, 1L), listOf(60, 60), 100))
        assertEquals(listOf(50, 50), bandWidths(listOf(0L, 0L), listOf(0, 0), 100))
    }

    @Test fun `a row says how punctual it runs, how it is travelled and which connection the live times endanger`() {
        assertNull(withTransfer.punctuality())
        assertEquals(Punctuality("2\u00A0Min. später", late = true), delayed.punctuality())
        assertEquals(Punctuality("pünktlich", late = false), onTime.punctuality())
        val cancelled = onTime.copy(legs = onTime.legs.mapIndexed { index, leg -> if (index == 3) leg.copy(cancelled = true) else leg })
        assertNull(cancelled.punctuality())

        assertEquals("direkt", direct.wayNote())
        assertNull(withTransfer.wayNote())
        assertEquals("mit dem Rad", quickBikeAndRide.wayNote())
        assertEquals("mit Leihrad", quickRental.wayNote())
        assertEquals("zu Fuß", TransitConnection(at(8, 0), at(8, 20), listOf(leg("WALK", null, null, at(8, 0)..at(8, 20)))).wayNote())

        assertNull(withTransfer.endangeredConnection())
        // RB 26 arrives 8:46 instead of 8:40; with 5 minutes on foot the tram at 8:49 is out of reach.
        val late = withTransfer.copy(
            legs = withTransfer.legs.mapIndexed { index, leg ->
                if (index == 1) {
                    leg.copy(
                        arrival = at(8, 46),
                        arrivalDelay = 360
                    )
                } else {
                    leg
                }
            },
            live = true
        )
        assertEquals("18", late.endangeredConnection()?.lineLabel)
    }

    @Test fun `the list stays usable during the bike search and the map keeps the marked connection`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val service = object : FakeService() {
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ) = listOf(direct, noName)
            override suspend fun bikeAndRideConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                gate.await()
                return listOf(quickBikeAndRide)
            }
        }
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertTrue(model.state.value.bikeAndRideLoading)
        assertFalse(model.state.value.rentalLoading)
        assertNull(model.state.value.suggestion)
        // The train without a name is the quicker: the transit field stands for it and the map draws it.
        assertEquals(noName, model.state.value.shownConnection)
        // Opened and closed again, the first connection does not take its place.
        model.toggleConnection(0)
        model.toggleConnection(0)
        assertNull(model.state.value.expanded)
        assertEquals(noName, model.state.value.shownConnection)
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(model.state.value.bikeAndRideLoading)
        assertEquals(quickBikeAndRide, model.state.value.suggestion)
        assertEquals(listOf(quickBikeAndRide, direct, noName), model.state.value.departureRows().map { it.value })
        assertEquals(listOf(direct, noName), model.state.value.connections)
        assertEquals(noName, model.state.value.shownConnection)
        // A new time starts over with the quickest connection of its first page.
        assertNull(model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2026, 11, 18, 9, 0)))
        advanceUntilIdle()
        assertEquals(noName, model.state.value.shownConnection)
        assertFalse(model.state.value.bikeAndRideLoading)
    }

    @Test fun `summary counts transfers and walking only from the given legs`() {
        assertEquals(1, withTransfer.transfers)
        assertEquals(750.0, withTransfer.walkMeters, 0.0)
        assertEquals(20 * 60L, withTransfer.walkSeconds)
        assertEquals(63 * 60L, withTransfer.seconds)
        val transfer = withTransfer.transferAfter(withTransfer.legs[1])!!
        assertEquals(cologneHbf, transfer.at)
        assertEquals(9 * 60L, transfer.seconds)
        assertEquals(5 * 60L, transfer.walkSeconds)
        assertNull(withTransfer.transferAfter(withTransfer.legs[3]))
        assertEquals(0, direct.transfers)
    }

    @Test fun `missing short line names fall back to real data and never get invented`() {
        assertEquals("RB 26", withTransfer.legs[1].lineLabel)
        assertEquals("18", withTransfer.legs[3].lineLabel)
        assertEquals("Rhein-Express", leg("RAIL", null, null, at(8, 0)..at(9, 0)).copy(lineName = "Rhein-Express").lineLabel)
        assertEquals("Zug", noName.legs[0].lineLabel)
        assertEquals("Bonn UN Campus${SEP}Gleis 1", unCampus.label("RAIL"))
        assertEquals("Bonn ZOB${SEP}Steig C3", TransitStop("Bonn ZOB", "C3").label("BUS"))
        assertEquals("Köln Hbf (Gleis 9)", TransitStop("Köln Hbf (Gleis 9)", "9").label("RAIL"))
    }

    @Test fun `live delays are rounded to minutes in words and the card names the largest one`() {
        assertEquals("4\u00A0Min. später", delayLabel(240))
        assertEquals("5\u00A0Min. später", delayLabel(270))
        assertEquals("1\u00A0Min. früher", delayLabel(-60))
        assertNull(delayLabel(29))
        assertNull(delayLabel(-29))
        assertNull(withTransfer.liveSummary())
        assertEquals("Live: bis 2\u00A0Min. später", delayed.liveSummary())
        assertEquals("Live: pünktlich (nicht für alle Fahrten)", onTime.liveSummary())
        assertTrue(onTime.legs[1].live)
        assertFalse(onTime.legs[3].live)
    }

    @Test fun `a cancelled ride is named on the card and never costs a running connection its place`() {
        val gone = withTransfer.copy(
            legs = withTransfer.legs.mapIndexed { index, leg -> if (index == 3) leg.copy(cancelled = true) else leg },
            live = true
        )
        assertTrue(gone.cancelled)
        assertEquals("Fällt aus: 18", gone.liveSummary())
        val allGone = direct.copy(legs = direct.legs.map { it.copy(cancelled = true) })
        assertEquals("Fällt aus", allGone.liveSummary())
        assertFalse(withTransfer.cancelled)
        val list = listOf(withTransfer, gone, direct, allGone, noName, withTransfer)
        assertEquals(listOf(withTransfer, gone, direct, allGone, noName), list.atMostThreeRunning())
    }

    @Test fun `times are shown in the region's zone and mark the next day`() {
        assertEquals("08:02", clock(at(8, 2)))
        assertEquals("00:15 (+1)", clock(at(0, 15, plusDays = 1), at(23, 40)))
        // Across the switch to winter time the local clock is still correct.
        val octoberNight = LocalDateTime.of(2026, 10, 25, 2, 30).atZone(PlanningZone).toInstant()
        assertEquals("02:30", clock(octoberNight))
        assertEquals("1\u00A0Std. 3\u00A0Min.", minutes(withTransfer.seconds))
    }

    @Test fun `station, platform and building hits are distinguishable`() {
        assertEquals("Bahnhof", placeKind("railway", "station"))
        assertEquals("Bahnsteig", placeKind("railway", "platform"))
        assertEquals("Bahnsteig", placeKind("public_transport", "platform"))
        assertEquals("Bussteig", placeKind("highway", "platform"))
        assertEquals("Gebäude", placeKind("building", "yes"))
        assertEquals("Adresse", placeKind("place", "house"))
        assertEquals("Ort", placeKind("unknown", "thing"))
    }

    @Test fun `own endpoint permits HTTPS and only local cleartext addresses`() {
        assertEquals("https://maps.example", validateEndpoint("https://maps.example/"))
        assertEquals("http://127.0.0.1:18750", validateEndpoint("http://127.0.0.1:18750"))
        listOf(
            "http://maps.example",
            "https://name:password@maps.example",
            "https://maps.example/route",
            "file:///tmp/a",
            "https://maps.example?key=x"
        ).forEach {
            assertTrue(runCatching { validateEndpoint(it) }.isFailure)
        }
    }

    @Test fun `adb reverse hint appears only in debug builds`() {
        assertTrue("adb reverse" in endpointHint(debug = true))
        assertTrue("127.0.0.1:18750" in endpointHint(debug = true))
        assertFalse("adb" in endpointHint(debug = false))
        assertFalse("127.0.0.1" in endpointHint(debug = false))
        assertTrue("HTTPS" in endpointHint(debug = false))
    }

    @Test fun `the live column holds every label it shows, multi-hour delays included`() {
        assertNull(liveColumnOf(listOf(withTransfer)))
        val veryLate = withTransfer.copy(legs = withTransfer.legs.map { if (it.walking) it else it.copy(arrivalDelay = 7200) }, live = true)
        assertEquals(
            LiveColumn(listOf("pünktlich", "2\u00A0Min. später", "2\u00A0Std. später")),
            liveColumnOf(listOf(withTransfer, delayed, veryLate))
        )
    }

    /** Every ride two minutes late. */
    private val delayed = withTransfer.copy(
        legs = withTransfer.legs.map { if (it.walking) it else it.copy(departureDelay = 0, arrivalDelay = 120) },
        live = true
    )

    /** Only the first ride has live data, and it is on time. */
    private val onTime = withTransfer.copy(
        legs = withTransfer.legs.mapIndexed { index, leg -> if (index == 1) leg.copy(departureDelay = 10, arrivalDelay = -20) else leg },
        live = true
    )
}
