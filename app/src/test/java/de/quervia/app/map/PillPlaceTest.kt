package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.RoutePill
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.LineState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PillPlaceTest {
    // A flat screen: a thousandth of a degree is a pixel.
    private fun screen(point: MapPoint) = Offset((point.longitude * 1000).toFloat(), (-point.latitude * 1000).toFloat())
    private val line = LineColors(0, 0)
    private fun track(from: Double, to: Double, latitude: Double = 50.0) = (0..10).map { MapPoint(latitude, from + (to - from) * it / 10) }
    private fun pill(points: List<MapPoint>, state: LineState = LineState.AHEAD) =
        RoutePill("16", line, state, points[points.size / 2], leg = points)
    private fun ride(points: List<MapPoint>, look: RouteLook) = MapLeg(points, street = false, line = line, look = look)

    @Test fun aLegShorterThanTheLeastOnScreenHasNoPill() {
        val short = track(6.000, 6.020) // 20 px
        val long = track(6.020, 6.200) // 180 px
        val shown = pillsOnScreen(listOf(pill(short), pill(long)), emptyList(), ::screen, PillRoom(24f, 16f))
        assertEquals(listOf(pill(long)), shown)
    }

    @Test fun aPillStandsOnItsOwnLeg() {
        val leg = track(6.000, 6.200)
        val shown = pillsOnScreen(listOf(pill(leg)), emptyList(), ::screen, PillRoom(24f, 16f)).single()
        val on = leg.map(::screen).zipWithNext(::Segment).minOf { it.distanceTo(screen(shown.at)) }
        assertTrue("$on px from its leg", on < .5f)
    }

    @Test fun aCancelledRideUnderAnOfferedOneHasNoPill() {
        val leg = track(6.000, 6.200)
        val cancelled = pill(leg, LineState.CANCELLED)
        val shown = pillsOnScreen(listOf(cancelled), listOf(ride(leg, RouteLook.OFFERED)), ::screen, PillRoom(24f, 16f))
        assertTrue(shown.isEmpty())
    }

    @Test fun aCancelledRidesPillMovesToWhereItsStrokeShowsByItself() {
        val leg = track(6.000, 6.200)
        // The offered ride shares the first half of the track and then turns away.
        val offered = track(6.000, 6.100) + MapPoint(50.3, 6.1)
        val cancelled = pill(leg, LineState.CANCELLED)
        val shown = pillsOnScreen(listOf(cancelled), listOf(ride(offered, RouteLook.OFFERED)), ::screen, PillRoom(24f, 16f)).single()
        val away = offered.map(::screen).zipWithNext(::Segment).minOf { it.distanceTo(screen(shown.at)) }
        assertTrue("$away px from the offered ride", away >= 16f)
        val on = leg.map(::screen).zipWithNext(::Segment).minOf { it.distanceTo(screen(shown.at)) }
        assertTrue(on < .5f)
        assertEquals(LineState.CANCELLED, shown.state)
    }

    @Test fun atAForkTwoPillsKeepTheirDistanceAndTheCancelledOneMovesOnAlongItsOwnTrack() {
        // An offered ride and a cancelled one leave the same stop; the offer turns north after 60 px, the cancelled runs on east.
        val cancelledLeg = track(6.000, 6.300)
        val offeredLeg = track(6.000, 6.060) + MapPoint(50.3, 6.060)
        val size = { _: RoutePill -> Size(40f, 24f) }
        val offered = RoutePill("9", line, LineState.OFFERED, offeredLeg.first(), nearBoarding = true, leg = offeredLeg)
        val cancelled = RoutePill("18", line, LineState.CANCELLED, cancelledLeg[1], leg = cancelledLeg)
        val room = PillRoom(24f, 16f, size = size, keepOff = KeepOff(pillsApart = 24f))
        val shown = pillsOnScreen(listOf(cancelled, offered), listOf(ride(offeredLeg, RouteLook.OFFERED)), ::screen, room)
        assertEquals(listOf("18", "9"), shown.map { it.label })
        val (struck, offer) = shown.map { room.box(it, screen(it.at)) }
        assertTrue("${struck.distanceTo(offer)} px apart", struck.distanceTo(offer) >= 24f)
        // The offered ride's track runs through neither box but its own.
        offeredLeg.map(::screen).zipWithNext(::Segment).forEach { assertTrue(!it.crosses(struck)) }
    }

    @Test fun aPillKeepsItsRoomFromAWalksDots() {
        // The ride runs east; a walk comes down from the north and meets it at its middle, where the pill would stand.
        val leg = track(6.000, 6.200)
        val walk = MapLeg(listOf(MapPoint(50.100, 6.100), MapPoint(50.0, 6.100)), street = true, look = RouteLook.WALK)
        val shown = pillsOnScreen(
            listOf(pill(leg)),
            listOf(walk, ride(leg, RouteLook.RIDE)),
            ::screen,
            PillRoom(24f, 16f, size = size, keepOff = KeepOff(walkClear = 10f))
        ).single()
        val box = PillRoom(24f, 16f, size = size).box(shown, screen(shown.at))
        val away = walk.points.map(::screen).zipWithNext(::Segment).minOf { it.distanceTo(box) }
        assertTrue("$away px from the walk", away >= 10f)
    }

    @Test fun aPillMovesAlongItsTrackOffTheInsetsHairline() {
        // The inset's hairline comes down across the middle of the ride, where the pill would stand.
        val leg = track(6.000, 6.200)
        val hairline = Segment(Offset(6_100f, -50_100f), Offset(6_100f, -49_900f))
        val room = PillRoom(24f, 16f, size = size, keepOff = KeepOff(walkClear = 10f, lines = listOf(hairline)))
        val shown = pillsOnScreen(listOf(pill(leg)), listOf(ride(leg, RouteLook.RIDE)), ::screen, room).single()
        val box = room.box(shown, screen(shown.at))
        assertTrue("${hairline.distanceTo(box)} px from the hairline", hairline.distanceTo(box) >= 10f)
        val on = leg.map(::screen).zipWithNext(::Segment).minOf { it.distanceTo(screen(shown.at)) }
        assertTrue(on < .5f)
    }

    @Test fun aPillStaysOffACardOverTheMap() {
        val leg = track(6.000, 6.200)
        val card = Rect(6_060f, -50_200f, 6_140f, -49_800f)
        val room = PillRoom(24f, 16f, size = size, keepOff = KeepOff(covers = listOf(card)))
        val shown = pillsOnScreen(listOf(pill(leg)), listOf(ride(leg, RouteLook.RIDE)), ::screen, room).single()
        assertTrue(!room.box(shown, screen(shown.at)).overlaps(card))
    }

    private val free = Rect(0f, 100f, 10000f, 1000f)
    private val size = { _: RoutePill -> Size(56f, 28f) }

    @Test fun aPillThatWouldStandCutAtTheFreeMapsEdgeIsLeftOut() {
        val under = track(6.000, 6.200, latitude = -0.105) // 105 px: 5 px below the free map's top, the pill's centre
        val shown = pillsOnScreen(listOf(pill(under)), emptyList(), ::screen, PillRoom(24f, 16f, free, size))
        assertTrue(shown.isEmpty())
    }

    @Test fun aPillWithRoomAroundItStays() {
        val leg = track(6.000, 6.200, latitude = -0.200)
        val shown = pillsOnScreen(listOf(pill(leg)), emptyList(), ::screen, PillRoom(24f, 16f, free, size))
        assertEquals(1, shown.size)
    }

    @Test fun aCancelledRidesPillMovesFromTheEdgeToWhereItStandsWhole() {
        // The leg rises from 105 px, where a pill would be cut at the top, to 300 px.
        val leg = (0..10).map { MapPoint(-(0.105 + 0.195 * it / 10), 6.0 + 0.02 * it) }
        val cancelled = RoutePill("16", line, LineState.CANCELLED, leg.first(), leg = leg)
        val shown = pillsOnScreen(listOf(cancelled), emptyList(), ::screen, PillRoom(24f, 16f, free, size)).single()
        assertTrue(screen(shown.at).y >= free.top + 14f)
    }

    @Test fun whereEveryLegIsShortNoneHasAPill() {
        val shorter = track(6.000, 6.010) // 10 px
        val longer = track(6.010, 6.030) // 20 px
        val shown = pillsOnScreen(listOf(pill(shorter), pill(longer)), emptyList(), ::screen, PillRoom(24f, 16f))
        assertTrue(shown.isEmpty())
    }

    @Test fun aPillKeepsItsEdgeToTheFreeMap() {
        // The pill's centre 20 px below the free map's top: 14 px of half its height and 8 px of edge do not fit.
        val near = track(6.000, 6.200, latitude = -0.120)
        assertTrue(pillsOnScreen(listOf(pill(near)), emptyList(), ::screen, PillRoom(24f, 16f, free, size, edge = 8f)).isEmpty())
        val clear = track(6.000, 6.200, latitude = -0.122)
        assertEquals(1, pillsOnScreen(listOf(pill(clear)), emptyList(), ::screen, PillRoom(24f, 16f, free, size, edge = 8f)).size)
    }

    private fun boarded(points: List<MapPoint>) = RoutePill("16", line, LineState.AHEAD, points.first(), nearBoarding = true, leg = points)

    @Test fun theFirstPillSitsOnItsTrackAtLeastTheLeastPastTheStop() {
        val leg = track(6.000, 6.200, latitude = -0.300)
        val shown = pillsOnScreen(listOf(boarded(leg)), emptyList(), ::screen, PillRoom(24f, 16f, free, size)).single()
        val at = screen(shown.at)
        val stop = screen(leg.first())
        val box = Rect(at.x - 28f, at.y - 14f, at.x + 28f, at.y + 14f)
        assertTrue("$box from $stop", box.distanceTo(stop) >= 24f)
        // As close past the stop as that allows: within a step of it.
        assertTrue("$box from $stop", box.distanceTo(stop) < 30f)
        val on = leg.map(::screen).zipWithNext(::Segment).minOf { it.distanceTo(at) }
        assertTrue(on < .5f)
    }

    @Test fun aPillNeverLiesOnAWalkOrBesideThePosition() {
        val leg = track(6.000, 6.200, latitude = -0.300)
        // A walk crosses the track 60 px past the stop, the position stands 120 px past it.
        val walk = MapLeg(listOf(MapPoint(-0.250, 6.060), MapPoint(-0.350, 6.060)), street = true, look = RouteLook.WALK)
        val position = screen(MapPoint(-0.300, 6.120))
        val shown = pillsOnScreen(
            listOf(boarded(leg)),
            listOf(walk),
            ::screen,
            PillRoom(24f, 16f, free, size, keepOff = KeepOff(listOf(position)))
        )
            .single()
        val at = screen(shown.at)
        val box = Rect(at.x - 28f, at.y - 14f, at.x + 28f, at.y + 14f)
        assertTrue("$box on the walk", walk.points.map(::screen).zipWithNext(::Segment).none { it.crosses(box) })
        assertTrue("$box beside the position", box.distanceTo(position) >= 16f)
    }

    @Test fun aPillKeeps16PixelsFromThePositionsHaloAndStaysOffTheControls() {
        val leg = track(6.000, 6.200, latitude = -0.300)
        // The position with a halo of 40 px across stands on the track 60 px past the stop; a control lies 160 to 220 px past it.
        val center = screen(MapPoint(-0.300, 6.060))
        val halo = Rect(center, 20f)
        val control = Rect(screen(MapPoint(-0.300, 6.160)).x, 270f, screen(MapPoint(-0.300, 6.220)).x, 330f)
        val shown = pillsOnScreen(
            listOf(boarded(leg)),
            emptyList(),
            ::screen,
            PillRoom(24f, 16f, free, size, keepOff = KeepOff(halos = listOf(halo), covers = listOf(control)))
        ).single()
        val at = screen(shown.at)
        val box = Rect(at.x - 28f, at.y - 14f, at.x + 28f, at.y + 14f)
        assertTrue("$box from the halo $halo", box.distanceTo(halo) >= 16f)
        assertTrue("$box on the control $control", !box.overlaps(control))
    }

    @Test fun aPillNeverLiesOnAnotherRide() {
        val leg = track(6.000, 6.200, latitude = -0.300)
        // Another line runs along the first half of the track.
        val other = MapLeg(track(6.000, 6.100, latitude = -0.300), street = false, line = LineColors(1, 0), look = RouteLook.RIDE)
        val shown = pillsOnScreen(listOf(pill(leg)), listOf(other), ::screen, PillRoom(24f, 16f, free, size)).single()
        assertTrue(screen(shown.at).x - 28f > screen(MapPoint(-0.300, 6.100)).x)
    }

    @Test fun aStraightRideOfAnotherLineMeetingTheTrackAtItsStopsIsAnotherRide() {
        val leg = track(6.000, 6.200, latitude = -0.300)
        // Two points, both stops of the track: no points in between to tell it from a piece of the pill's own leg.
        val straight = listOf(leg.last(), leg[2])
        val other = MapLeg(straight, street = false, line = LineColors(1, 0), look = RouteLook.SCHEMATIC)
        assertTrue(pillsOnScreen(listOf(boarded(leg)), listOf(other), ::screen, PillRoom(24f, 16f, free, size)).isEmpty())
        // The same piece of its own line is the part of the leg ahead, which the pill may stand on.
        val ahead = MapLeg(straight, street = false, line = line, look = RouteLook.RIDE)
        assertEquals(1, pillsOnScreen(listOf(boarded(leg)), listOf(ahead), ::screen, PillRoom(24f, 16f, free, size)).size)
    }

    @Test fun aPlacedPillIsStillTheBoardingOne() {
        val leg = track(6.000, 6.200, latitude = -0.300)
        val shown = pillsOnScreen(listOf(boarded(leg)), emptyList(), ::screen, PillRoom(24f, 16f, free, size)).single()
        assertTrue(shown.at != leg.first() && shown.isOneOf(listOf(boarded(leg))))
        assertTrue(!pill(leg).isOneOf(listOf(boarded(leg))))
    }

    @Test fun aPillKeepsOffTheStopsNames() {
        val leg = track(6.000, 6.200, latitude = -0.300)
        // A name stands on the track from 20 to 120 px past the stop: the pill goes past it.
        val name = Rect(screen(MapPoint(-0.300, 6.020)).x, 280f, screen(MapPoint(-0.300, 6.120)).x, 320f)
        for (pill in listOf(boarded(leg), pill(leg, LineState.CANCELLED))) {
            val shown = pillsOnScreen(
                listOf(pill),
                emptyList(),
                ::screen,
                PillRoom(24f, 16f, free, size, keepOff = KeepOff(covers = listOf(name)))
            ).single()
            val at = screen(shown.at)
            assertTrue("${pill.state} at $at", !Rect(at.x - 28f, at.y - 14f, at.x + 28f, at.y + 14f).overlaps(name))
        }
    }

    @Test fun aLegRunningBehindATiltedCameraIsPlacedOnlyWhereItIsInView() {
        // From near the bottom of the free map north and on behind the camera, past latitude 0: the camera mirrors the far end
        // below the screen, as if the leg ran off downwards.
        val leg = listOf(MapPoint(-0.950, 6.000), MapPoint(0.500, 6.000))
        fun tilted(point: MapPoint) = if (point.latitude > 0.0) Offset(6000f, 3000f) else screen(point)
        val view = SeenArea(listOf(MapPoint(0.0, 5.0), MapPoint(0.0, 7.0), MapPoint(-2.0, 7.0), MapPoint(-2.0, 5.0)).map { it.latLng() })
        val cancelled = pill(leg, LineState.CANCELLED)
        assertTrue(pillsOnScreen(listOf(cancelled), emptyList(), ::tilted, PillRoom(24f, 16f, free, size)).isEmpty())
        val shown = pillsOnScreen(listOf(cancelled), emptyList(), ::tilted, PillRoom(24f, 16f, free, size), view).single()
        assertTrue(shown.at.latitude in -0.950..0.0)
        assertEquals(1, pillsOnScreen(listOf(boarded(leg)), emptyList(), ::tilted, PillRoom(24f, 16f, free, size), view).size)
    }

    @Test fun withLessThanTheLeastOfItsLegBesidesItAPillIsLeftOut() {
        // 70 px of track for a pill 56 px wide: 14 px besides it.
        val leg = track(6.000, 6.070, latitude = -0.300)
        assertTrue(pillsOnScreen(listOf(pill(leg)), emptyList(), ::screen, PillRoom(24f, 16f, free, size)).isEmpty())
    }
}
