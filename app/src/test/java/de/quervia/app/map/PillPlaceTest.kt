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

    @Test fun whereEveryLegIsShortTheLongestKeepsItsPill() {
        val shorter = track(6.000, 6.010) // 10 px
        val longer = track(6.010, 6.030) // 20 px
        val shown = pillsOnScreen(listOf(pill(shorter), pill(longer)), emptyList(), ::screen, PillRoom(24f, 16f))
        assertEquals(listOf(pill(longer)), shown)
    }

    @Test fun aPillKeepsItsEdgeToTheFreeMap() {
        // The pill's centre 20 px below the free map's top: 14 px of half its height and 8 px of edge do not fit.
        val near = track(6.000, 6.200, latitude = -0.120)
        assertTrue(pillsOnScreen(listOf(pill(near)), emptyList(), ::screen, PillRoom(24f, 16f, free, size, edge = 8f)).isEmpty())
        val clear = track(6.000, 6.200, latitude = -0.122)
        assertEquals(1, pillsOnScreen(listOf(pill(clear)), emptyList(), ::screen, PillRoom(24f, 16f, free, size, edge = 8f)).size)
    }
}
