package de.quervia.app.planner

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.guidance.TransitProblem
import de.quervia.app.guidance.TransitProgress
import de.quervia.app.guidance.TransitStage
import de.quervia.app.map.OFFER_DASH
import de.quervia.app.map.PillRoom
import de.quervia.app.map.Segment
import de.quervia.app.map.distanceTo
import de.quervia.app.map.drawnColor
import de.quervia.app.map.endLabels
import de.quervia.app.map.pillsOnScreen
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.contrast
import de.quervia.app.transit.lineColors
import de.quervia.app.transit.mapStops
import de.quervia.app.ui.paletteFor
import java.time.Instant
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapRouteTest {
    private val start = Instant.parse("2026-12-10T09:00:00Z")

    private fun p(lat: Double, lon: Double) = MapPoint(lat, lon)

    private fun leg(mode: String, line: String?, points: List<MapPoint>, minutes: Pair<Long, Long>, cancelled: Boolean = false) =
        TransitLeg(
            mode, line, null, null, null, TransitStop("Von $line", "2"), TransitStop("Bis $line", null),
            start.plusSeconds(minutes.first * 60), start.plusSeconds(minutes.second * 60), 1_000.0, points, cancelled = cancelled
        )

    // Walk north, tram 16 north-east along a shaped track, walk, RE5 south-west with a track.
    private val walk1 = leg("WALK", null, listOf(p(50.930, 6.940), p(50.931, 6.940)), 0L to 4L)
    private val tram = leg("TRAM", "16", listOf(p(50.931, 6.940), p(50.932, 6.941), p(50.933, 6.942), p(50.934, 6.943)), 4L to 12L)
    private val walk2 = leg("WALK", null, listOf(p(50.934, 6.943), p(50.935, 6.943)), 12L to 14L)
    private val rail = leg("RAIL", "RE5", listOf(p(50.935, 6.943), p(50.930, 6.935), p(50.925, 6.928), p(50.920, 6.920)), 14L to 40L)
    private val connection = TransitConnection(start, start.plusSeconds(2400), listOf(walk1, tram, walk2, rail))

    private fun progress(stage: TransitStage, problem: TransitProblem? = null) =
        TransitProgress(stage, null, start.plusSeconds(2400), problem)

    @Test fun `each pill the map shows stands on its own leg, a short ride on a long one's track gets none`() {
        // The 16 runs a long way north; the 18 rides only its first stretch, too short for a pill, then the 16 goes on alone.
        val long = leg("TRAM", "16", (0..10).map { p(50.930 + it * .002, 6.940) }, 0L to 20L)
        val short = leg("TRAM", "18", listOf(p(50.9302, 6.940), p(50.9304, 6.940)), 20L to 22L)
        val rail = leg("RAIL", "RE5", listOf(p(50.950, 6.940), p(50.950, 6.960), p(50.950, 6.980)), 25L to 40L)
        val route = TransitConnection(start, start.plusSeconds(2400), listOf(long, short, rail)).mapRoute(null, null)

        // A flat screen at street level: a ten-thousandth of a degree is about two pixels.
        fun screen(point: MapPoint) = Offset((point.longitude * 20_000).toFloat(), (-point.latitude * 20_000).toFloat())
        val shown = pillsOnScreen(route.pills, route.legs, ::screen, PillRoom(24f, 16f))
        assertEquals(listOf("16", "RE5"), shown.map { it.label })
        for (pill in shown) {
            val own = listOf(long, rail).single { it.lineLabel == pill.label }.points.map(::screen).zipWithNext(::Segment)
            val off = own.minOf { it.distanceTo(screen(pill.at)) }
            assertTrue("${pill.label} $off px from its own leg", off < .5f)
        }
    }

    @Test fun `in planning every ride is ahead in its colour and walks are dotted`() {
        val route = connection.mapRoute(null, null)
        assertEquals(listOf(RouteLook.WALK, RouteLook.RIDE, RouteLook.WALK, RouteLook.RIDE), route.legs.map { it.look })
        assertNull(route.vehicle)
        // The first line's pill near the stop where it is boarded, the next one halfway along its own track.
        assertEquals(listOf("16", "RE5"), route.pills.map { it.label })
        assertEquals(tram.points.first(), route.pills[0].at)
        assertTrue(route.pills[0].nearBoarding)
        assertHalfway(rail.points, route.pills[1].at)
        assertTrue(route.pills.all { it.state == LineState.AHEAD })
    }

    @Test fun `a pill on a straight ride without a track shape stands halfway, clear of the stop names at both ends`() {
        val straight = rail.copy(points = listOf(rail.points.first(), rail.points.last()))
        val route = connection.copy(legs = listOf(walk1, tram, walk2, straight)).mapRoute(null, null)
        val pill = route.pills.single { it.label == "RE5" }
        assertHalfway(straight.points, pill.at)
    }

    @Test fun `in the guidance a cancelled pill stands a little way after its stop, where the way there keeps the map`() {
        val long = rail.copy(cancelled = true)
        val cancelled = connection.copy(legs = listOf(walk1, tram, walk2, long))
        val route = cancelled.mapRoute(
            progress(TransitStage.Walk(2, null, long, long.departure), TransitProblem("RE5 fällt aus.", true, 3)),
            null
        )
        val pill = route.pills.single { it.state == LineState.CANCELLED }
        val (before, _) = splitAt(long.points, pill.at)
        val fromStop = before.zipWithNext { a, b ->
            hypot(
                (b.longitude - a.longitude) * metersPerDegreeLongitude(a.latitude),
                (b.latitude - a.latitude) * METERS_PER_DEGREE_LATITUDE
            )
        }.sum()
        assertEquals(80.0, fromStop, 1.0)
    }

    /** [at] lies on [points] with as much of their length before it as after it. */
    private fun assertHalfway(points: List<MapPoint>, at: MapPoint) {
        fun meters(a: MapPoint, b: MapPoint) = hypot(
            (b.longitude - a.longitude) * metersPerDegreeLongitude(a.latitude),
            (b.latitude - a.latitude) * METERS_PER_DEGREE_LATITUDE
        )
        val (before, after) = splitAt(points, at)
        val toAt = before.zipWithNext(::meters).sum()
        val fromAt = after.zipWithNext(::meters).sum()
        assertTrue("Pille nicht auf der Strecke: $at", meters(before.last(), at) < 1.0)
        assertEquals("vor und nach der Pille", toAt, fromAt, 1.0)
    }

    @Test fun `a ride without a track shape is a straight thin line`() {
        val bare = connection.copy(legs = listOf(walk1, tram.copy(points = listOf(tram.points.first(), tram.points.last()))))
        assertEquals(listOf(RouteLook.WALK, RouteLook.SCHEMATIC), bare.mapRoute(null, null).legs.map { it.look })
    }

    @Test fun `on board the ride is grey up to the vehicle and the vehicle points along the track`() {
        val rider = p(50.9325, 6.9415)
        val route = connection.mapRoute(progress(TransitStage.Ride(1, tram, 2, tram.arrival)), rider)
        // The walk to the tram is over and no longer drawn.
        assertEquals(listOf(RouteLook.RIDDEN, RouteLook.RIDE, RouteLook.WALK, RouteLook.RIDE), route.legs.map { it.look })
        val vehicle = route.vehicle
        assertNotNull(vehicle)
        vehicle!!
        assertEquals(tram.lineColors(), vehicle.line)
        // The ridden part ends where the part ahead begins, at the vehicle.
        assertEquals(route.legs[0].points.last(), route.legs[1].points.first())
        assertEquals(vehicle.at, route.legs[1].points.first())
        // North-east: between 0 and 90 degrees.
        assertTrue(vehicle.heading.toString(), vehicle.heading in 20.0..70.0)
        // No pills of rides that run while guiding; only the names, the stop to get off at in bold with what to do.
        assertTrue(route.pills.isEmpty())
        val off = route.labels.single { it.next }
        assertEquals("Bis 16", off.text)
        assertEquals("Aussteigen", off.action)
        // Where the tram was boarded lies behind the vehicle: it has no name.
        assertTrue(route.labels.none { it.text == "Von 16" })
    }

    @Test fun `on board the stops the vehicle has passed have no name, those ahead keep theirs`() {
        val stops = listOf(
            PassedStop("Hinten", tram.points[1], tram.departure.plusSeconds(120)),
            PassedStop("Vorn", tram.points[2], tram.departure.plusSeconds(240))
        )
        val riding = tram.copy(stops = stops)
        val route = connection.copy(legs = listOf(walk1, riding, walk2, rail))
            .mapRoute(progress(TransitStage.Ride(1, riding, 2, riding.arrival)), p(50.9325, 6.9415))
        assertEquals(listOf("Vorn", "Bis 16", "Von RE5", "Bis RE5"), route.labels.map { it.text })
        assertEquals(NameRank.PASSED, route.labels.single { it.text == "Vorn" }.rank)
        // A stop only passed is no end of the route: it does not stand above the other names.
        assertEquals(listOf("Bis RE5"), route.endLabels.map { it.text })
    }

    @Test fun `the stop where the ride was boarded turns grey once on board, the stops ahead keep their colour`() {
        fun ridden(stops: List<MapStop>) = stops.flatMap { listOfNotNull(it, it.transfer) }.map { it.ridden }
        // The tram's start, its end with the RE5's start as a transfer, the RE5's end.
        assertEquals(listOf(false, false, false, false), ridden(connection.mapStops(current = 1)))
        assertEquals(listOf(true, false, false, false), ridden(connection.mapStops(current = 1, aboard = true)))
        // On the RE5 the tram and the transfer's arrival lie behind; where the RE5 was boarded too.
        assertEquals(listOf(true, true, true, false), ridden(connection.mapStops(current = 3, aboard = true)))
    }

    @Test fun `waiting at the stop the walk there is no longer drawn`() {
        val route = connection.mapRoute(progress(TransitStage.Wait(1, tram, tram.departure)), tram.points.first())
        assertEquals(listOf(RouteLook.RIDE, RouteLook.WALK, RouteLook.RIDE), route.legs.map { it.look })
        assertEquals("Von 16", route.labels.single { it.next }.text)
    }

    @Test fun `waiting away from the stop a dotted link joins the position and the stop, none within 10 m`() {
        val stop = tram.points.first()
        // 30 m east of the stop.
        val beside = p(stop.latitude, stop.longitude + 30.0 / metersPerDegreeLongitude(stop.latitude))
        val waiting = progress(TransitStage.Wait(1, tram, tram.departure))
        val route = connection.mapRoute(waiting, beside)
        val link = route.legs.first()
        assertEquals(RouteLook.WALK, link.look)
        assertEquals(listOf(beside, stop), link.points)
        // The route still ends where the trip does: its ends are what the stops' names keep off.
        assertEquals(connection.legs.last().points.last(), route.legs.last().points.last())
        // 8 m off the stop: no link.
        val close = p(stop.latitude, stop.longitude + 8.0 / metersPerDegreeLongitude(stop.latitude))
        assertEquals(listOf(RouteLook.RIDE, RouteLook.WALK, RouteLook.RIDE), connection.mapRoute(waiting, close).legs.map { it.look })
    }

    @Test fun `walking off the line a link joins the position to the nearest point of the walk ahead`() {
        // 25 m west of the middle of the first walk, which runs north along 6.940.
        val off = p(50.9305, 6.940 - 25.0 / metersPerDegreeLongitude(50.9305))
        val route = connection.mapRoute(progress(TransitStage.Walk(0, null, tram, tram.departure)), off)
        val link = route.legs.first()
        assertEquals(RouteLook.WALK, link.look)
        assertEquals(off, link.points.first())
        assertEquals(6.940, link.points.last().longitude, 1e-9)
        assertTrue(link.points.last().latitude in 50.930..50.931)
    }

    @Test fun `the link to an offered ride not taken yet is drawn as light as the offer`() {
        val offered = tram.copy(trip = "neu")
        val replaced = connection.copy(legs = listOf(walk1, offered, walk2, rail.copy(trip = "re5")))
        val stop = offered.points.first()
        val beside = p(stop.latitude + 30.0 / METERS_PER_DEGREE_LATITUDE, stop.longitude)
        val route = replaced.mapRoute(
            progress(TransitStage.Wait(1, offered, offered.departure)),
            beside,
            Replacement(setOf("re5"), tram, cancelled = true)
        )
        assertEquals(RouteLook.OFFERED_WALK, route.legs.first().look)
        assertEquals(listOf(beside, stop), route.legs.first().points)
    }

    @Test fun `names rank the stop acted at next, the destination, then the transfers`() {
        val waiting = connection.mapRoute(progress(TransitStage.Wait(1, tram, tram.departure)), tram.points.first())
        assertEquals(
            listOf(NameRank.NEXT, NameRank.TRANSFER, NameRank.TRANSFER, NameRank.DESTINATION),
            waiting.labels.map { it.rank }
        )
        // In planning nothing is acted at next: the first boarding stop is a transfer like the others, the destination ranks first.
        assertEquals(NameRank.DESTINATION, connection.mapRoute(null, null).labels.last().rank)
    }

    @Test fun `with a replacement offered the stop where the offered ride is boarded ranks right after the stop acted at next`() {
        // On board the tram; the RE5 was cancelled and a new RE5 is offered from the same transfer.
        val offered = rail.copy(trip = "neu")
        val riding = tram.copy(trip = "16")
        val replaced = connection.copy(legs = listOf(walk1, riding, walk2, offered))
        val route = replaced.mapRoute(
            progress(TransitStage.Ride(1, riding, 2, riding.arrival)),
            p(50.9325, 6.9415),
            Replacement(setOf("16"), rail, cancelled = true)
        )
        assertEquals(NameRank.NEXT, route.labels.single { it.text == "Bis 16" }.rank)
        assertEquals(NameRank.OFFER, route.labels.single { it.text == "Von RE5" }.rank)
    }

    @Test fun `in the vehicle the stop where the next ride is boarded ranks right after the stop to get off at`() {
        val route = connection.mapRoute(progress(TransitStage.Ride(1, tram, 2, tram.arrival)), p(50.9325, 6.9415))
        assertEquals(NameRank.NEXT, route.labels.single { it.text == "Bis 16" }.rank)
        assertEquals(NameRank.BOARD_NEXT, route.labels.single { it.text == "Von RE5" }.rank)
        // Walking to the first stop, the stops after it are transfers as before.
        val walking = connection.mapRoute(progress(TransitStage.Walk(0, null, tram, tram.departure)), walk1.points.first())
        assertTrue(walking.labels.none { it.rank == NameRank.BOARD_NEXT })
        // A next ride that is cancelled is no ride to board: its stop does not outrank the others.
        val called = connection.copy(legs = connection.legs.map { if (it === rail) rail.copy(cancelled = true) else it })
        val struck = called.mapRoute(progress(TransitStage.Ride(1, tram, 2, tram.arrival)), p(50.9325, 6.9415))
        assertTrue(struck.labels.none { it.rank == NameRank.BOARD_NEXT })
    }

    @Test fun `a trip that ends with a ride ends at the stop it is left at, one that ends on foot at its last point`() {
        assertEquals(rail.points.last(), connection.mapRoute(null, null).rideEnd)
        val walkAfter = leg("WALK", null, listOf(rail.points.last(), p(50.919, 6.919)), 40L to 45L)
        assertNull(connection.copy(legs = connection.legs + walkAfter).mapRoute(null, null).rideEnd)
        // In the guidance as well, also once the rider is on the last ride.
        val onRail = connection.mapRoute(progress(TransitStage.Ride(3, rail, 1, rail.arrival)), rail.points[1])
        assertEquals(rail.points.last(), onRail.rideEnd)
    }

    @Test fun `on a line that doubles back the ride is cut at the metres reached, not at the nearer first pass`() {
        // Out east about 700 m and back to 70 m from the start: a fix near the end lies as near the way out as the way back.
        val start = MapPoint(50.94, 6.95)
        val out = MapPoint(50.94, 6.96)
        val back = MapPoint(50.94, 6.951)
        val points = listOf(start, out, back)
        val outMeters = de.quervia.app.map.metersBetween(start, out)
        val (before, after, heading) = splitAt(points, back, outMeters + 600.0)
        assertEquals(3, before.size)
        assertEquals(2, after.size)
        assertEquals(270.0, heading, 1.0)
        assertTrue("cut on the way back", after.first().longitude in back.longitude..out.longitude)
        // Further than the line: the end.
        assertEquals(back, splitAt(points, back, 10_000.0).second.first())
    }

    @Test fun `a ride heading south-west has a vehicle pointing down-left`() {
        val route = connection.mapRoute(progress(TransitStage.Ride(3, rail, 2, rail.arrival)), p(50.927, 6.931))
        val heading = route.vehicle!!.heading
        assertTrue(heading.toString(), heading in 200.0..250.0)
        // The walks behind are over and no longer drawn; the rides behind stay grey.
        assertEquals(listOf(RouteLook.RIDDEN, RouteLook.RIDDEN, RouteLook.RIDE), route.legs.map { it.look })
    }

    @Test fun `on the way to the stop the walk behind is grey dots and the stop to board at stands out`() {
        val route = connection.mapRoute(progress(TransitStage.Walk(0, null, tram, tram.departure)), p(50.9305, 6.940))
        assertEquals(listOf(RouteLook.WALKED, RouteLook.WALK, RouteLook.RIDE, RouteLook.WALK, RouteLook.RIDE), route.legs.map { it.look })
        assertNull(route.vehicle)
        val board = route.labels.single { it.next }
        // Name and platform on two lines, no line starting with the separator.
        assertEquals("Von 16", board.text)
        assertEquals("Gleis\u00A02", board.platform)
        assertNull(board.action)
        // The pill of the ride boarded next stands on its track near its stop, as what to do there; no other pill lies on the tracks.
        assertEquals(
            listOf(RoutePill("16", tram.lineColors(), LineState.AHEAD, tram.points.first(), nearBoarding = true, leg = tram.points)),
            route.pills
        )
    }

    @Test fun `a cancelled ride is thin and grey with the cancelled pill, the rides after a gone one and the walks to them too`() {
        val cancelled = connection.copy(legs = listOf(walk1, tram.copy(cancelled = true), walk2, rail))
        val route = cancelled.mapRoute(
            progress(TransitStage.Walk(0, null, tram, tram.departure), TransitProblem("Stadtbahn 16 fällt aus.", true, 1)),
            null
        )
        // The walks lead only to rides that are gone: grey dots like them.
        assertEquals(
            listOf(RouteLook.WALKED, RouteLook.CANCELLED, RouteLook.WALKED, RouteLook.CANCELLED),
            route.legs.map { it.look }
        )
        assertEquals(listOf("16" to LineState.CANCELLED), route.pills.map { it.label to it.state })
        // The stop of the cancelled ride is no stop to act at: its name stays quiet.
        assertTrue(route.labels.none { it.next })
        // In planning a cancelled ride is drawn the same, its pill the cancelled one; the first ride that runs is boarded.
        val planned = cancelled.mapRoute(null, null)
        assertEquals(RouteLook.CANCELLED, planned.legs[1].look)
        assertEquals(listOf("16" to LineState.CANCELLED, "RE5" to LineState.AHEAD), planned.pills.map { it.label to it.state })
        assertEquals(rail.points.first(), planned.pills[1].at)
        assertTrue(planned.pills[1].nearBoarding)
    }

    @Test fun `a ride called off live carries the cancelled pill, though its timetable leg is not cancelled`() {
        val route = connection.mapRoute(
            progress(
                TransitStage.Walk(0, null, tram, tram.departure),
                TransitProblem("Stadtbahn 16 fällt aus.", true, 1, cancelled = true)
            ),
            null
        )
        assertEquals(RouteLook.CANCELLED, route.legs[1].look)
        assertEquals(listOf("16" to LineState.CANCELLED), route.pills.map { it.label to it.state })
        // Out of reach is not called off: no pill on the ride.
        val missed = connection.mapRoute(
            progress(TransitStage.Walk(0, null, tram, tram.departure), TransitProblem("Die 16 schaffst du nicht.", true, 1)),
            null
        )
        assertTrue(missed.pills.isEmpty())
    }

    @Test fun `ridden and cancelled are grey, an offer in its full colour, bike and car in ink`() {
        listOf(false, true).forEach { dark ->
            val colors = paletteFor(dark)
            val line = tram.lineColors()
            fun drawn(look: RouteLook) = MapLeg(tram.points, street = false, line = line, look = look).drawnColor(colors)
            assertEquals(line.background, drawn(RouteLook.RIDE))
            assertEquals(line.background, drawn(RouteLook.SCHEMATIC))
            assertEquals(line.background, drawn(RouteLook.OFFERED))
            assertEquals(colors.ridden.toArgb(), drawn(RouteLook.RIDDEN))
            assertEquals(colors.ridden.toArgb(), drawn(RouteLook.CANCELLED))
            assertEquals(colors.text.toArgb(), drawn(RouteLook.BIKE))
            assertEquals(colors.text.toArgb(), drawn(RouteLook.CAR))
            assertNull(MapLeg(walk1.points, street = true, look = RouteLook.WALK).drawnColor(colors))
        }
    }

    @Test fun `an offered ride is dashed and stands 3 to 1 against the light and the dark map`() {
        // Twice as long as the line is wide, the gaps one and a half: MapLibre counts a dash array in line widths.
        assertEquals(listOf(2f, 1.5f), OFFER_DASH.toList())
        // The offered rides of the test trips: tram 9 and RE 5, each in its vehicle type's colour; the map's ground by day and night.
        val offers = listOf(tram, rail)
        listOf(false, true).forEach { dark ->
            val ground = paletteFor(dark).ground.toArgb() and 0xFFFFFF
            offers.forEach { ride ->
                val drawn = MapLeg(ride.points, street = false, line = ride.lineColors(), look = RouteLook.OFFERED)
                    .drawnColor(paletteFor(dark))!! and 0xFFFFFF
                assertTrue("${ride.mode} dark=$dark", contrast(drawn, ground) >= 3.0)
            }
        }
    }
}
