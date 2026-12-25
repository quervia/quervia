package de.quervia.app.guidance

import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.c
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.d
import de.quervia.app.guidance.EbertplatzTransfer.goal
import de.quervia.app.guidance.EbertplatzTransfer.home
import de.quervia.app.guidance.EbertplatzTransfer.stopA
import de.quervia.app.guidance.EbertplatzTransfer.stopB
import de.quervia.app.guidance.EbertplatzTransfer.stopD
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.map.metersBetween
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import java.time.Instant
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitGuideTest {

    private fun fix(point: MapPoint) = LocationOutcome.Fix(point, 8f, false)

    @Test fun walkWaitRideGetOffAndTransferFollowTheClockAndThePosition() {
        val guide = TransitGuide(connection)
        val announcer = TransitAnnouncer { 0L }
        fun step(time: Instant, point: MapPoint? = null) = guide.update(point?.let(::fix), time).also { progress ->
            announcer.next(progress)?.let { said += it }
        }
        val walk = step(at(17, 0), home).stage as TransitStage.Walk
        assertEquals(0, walk.leg)
        assertEquals(at(17, 3), walk.departure)
        assertEquals(
            Announcement(
                "Zu Fuß zur Haltestelle Zollstockgürtel. Stadtbahn 12 Richtung Merkenich, Gleis 1 um 17:03, ohne Live-Daten.",
                null
            ),
            said.last()
        )

        assertTrue(step(at(17, 1), a).stage is TransitStage.Wait)
        assertEquals("Stadtbahn 12 Richtung Merkenich, Gleis 1 um 17:03, ohne Live-Daten.", said.last().text)

        val riding = step(at(17, 4)).stage as TransitStage.Ride
        assertEquals(4, riding.stopsLeft)
        assertEquals("4 Halte bis Ebertplatz.", said.last().text)

        val oneLeft = step(at(17, 16)).stage as TransitStage.Ride
        assertEquals(1, oneLeft.stopsLeft)
        assertFalse("six minutes before the arrival", oneLeft.getOffNext)
        assertEquals("4 Halte bis Ebertplatz.", said.last().text)

        val last = step(at(17, 19)).stage as TransitStage.Ride
        assertTrue(last.getOffNext)
        assertEquals(Announcement("Nächste Haltestelle aussteigen: Ebertplatz.", Haptic.ARRIVE), said.last())
        step(at(17, 20))
        assertEquals("said once", 1, said.count { it.text.startsWith("Nächste Haltestelle aussteigen") })

        val transfer = step(at(17, 22), b).stage as TransitStage.Walk
        assertEquals(2, transfer.leg)
        assertEquals(
            "Umsteigen. Zu Fuß zur Haltestelle Ebertplatz. Stadtbahn 18 Richtung Thielenbruch, Gleis 2 um 17:34, ohne Live-Daten.",
            said.last().text
        )

        assertTrue(step(at(17, 23), c).stage is TransitStage.Wait)
        assertTrue(step(at(17, 50), goal).arrived)
        assertEquals(Announcement("Ziel erreicht.", Haptic.ARRIVE), said.last())
    }

    private val said = mutableListOf<Announcement>()

    @Test fun liveDelaysMoveTheRideAndAMissedTransferOrACancellationAsksForANewSearch() {
        val guide = TransitGuide(connection)
        assertEquals(
            listOf(1 to TripRef("nv:t1", "2026-11-24", "nv:a", "nv:b"), 3 to TripRef("nv:t2", "2026-11-24", "nv:c", "nv:d")),
            guide.trips
        )
        guide.update(fix(a), at(17, 1))

        guide.live(mapOf(1 to TripStatus(false, 120, 120)))
        val waiting = guide.update(null, at(17, 4)).stage as TransitStage.Wait
        assertEquals(at(17, 5), waiting.departure)
        val late = guide.update(null, at(17, 7))
        assertEquals(4, (late.stage as TransitStage.Ride).stopsLeft)
        assertNull(late.problem)

        // Only foreseen from the live data: the connecting tram may still wait.
        guide.live(mapOf(1 to TripStatus(false, 120, 700)))
        assertEquals(
            TransitProblem(
                "Anschluss an Stadtbahn 18 ist laut Live-Daten nicht zu schaffen.",
                certain = false,
                leg = 3,
                why = "Die 12 kommt später, 18 wartet nicht."
            ),
            guide.update(null, at(17, 8)).problem
        )

        guide.live(mapOf(1 to TripStatus(false, 120, 120), 3 to TripStatus(true, null, null)))
        assertEquals(
            TransitProblem("Stadtbahn 18 fällt aus.", certain = true, leg = 3, cancelled = true),
            guide.update(null, at(17, 9)).problem
        )
        assertEquals(at(17, 49), guide.update(null, at(17, 9)).arrival)
    }

    /** The timeline during guidance shows live times and the marker before the next stop to pass. */
    @Test fun theTimelineKnowsTheNextStopAndTheLiveTimesOfEveryLeg() {
        val guide = TransitGuide(connection)
        guide.update(fix(a), at(17, 1))
        guide.live(mapOf(1 to TripStatus(false, 120, 120)))
        val boarded = guide.update(null, at(17, 6))
        assertEquals(0, (boarded.stage as TransitStage.Ride).nextStop)
        val ride = boarded.times[1]
        assertEquals(LegTimes(at(17, 5), 120, at(17, 24), 120, listOf(at(17, 8), at(17, 12), at(17, 17))), ride)
        // Without live data neither delay is known; a walk never has one, but starts when a late ride arrives.
        assertEquals(LegTimes(at(17, 34), null, at(17, 41), null, listOf(at(17, 37))), boarded.times[3])
        assertEquals(LegTimes(at(17, 24), null, at(17, 25), null), boarded.times[2])
        assertEquals(5, boarded.times.size)

        // Gottesweg (17:08 with the delay) is behind, Rudolfplatz (17:12) is next.
        assertEquals(1, (guide.update(null, at(17, 12)).stage as TransitStage.Ride).nextStop)
        val last = guide.update(null, at(17, 21)).stage as TransitStage.Ride
        assertTrue(last.getOffNext)
        assertEquals(3, last.nextStop)
    }

    @Test fun aTransferForeseenToFailIsGoneOnceItsDepartureIsOverEvenByTheClockAlone() {
        // The tram arrives at 17:33:40 by the live data, the walk takes a minute, the Stadtbahn 18 leaves at 17:34.
        val guide = TransitGuide(connection)
        guide.live(mapOf(1 to TripStatus(false, 0, 700)))
        assertEquals(false, guide.update(null, at(17, 10)).problem?.certain)
        assertEquals(false, guide.update(null, at(17, 34, 59)).problem?.certain)
        // A minute after its departure the clock has moved on to the Stadtbahn 18, but nothing says the rider made it.
        val gone = guide.update(null, at(17, 35))
        assertEquals(3, (gone.stage as TransitStage.Ride).leg)
        assertEquals(
            TransitProblem("Anschluss an Stadtbahn 18 verpasst.", certain = true, leg = 3, why = "Die 12 kommt später, 18 wartet nicht."),
            gone.problem
        )
        // The new search starts where the rider is, now, not at the stop the Stadtbahn 18 would arrive at.
        assertEquals(ReplanStart(b, null, at(17, 35)), guide.replanFrom(at(17, 35), b))
    }

    @Test fun aRiderSeenOnTheConnectingLineMadeTheTransferWhateverTheLiveDataSaid() {
        val guide = TransitGuide(connection)
        guide.live(mapOf(1 to TripStatus(false, 0, 700)))
        guide.update(fix(b), at(17, 33, 40))
        guide.update(fix(c), at(17, 33, 50))
        // About 400 m along the line of the Stadtbahn 18: on board.
        val onBoard = MapPoint(c.latitude + 0.15 * (d.latitude - c.latitude), c.longitude + 0.15 * (d.longitude - c.longitude))
        guide.update(fix(onBoard), at(17, 35))
        assertNull(guide.update(fix(onBoard), at(17, 36)).problem)
    }

    @Test fun aRideLeftWithoutTheRiderIsMissedOnlyWhenTheFixesSaySo() {
        val guide = TransitGuide(connection)
        guide.update(fix(a), at(17, 2))
        // Still at the stop: the tram may be late beyond any live data, so only five minutes after its departure is it gone.
        assertNull(guide.update(fix(a), at(17, 7)).problem)
        assertEquals(
            TransitProblem("Stadtbahn 12 verpasst.", certain = true, leg = 1, why = "Die 12 ist ohne dich abgefahren."),
            guide.update(fix(a), at(17, 8)).problem
        )
        assertEquals(ReplanStart(a, null, at(17, 8)), guide.replanFrom(at(17, 8), null))
        // Without a fresh fix nothing is known, and the clock goes on as if on board.
        assertNull(guide.update(null, at(17, 9)).problem)

        // Never at the stop or on the line since the walk ended, and a kilometre away: not on this tram either.
        val elsewhere = TransitGuide(connection)
        val away = MapPoint(a.latitude, a.longitude - 0.015)
        elsewhere.update(fix(home), at(17, 0))
        assertNull(elsewhere.update(fix(away), at(17, 4, 59)).problem)
        assertEquals(
            TransitProblem("Stadtbahn 12 verpasst.", certain = true, leg = 1, why = "Die 12 ist ohne dich abgefahren."),
            elsewhere.update(fix(away), at(17, 5)).problem
        )
    }

    @Test fun aWalkTooSlowForTheRideIsForeseenNotCertain() {
        // 700 m on foot to the tram, planned from 16:53 to 17:03.
        val start = MapPoint(a.latitude - 0.0063, a.longitude)
        val long = connection.copy(
            legs = listOf(
                connection.legs[0].copy(
                    departure = at(16, 53),
                    meters = 700.0,
                    points = listOf(start, a),
                    steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", start, 700.0))
                )
            ) + connection.legs.drop(1)
        )
        val guide = TransitGuide(long)
        assertNull(guide.update(fix(start), at(16, 54)).problem)
        // 400 m to go at 16:58: briskly that is under five minutes, before 17:04, a minute after the tram's departure.
        assertNull(guide.update(fix(MapPoint(a.latitude - 0.0036, a.longitude)), at(16, 58)).problem)
        // Still 300 m to go at 17:01: even briskly that is past 17:04.
        assertEquals(
            TransitProblem("Stadtbahn 12 um 17:03 ist zu Fuß kaum noch zu schaffen.", certain = false, leg = 1),
            guide.update(fix(MapPoint(a.latitude - 0.0027, a.longitude)), at(17, 1)).problem
        )
    }

    @Test fun inATramTheSearchStartsAtTheStopToGetOffAtWithTheLiveArrival() {
        val guide = TransitGuide(connection)
        guide.update(fix(a), at(17, 1))
        guide.live(mapOf(1 to TripStatus(false, 0, 180)))
        guide.update(null, at(17, 10))
        assertEquals(ReplanStart(b, stopB, at(17, 25), ride = 1), guide.replanFrom(at(17, 10), a))
        // Waiting at the stop the search starts where the rider is.
        val waiting = TransitGuide(connection)
        waiting.update(fix(a), at(17, 1))
        assertEquals(ReplanStart(a, null, at(17, 1)), waiting.replanFrom(at(17, 1), a))
    }

    @Test fun aConnectionFoundFromTheStopKeepsTheRideAheadWithWhatIsKnownAboutIt() {
        val guide = TransitGuide(connection)
        guide.update(fix(a), at(17, 1))
        guide.live(mapOf(1 to TripStatus(false, 0, 180)))
        guide.update(null, at(17, 10))
        val bus =
            TransitLeg(
                "BUS", "140", null, null, "Ostheim", TransitStop("Ebertplatz", "B", "nv:e"), TransitStop("Slabystr.", null, "nv:d"),
                at(17, 30), at(17, 40), 2_000.0, listOf(c, d), trip = "nv:t3", serviceDate = "2026-11-24"
            )
        val fresh =
            TransitConnection(
                at(17, 30),
                at(17, 48),
                listOf(bus, connection.legs.last().copy(departure = at(17, 40), arrival = at(17, 48)))
            )
        val next = guide.continueWith(1, fresh)!!
        assertEquals(listOf(connection.legs[1]) + fresh.legs, next.connection.legs)
        val riding = next.update(null, at(17, 11))
        // The live delay of the tram is still known: it arrives at 17:25, not 17:22.
        assertEquals(at(17, 25), (riding.stage as TransitStage.Ride).arrival)
        assertEquals(
            listOf(0 to TripRef("nv:t1", "2026-11-24", "nv:a", "nv:b"), 1 to TripRef("nv:t3", "2026-11-24", "nv:e", "nv:d")),
            next.trips
        )
        // Once off the tram there is no ride left to keep.
        guide.update(null, at(17, 26))
        assertNull(guide.continueWith(1, fresh))
    }

    @Test fun aConnectionGoingOnInTheSameVehicleKeepsItAsOneRide() {
        val guide = TransitGuide(connection)
        guide.update(fix(a), at(17, 1))
        guide.update(fix(MapPoint(50.93, 6.95)), at(17, 12))
        // The tram 12 itself on beyond Ebertplatz to the Slabystr., then the bus 140 on.
        val on = tram12.copy(
            from = stopB,
            to = stopD,
            departure = at(17, 23),
            arrival = at(17, 30),
            points = listOf(b, d),
            stops = listOf(PassedStop("Zoo/Flora", c, at(17, 26)))
        )
        val bus = TransitLeg(
            "BUS", "140", null, null, "Ostheim", stopD, TransitStop("Ostheim", null, "nv:o"),
            at(17, 35), at(17, 45), 2_000.0, listOf(d, goal), trip = "nv:t3", serviceDate = "2026-11-24"
        )
        val next = guide.continueWith(1, TransitConnection(at(17, 23), at(17, 45), listOf(on, bus)))!!
        val ride = next.connection.legs.first()
        assertEquals(listOf("12", "140"), next.connection.rides.map { it.line })
        assertEquals(stopA, ride.from)
        assertEquals(stopD, ride.to)
        assertEquals(at(17, 30), ride.arrival)
        assertEquals(listOf(a, b, d), ride.points)
        // Ebertplatz, where the rider meant to get off, is now a stop passed on the way.
        assertEquals(listOf("Gottesweg", "Rudolfplatz", "Friesenplatz", "Ebertplatz", "Zoo/Flora"), ride.stops.map { it.name })
        // What the fixes showed on the line stays: still in the tram, the stops behind are not counted again.
        val riding = next.update(null, at(17, 13)).stage as TransitStage.Ride
        assertEquals(0, riding.leg)
        assertEquals(at(17, 30), riding.arrival)
        // Another of the connections found, taken now, starts at Ebertplatz, where the search did: the tram ends there again.
        val fromEbertplatz = bus.copy(from = stopB, departure = at(17, 25), points = listOf(b, goal))
        val other = next.continueWith(0, TransitConnection(at(17, 25), at(17, 45), listOf(fromEbertplatz)))!!
        assertEquals(stopB, other.connection.legs.first().to)
        assertEquals(listOf(a, b), other.connection.legs.first().points)
        // Taking the one going on in the tram again joins it once, not twice over the same track.
        val again = next.continueWith(0, TransitConnection(at(17, 23), at(17, 45), listOf(on, bus)))!!
        assertEquals(listOf(a, b, d), again.connection.legs.first().points)
    }

    @Test fun aNewConnectionIsSaidInOneGoWithWhatToDoNow() {
        val announcer = TransitAnnouncer("Stadtbahn 18 fällt aus. Neue Verbindung, Ankunft 17:48.") { 0L }
        val guide = TransitGuide(connection)
        assertEquals(
            "Stadtbahn 18 fällt aus. Neue Verbindung, Ankunft 17:48. " +
                "Zu Fuß zur Haltestelle Zollstockgürtel. Stadtbahn 12 Richtung Merkenich, Gleis 1 um 17:03, ohne Live-Daten.",
            announcer.next(guide.update(fix(home), at(17, 0)))!!.text
        )
        assertEquals(
            "Stadtbahn 12 Richtung Merkenich, Gleis 1 um 17:03, ohne Live-Daten.",
            announcer.next(guide.update(fix(a), at(17, 1)))!!.text
        )
    }

    @Test fun bikeAndRideIsCycledTurnByTurnToTheStopWhereTheBicycleStays() {
        // As MOTIS plans it: the bicycle leg ends at the stop of the first ride, without a walk or a transfer in between.
        val bike = TransitConnection(
            at(16, 50),
            at(17, 49),
            listOf(
                TransitLeg(
                    "BICYCLE", null, null, null, null, null, stopA, at(16, 50), at(17, 0), 1_800.0, listOf(home, a),
                    steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", home, 1_800.0))
                )
            ) + connection.legs.drop(1)
        )
        val guide = TransitGuide(bike)
        val announcer = TransitAnnouncer { 0L }
        fun step(time: Instant, point: MapPoint? = null) = guide.update(point?.let(::fix), time).also { progress ->
            announcer.next(progress)?.let { said += it }
        }
        val cycling = step(at(16, 51), home).stage as TransitStage.Walk
        assertTrue(cycling.cycling && !cycling.transfer)
        assertEquals("Zur Haltestelle Zollstockgürtel", cycling.goal())
        assertTrue(cycling.progress != null)
        assertEquals(
            "Mit dem Rad zur Haltestelle Zollstockgürtel. Rad dort abstellen, " +
                "dann Stadtbahn 12 Richtung Merkenich, Gleis 1 um 17:03, ohne Live-Daten.",
            said.single().text
        )
        // The rides are only the vehicles: the bicycle is no trip to ask about.
        assertEquals(listOf(1, 3), guide.trips.map { it.first })
        // At the stop the bicycle ride is done; then the tram is awaited and the walk after it is a transfer again.
        assertTrue(step(at(17, 1), a).stage is TransitStage.Wait)
        val transfer = step(at(17, 22), b).stage as TransitStage.Walk
        assertTrue(!transfer.cycling && transfer.transfer)
        assertTrue(said.last().text.startsWith("Umsteigen. Zu Fuß zur Haltestelle Ebertplatz."))
    }

    // By bicycle 1 km west along the Kapellenstraße, north, then east to the stop; the rider takes the straight way north instead.
    private val detourStart = MapPoint(50.8900, 6.9440)
    private val detour = TransitConnection(
        at(16, 50),
        at(17, 49),
        listOf(
            TransitLeg(
                "BICYCLE", null, null, null, null, null, stopA, at(16, 50), at(17, 0), 3_700.0,
                listOf(detourStart, MapPoint(50.8900, 6.9300), MapPoint(50.9050, 6.9300), a),
                steps = listOf(
                    RouteStep(Turn.DEPART, "Kapellenstraße", detourStart, 1_000.0),
                    RouteStep(Turn.RIGHT, "Gottesweg", MapPoint(50.8900, 6.9300), 1_700.0),
                    RouteStep(Turn.RIGHT, "Höninger Weg", MapPoint(50.9050, 6.9300), 1_000.0)
                )
            )
        ) + connection.legs.drop(1)
    )

    @Test fun offThePlannedWayTheHeadLeadsStraightToTheStopAndTheTurnsComeBackOnIt() {
        val guide = TransitGuide(detour)
        val announcer = TransitAnnouncer { 0L }
        fun step(time: Instant, point: MapPoint) = guide.update(fix(point), time).also { progress ->
            announcer.next(progress)?.let { said += it }
        }
        fun head(progress: TransitProgress) = progress.head((progress.stage as TransitStage.Walk).progress, progress.at!!, null)

        val start = step(at(16, 51), detourStart)
        assertNull(head(start))
        assertEquals(Turn.RIGHT, (start.stage as TransitStage.Walk).progress!!.next.turn)

        // A single fix off the way may be a stray one, also when the clock ticks on without another fix.
        val stray = step(at(16, 52), MapPoint(50.8950, 6.9440))
        assertNull((stray.stage as TransitStage.Walk).away)
        assertNull((guide.update(null, at(16, 52, 11)).stage as TransitStage.Walk).away)

        val here = MapPoint(50.8970, 6.9440)
        val off = step(at(16, 52, 15), here)
        val away = (off.stage as TransitStage.Walk).away!!
        assertEquals(metersBetween(here, a), away, 1.0)
        assertEquals(GuidanceHead(distanceLabel(away), "Zur Haltestelle Zollstockgürtel"), head(off))
        assertEquals(
            "Abseits des geplanten Wegs. Zur Haltestelle Zollstockgürtel, ${spokenDistance(away)} Luftlinie.",
            said.last().text
        )
        // No stale turn is said while off the way.
        val quiet = said.size
        step(at(16, 52, 30), MapPoint(50.8980, 6.9440))
        assertEquals(quiet, said.size)

        // Back on the planned way its turns lead again, from where the rider joined it.
        val back = step(at(16, 54), MapPoint(50.9050, 6.9350))
        val walk = back.stage as TransitStage.Walk
        assertNull(walk.away)
        assertEquals(Turn.ARRIVE, walk.progress!!.next.turn)
        // Said briefly, not the whole way to the stop once more.
        assertEquals("Wieder auf dem geplanten Weg.", said.last().text)
    }

    @Test fun offThePlannedWayTheRiderAtThePlatformOfTheRideWaitsForIt() {
        val guide = TransitGuide(detour)
        guide.update(fix(detourStart), at(16, 51))
        // On the planned way as far from the stop, the bicycle ride goes on to its end.
        val onWay = MapPoint(50.9050, 6.9425)
        assertTrue(guide.update(fix(onWay), at(16, 55)).stage is TransitStage.Walk)

        val other = TransitGuide(detour)
        other.update(fix(detourStart), at(16, 51))
        // Off the way, at the far end of the platform, 120 m from the stop's point.
        val platform = MapPoint(50.9040, 6.9450)
        assertTrue(metersBetween(platform, a) in TransitGuide.NEAR_STOP..TransitGuide.PLATFORM_METERS)
        assertTrue(other.update(fix(platform), at(16, 55)).stage is TransitStage.Walk)
        assertTrue(other.update(fix(platform), at(16, 55, 15)).stage is TransitStage.Wait)
    }

    @Test fun offThePlannedWayNearTheStopAWalkToARentalBicycleDoesNotEnd() {
        val guide = TransitGuide(rented)
        guide.update(fix(home), at(16, 48))
        val beside = MapPoint(50.9050, 6.9460)
        assertTrue(metersBetween(beside, a) <= TransitGuide.PLATFORM_METERS)
        guide.update(fix(beside), at(16, 49))
        val walk = guide.update(fix(beside), at(16, 49, 15)).stage as TransitStage.Walk
        assertEquals(0, walk.leg)
        assertNotNull(walk.away)
    }

    private val kvb = Rental("KVB Rad", "Zollstock Süd", "Zollstockgürtel/Höninger Weg", link = "https://nxtb.it/p/1")
    private val station = MapPoint(50.9055, 6.9440)

    // As MOTIS plans it: on foot to the rental station, by rental bicycle to the station near the stop, on foot to the stop.
    private val rented = TransitConnection(
        at(16, 48),
        at(17, 49),
        listOf(
            TransitLeg(
                "WALK", null, null, null, null, null, null, at(16, 48), at(16, 50), 100.0, listOf(home, station),
                steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", home, 100.0))
            ),
            TransitLeg(
                "BICYCLE", null, null, null, null, null, null, at(16, 50), at(16, 58), 1_700.0, listOf(station, a),
                steps = listOf(RouteStep(Turn.DEPART, "Höninger Weg", station, 1_700.0)), rental = kvb
            ),
            TransitLeg("WALK", null, null, null, null, null, stopA, at(16, 58), at(17, 0), 60.0, listOf(a, a))
        ) + connection.legs.drop(1)
    )

    @Test fun aRentalBicycleIsPickedUpAtItsStationAndReturnedAtAnotherOneBeforeTheRide() {
        assertTrue(rented.rented)
        val guide = TransitGuide(rented)
        val announcer = TransitAnnouncer { 0L }
        fun step(time: Instant, point: MapPoint? = null) = guide.update(point?.let(::fix), time).also { progress ->
            announcer.next(progress)?.let { said += it }
        }
        val walk = step(at(16, 48), home).stage as TransitStage.Walk
        assertEquals(kvb, walk.pickUp)
        assertEquals("Zur Leihradstation Zollstock Süd", walk.goal())
        assertEquals("Dann Leihrad ausleihen (KVB Rad)", walk.then { "x" })
        assertEquals("Zu Fuß zur Leihradstation Zollstock Süd. Dort ein Rad von KVB Rad ausleihen.", said.single().text)
        val riding = step(at(16, 50), station).stage as TransitStage.Walk
        assertTrue(riding.cycling && riding.pickUp == null)
        assertEquals(kvb, riding.rental)
        assertEquals("Zur Leihradstation Zollstockgürtel/Höninger Weg", riding.goal())
        assertEquals("Leihrad zurückgeben, dann Stadtbahn 12", riding.then { lineOf(it) })
        assertEquals(
            "Mit dem Leihrad zur Station Zollstockgürtel/Höninger Weg. Rad dort zurückgeben, " +
                "dann Stadtbahn 12 Richtung Merkenich, Gleis 1 um 17:03, ohne Live-Daten.",
            said.last().text
        )
        // The own bicycle stays at the stop; a rental one is never "abgestellt" there.
        assertTrue(said.none { it.text.contains("abstellen") })
        assertEquals(listOf(3, 5), guide.trips.map { it.first })
    }

    @Test fun aFreeFloatingBicycleIsLeftWhereTheSystemAllowsOrGivenBackAtAStation() {
        val free = Rental("nextbike", null, null)
        val freeLeg = rented.legs[1].copy(rental = free)
        val stage = TransitStage.Walk(1, null, rented.legs[3], at(17, 3), cycling = true, rental = free)
        assertEquals("Zur Haltestelle Zollstockgürtel", stage.goal())
        assertTrue(freeLeg.rented)
        // nextbike Düsseldorf: back to a station, though the planner names none.
        assertEquals(
            listOf(
                "abstellen, wo es das System erlaubt",
                "an einer Station zurückgeben",
                "an der Ausleihstation zurückgeben",
                "an X zurückgeben"
            ),
            listOf(
                free,
                free.copy(returnTo = "station"),
                free.copy(returnTo = "same_station"),
                free.copy(dropOff = "X", returnTo = "station")
            ).map {
                it.giveBack
            }
        )
    }

    @Test fun withoutAFixUndergroundTheStopsAreCountedByTheClock() {
        val guide = TransitGuide(connection)
        val stops = listOf(
            at(17, 5),
            at(17, 7),
            at(17, 12),
            at(17, 20)
        ).map { (guide.update(null, it).stage as? TransitStage.Ride)?.stopsLeft }
        assertEquals(listOf(4, 3, 2, 1), stops)
    }

    @Test fun aRideWhoseLineIsASinglePointIsCountedByTheClock() {
        val flat = connection.copy(legs = connection.legs.mapIndexed { i, leg -> if (i == 1) leg.copy(points = listOf(a, a)) else leg })
        val guide = TransitGuide(flat)
        guide.update(fix(a), at(17, 1))
        // Right at that point, but a line without length cannot tell how far the tram has come.
        assertEquals(4, (guide.update(fix(a), at(17, 5)).stage as TransitStage.Ride).stopsLeft)
        assertEquals(1, (guide.update(fix(a), at(17, 16)).stage as TransitStage.Ride).stopsLeft)
    }

    // A ride on 28.11.2026: RB from Bonn Hbf, off at Köln West, then on foot to the Stadtbahn. Köln Süd is the stop
    // before Köln West. The line runs straight from stop to stop; the train stands a minute at each one.
    private fun on28(hour: Int, minute: Int, second: Int = 0): Instant =
        LocalDateTime.of(2026, 11, 28, hour, minute, second).atZone(PlanningZone).toInstant()
    private val rbLine = listOf(
        MapPoint(50.7320, 7.0973),
        MapPoint(50.7553, 7.0384),
        MapPoint(50.7898, 7.0028),
        MapPoint(50.8287, 6.9050),
        MapPoint(50.8810, 6.9149),
        MapPoint(50.9236, 6.9386),
        MapPoint(50.9441, 6.9324)
    )
    private val rbDue = listOf(on28(12, 33), on28(12, 38), on28(12, 42), on28(12, 48), on28(12, 53), on28(12, 57), on28(13, 0))
    private val tramStop = MapPoint(50.9425, 6.9345)
    private val friesenplatz = MapPoint(50.9405, 6.9395)
    private val toKoelnWest = TransitConnection(
        on28(12, 33),
        on28(13, 20),
        listOf(
            TransitLeg(
                "RAIL", "RB48", null, null, "Wuppertal Hbf",
                TransitStop(
                    "Bonn Hbf",
                    "1",
                    "de:bonn"
                ),
                TransitStop("Köln West", "2", "de:west"),
                on28(12, 33), on28(13, 0), 26_000.0, rbLine,
                stops = listOf(
                    "Roisdorf",
                    "Sechtem",
                    "Brühl",
                    "Hürth-Kalscheuren",
                    "Köln Süd"
                ).mapIndexed { k, name -> PassedStop(name, rbLine[k + 1], rbDue[k + 1]) },
                trip = "de:rb", serviceDate = "2026-11-28"
            ),
            TransitLeg(
                "WALK", null, null, null, null, TransitStop("Köln West", "2", "de:west"), TransitStop("Hans-Böckler-Platz", null, "de:hbp"),
                on28(13, 0), on28(13, 4), 250.0, listOf(rbLine.last(), tramStop)
            ),
            TransitLeg(
                "TRAM", "5", null, null, "Am Butzweilerhof",
                TransitStop(
                    "Hans-Böckler-Platz",
                    null,
                    "de:hbp"
                ),
                TransitStop("Friesenplatz", null, "de:fp"),
                on28(13, 12), on28(13, 15), 700.0, listOf(tramStop, friesenplatz), trip = "de:5", serviceDate = "2026-11-28"
            ),
            TransitLeg(
                "WALK", null, null, null, null, TransitStop("Friesenplatz", null, "de:fp"), null, on28(13, 15), on28(13, 20), 300.0,
                listOf(friesenplatz, MapPoint(50.9385, 6.9420))
            )
        )
    )

    /** Where the train is at [time] when it runs [late] seconds behind the timetable. */
    private fun train(time: Instant, late: Long): MapPoint {
        for (k in 0 until rbLine.size - 1) {
            val leave = rbDue[k].plusSeconds(late + if (k == 0) 0 else 60)
            val arrive = rbDue[k + 1].plusSeconds(late)
            if (time.isBefore(leave)) return rbLine[k]
            if (time.isBefore(arrive)) {
                val f = (time.epochSecond - leave.epochSecond).toDouble() / (arrive.epochSecond - leave.epochSecond)
                return MapPoint(
                    rbLine[k].latitude + f * (rbLine[k + 1].latitude - rbLine[k].latitude),
                    rbLine[k].longitude + f * (rbLine[k + 1].longitude - rbLine[k].longitude)
                )
            }
        }
        return rbLine.last()
    }

    private class Ridden(val said: List<Pair<Instant, Announcement>>, val stages: Map<Instant, TransitProgress>) {
        fun firstSaid(start: String) = said.firstOrNull { it.second.text.startsWith(start) }?.first
    }

    /** Rides from 12:32 to 13:06 with a step every [step] seconds; [where] gives the position at each step, null where there is none. */
    private fun rideToKoelnWest(status: TripStatus?, step: Long = 15, where: (Instant) -> MapPoint?): Ridden {
        val guide = TransitGuide(toKoelnWest)
        val announcer = TransitAnnouncer { 0L }
        val said = mutableListOf<Pair<Instant, Announcement>>()
        val stages = mutableMapOf<Instant, TransitProgress>()
        status?.let { guide.live(mapOf(0 to it)) }
        var time = on28(12, 32)
        while (time.isBefore(on28(13, 6))) {
            val progress = guide.update(where(time)?.let(::fix), time)
            stages[time] = progress
            announcer.next(progress)?.let { said += time to it }
            time = time.plusSeconds(step)
        }
        return Ridden(said, stages)
    }

    private fun rideStage(ridden: Ridden, time: Instant) = ridden.stages.getValue(time).stage as TransitStage.Ride

    @Test fun aTrainLaterThanKnownIsFollowedByItsPositionSoGettingOffAndTransferComeAtTheRightStop() {
        // 3 minutes late, without live data: by the timetable alone the ride ended at 13:00, while the train stood in Köln Süd.
        // Fixes every second, as the phone gives them: „Jetzt aussteigen“ lasts the few seconds from 200 m to the stop.
        val ridden = rideToKoelnWest(TripStatus(false, null, null), step = 1) { train(it, 180) }
        // 13:00 to 13:01 in Köln Süd: still two stops, no word about getting off or changing.
        assertEquals(2, rideStage(ridden, on28(13, 0)).stopsLeft)
        assertEquals(2, rideStage(ridden, on28(13, 0, 45)).stopsLeft)
        // Getting off is announced once the train has left Köln Süd, changing once it is in Köln West.
        val getOff = ridden.firstSaid("Nächste Haltestelle aussteigen: Köln West.")!!
        assertTrue("$getOff", !getOff.isBefore(on28(13, 1)) && getOff.isBefore(on28(13, 2)))
        // 200 m before Köln West, not a minute before the timetable's 13:00 while the train is still before Köln Süd.
        val soon = ridden.firstSaid("Jetzt aussteigen: Köln West.")!!
        assertTrue("$soon", !soon.isBefore(on28(13, 2, 30)) && soon.isBefore(on28(13, 3)))
        assertEquals(Haptic.ARRIVE, ridden.said.single { it.first == soon }.second.haptic)
        val change = ridden.firstSaid("Umsteigen. Zu Fuß zur Haltestelle Hans-Böckler-Platz.")!!
        assertTrue("$change", !change.isBefore(on28(13, 2, 45)) && !change.isAfter(on28(13, 3, 15)))
        assertTrue(ridden.said.single { it.first == getOff }.second.haptic == Haptic.ARRIVE)
        // The delay seen on the line moves the arrival, which the feed did not know.
        assertTrue("${rideStage(ridden, on28(13, 1, 30)).arrival}", !rideStage(ridden, on28(13, 1, 30)).arrival.isBefore(on28(13, 3)))
        assertNull(ridden.stages.values.firstNotNullOfOrNull { it.problem })
    }

    @Test fun onTimeGettingOffIsAnnouncedWhenLeavingTheStopBeforeNotWhenReachingIt() {
        val ridden = rideToKoelnWest(TripStatus(false, 0, 0), step = 1) { train(it, 0) }
        assertEquals(6, rideStage(ridden, on28(12, 34)).stopsLeft)
        // Standing in Köln Süd from 12:57 to 12:58.
        assertEquals(2, rideStage(ridden, on28(12, 57, 30)).stopsLeft)
        val getOff = ridden.firstSaid("Nächste Haltestelle aussteigen: Köln West.")!!
        assertTrue("$getOff", !getOff.isBefore(on28(12, 58)) && getOff.isBefore(on28(12, 59)))
        val soon = ridden.firstSaid("Jetzt aussteigen: Köln West.")!!
        assertTrue("$soon", !soon.isBefore(on28(12, 59, 30)) && soon.isBefore(on28(13, 0)))
        val change = ridden.firstSaid("Umsteigen.")!!
        assertTrue("$change", !change.isBefore(on28(12, 59, 45)) && !change.isAfter(on28(13, 0, 15)))
    }

    /**
     * „Jetzt aussteigen“ comes within 200 m of the stop on the line, not a stop early; the ride itself ends 150 m before the
     * stop, where the train stands at the platform, so the state shows between the two.
     */
    @Test fun gettingOffNowComesWithin200MetresOnTheLine() {
        val ridden = rideToKoelnWest(TripStatus(false, 0, 0), step = 1) { train(it, 0) }
        val toExit = ridden.stages.mapNotNull { (time, progress) ->
            (progress.stage as? TransitStage.Ride)?.takeIf { it.leg == 0 }?.let { metersBetween(train(time, 0), rbLine.last()) to it }
        }
        assertTrue(toExit.filter { (meters, _) -> meters > TransitGuide.SOON_METERS }.none { it.second.exitSoon })
        assertTrue(toExit.filter { (meters, _) -> meters in 400.0..500.0 }.isNotEmpty())
        val close = toExit.filter { (meters, _) -> meters <= TransitGuide.SOON_METERS }
        assertTrue("$close", close.isNotEmpty() && close.all { it.second.exitSoon } && close.any { it.first in 160.0..190.0 })
    }

    /** Without a position the clock says it from half a minute before the arrival: at 20 seconds before it, not at 60. */
    @Test fun withoutAPositionGettingOffNowComesHalfAMinuteBeforeTheArrival() {
        val byClock = rideToKoelnWest(TripStatus(false, 0, 0), step = 1) { null }
        assertTrue(rideStage(byClock, on28(12, 59, 40)).exitSoon)
        assertFalse(rideStage(byClock, on28(12, 59, 0)).exitSoon)
    }

    @Test fun inATunnelTheClockGoesOnWithTheDelaySeenOnTheLine() {
        // Fixes until 12:50 between Sechtem and Brühl, then none: the 3 minutes seen there carry the count to Köln West.
        val ridden = rideToKoelnWest(TripStatus(false, null, null)) { if (it.isBefore(on28(12, 50, 1))) train(it, 180) else null }
        assertEquals(2, rideStage(ridden, on28(13, 0)).stopsLeft)
        val getOff = ridden.firstSaid("Nächste Haltestelle aussteigen: Köln West.")!!
        assertTrue("$getOff", !getOff.isBefore(on28(13, 0, 30)) && getOff.isBefore(on28(13, 2)))
        // By the clock 30 seconds before the arrival with the delay seen on the line.
        val soon = ridden.firstSaid("Jetzt aussteigen: Köln West.")!!
        assertTrue("$soon", !soon.isBefore(on28(13, 2, 30)) && soon.isBefore(on28(13, 3)))
        val change = ridden.firstSaid("Umsteigen.")!!
        assertTrue("$change", !change.isBefore(on28(13, 3)) && change.isBefore(on28(13, 5)))
    }

    @Test fun fixesBesideTheLineSayNothingAboutTheRideAndTheClockCounts() {
        // Two kilometres east of the line once on board, as with a line drawn far from the track: the timetable counts as before.
        // Off the train at Köln West the fixes are back where the rider is.
        val beside = rideToKoelnWest(TripStatus(false, null, null)) {
            when {
                it.isBefore(on28(12, 33)) -> rbLine.first()
                it.isBefore(on28(13, 0)) -> MapPoint(train(it, 180).latitude, train(it, 180).longitude + 0.03)
                else -> rbLine.last()
            }
        }
        val byClock = rideToKoelnWest(TripStatus(false, null, null)) { null }

        // Up to the end of the ride; on foot afterwards the walk is guided by the fixes, wherever they are.
        fun ride(ridden: Ridden) = ridden.said.filter { !it.first.isAfter(on28(13, 0)) }.map { it.first to it.second.text }
        assertEquals(ride(byClock), ride(beside))
        assertEquals(on28(12, 57, 30), byClock.firstSaid("Nächste Haltestelle aussteigen"))
        assertEquals(on28(12, 59, 30), byClock.firstSaid("Jetzt aussteigen"))
        assertEquals(on28(13, 0), byClock.firstSaid("Umsteigen."))
        assertNull(beside.stages.values.firstNotNullOfOrNull { it.problem })
        // Never at Bonn Hbf or on the line, two kilometres away from the start: that rider is not on the train.
        val elsewhere =
            rideToKoelnWest(TripStatus(false, null, null)) { MapPoint(train(it, 180).latitude, train(it, 180).longitude + 0.03) }
        assertEquals(on28(12, 35), elsewhere.firstSaid("Zug RB48 verpasst."))
    }

    /**
     * A replacement that walks to the same stop keeps the pace the rider's walk was counted with: two plans of one walk differ
     * by a minute, and the screen must not count the same way twice with two times.
     */
    @Test fun aReplacementWalkingToTheSameStopKeepsThePaceOfTheWalkUnderWay() {
        val walk = connection.legs.first()
        val planned = java.time.Duration.between(walk.departure, walk.arrival).seconds
        // The same walk, planned a minute shorter, to another ride from the same stop.
        val faster = walk.copy(departure = walk.departure.plusSeconds(60))
        val other = tram12.copy(trip = "nv:t9", departure = tram12.departure.plusSeconds(600))
        val replacement = TransitConnection(faster.departure, connection.arrival, listOf(faster, other) + connection.legs.drop(2))
        val halfway = MapPoint((home.latitude + a.latitude) / 2, home.longitude)

        val old = TransitGuide(connection)
        val before = (old.update(fix(halfway), at(17, 0)).stage as TransitStage.Walk).progress!!.remainingSeconds
        val kept = TransitGuide(replacement, old.walkPace())
        val after = (kept.update(fix(halfway), at(17, 0)).stage as TransitStage.Walk).progress!!.remainingSeconds
        assertEquals(before, after, 1.0)
        // A second switch, to another ride from that stop, keeps the pace carried over, not the replacement's own.
        val again =
            TransitGuide(replacement.copy(legs = listOf(faster, other.copy(trip = "nv:t10")) + connection.legs.drop(2)), kept.walkPace())
        val third = (again.update(fix(halfway), at(17, 0)).stage as TransitStage.Walk).progress!!.remainingSeconds
        assertEquals(before, third, 1.0)
        // Without the pace the new plan's own minute shorter walk would count.
        val own = (TransitGuide(replacement).update(fix(halfway), at(17, 0)).stage as TransitStage.Walk).progress!!.remainingSeconds
        assertTrue("$own vs $before of $planned s", own < before - 10)
    }
}
