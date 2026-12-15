package de.quervia.app.map

import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.RouteLook
import de.quervia.app.transit.LineColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NorthNeedleTest {
    @Test fun theNeedleStandsOnlyMoreThanFiveDegreesFromNorth() {
        assertFalse(turnedFromNorth(0.0))
        assertFalse(turnedFromNorth(5.0))
        assertFalse(turnedFromNorth(355.0))
        assertFalse(turnedFromNorth(-4.0))
        assertTrue(turnedFromNorth(5.5))
        assertTrue(turnedFromNorth(354.0))
        assertTrue(turnedFromNorth(180.0))
        assertTrue(turnedFromNorth(-90.0))
    }

    @Test fun anOpenOfferFramesTheWalkItsStopAndAPieceOfTheOfferedTrack() {
        val line = LineColors(0, 0)
        val vehicle = MapPoint(50.9300, 6.9500)
        val exit = MapPoint(50.9410, 6.9580)
        val boarding = MapPoint(50.9430, 6.9590)
        // The offered ride runs 2 km north from its stop, a point about every 100 m.
        val offered = (0..20).map { MapPoint(50.9430 + it * .0009, 6.9590) }
        val route = MapRoute(
            listOf(
                MapLeg(listOf(vehicle, exit), street = false, line = line, look = RouteLook.RIDE),
                MapLeg(listOf(exit, boarding), street = true, look = RouteLook.WALK),
                MapLeg(offered, street = false, line = line, look = RouteLook.OFFERED)
            )
        )
        val framed = offerFrame(route, vehicle)
        assertTrue(exit in framed && boarding in framed)
        // About 1.5 km from the vehicle to the stop: 30 % of that, some 450 m, of the offered track, not all 2 km.
        val reach = framed.filter { it in offered }.maxOf { metersBetween(boarding, it) }
        assertTrue("$reach m", reach in 400.0..600.0)
        assertEquals(emptyList<MapPoint>(), offerFrame(MapRoute(route.legs.take(2)), vehicle))
    }
}
