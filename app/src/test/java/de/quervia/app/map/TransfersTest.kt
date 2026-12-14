package de.quervia.app.map

import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapStop
import de.quervia.app.transit.LineColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransfersTest {
    private val tram = LineColors(0xffd6007f.toInt(), 0xffffffff.toInt())
    private val train = LineColors(0xffff6319.toInt(), 0xffffffff.toInt())

    // A tram stop and a railway station about 750 m apart, as a transfer on foot in Cologne.
    private val tramStop = MapPoint(50.9298, 6.9395)
    private val station = MapPoint(50.9246, 6.9330)
    private val walk = MapStop(tramStop, tram, transfer = MapStop(station, train))

    // Two platforms of one station, about 20 m apart.
    private val platforms = MapStop(station, tram, transfer = MapStop(MapPoint(50.92478, 6.9330), train))

    @Test fun aWalkBetweenStopsFarApartIsTwoStopsNotABar() {
        // At street level 750 m are hundreds of dp: two dots, no capsule.
        assertFalse(drawnAsCapsule(walk, 16.0))
        assertEquals(listOf(MapStop(tramStop, tram), MapStop(station, train)), dotStops(listOf(walk), 16.0))
        assertEquals(emptyList<MapStop>(), capsuleStops(listOf(walk), 16.0))
    }

    @Test fun theSameWalkIsOnePlaceOnceZoomedOut() {
        // At zoom 9.5 a dp is about 70 m at this latitude: the two stops lie about 11 dp apart and read as one place.
        assertTrue(drawnAsCapsule(walk, 9.5))
        assertEquals(emptyList<MapStop>(), dotStops(listOf(walk), 9.5))
        assertEquals(listOf(walk), capsuleStops(listOf(walk), 9.5))
    }

    @Test fun theRuleTurnsAtSixteenDpOnTheScreen() {
        val meters = metersBetween(tramStop, station)
        val latitude = (tramStop.latitude + station.latitude) / 2
        // The zoom at which the two stops lie exactly 16 dp apart.
        val edge = kotlin.math.log2(CAPSULE_MAX_DP / (meters * pixelsPerMeter(0.0, latitude, 1f)))
        assertTrue(drawnAsCapsule(walk, edge - .01))
        assertFalse(drawnAsCapsule(walk, edge + .01))
    }

    @Test fun platformsOfOneStationKeepTheirCapsuleOnTheTripsMap() {
        // 20 m at zoom 14 are about 7 dp.
        assertTrue(drawnAsCapsule(platforms, 14.0))
        assertEquals(listOf(platforms), capsuleStops(listOf(platforms), 14.0))
    }

    @Test fun oneAndTheSameStopIsAlwaysOnePlace() {
        val same = MapStop(station, tram, transfer = MapStop(station, train))
        assertTrue(drawnAsCapsule(same, 20.0))
    }

    @Test fun aTransferTooShortForTheTilesIsARingOfTheCapsulesSize() {
        // About 180 m between Köln Hbf and the tram stop below it: at zoom 6.5 the tiles of zoom 6 drop a line of 0.3 dp.
        val hbf = MapStop(MapPoint(50.9430, 6.9590), train, transfer = MapStop(MapPoint(50.9415, 6.9580), tram))
        assertTrue(drawnAsCapsule(hbf, 6.5))
        assertTrue(capsuleAsRing(hbf, 6.5))
        assertEquals(listOf(hbf), capsuleStops(listOf(hbf), 6.5))
        // From zoom 9 it is a few dp long and keeps its line.
        assertFalse(capsuleAsRing(hbf, 9.0))
        assertFalse(capsuleAsRing(walk, 9.5))
        assertFalse(capsuleAsRing(MapStop(tramStop, tram), 6.0))
    }

    @Test fun aStopOfARideIsAlwaysADot() {
        val board = MapStop(tramStop, tram)
        assertFalse(drawnAsCapsule(board, 16.0))
        assertEquals(listOf(board), dotStops(listOf(board), 16.0))
    }
}
