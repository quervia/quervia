package de.quervia.app.map

import de.quervia.app.data.MapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopsTest {
    // Made-up masts around a public square in Köln.
    private val neumarkt = MapPoint(50.9359, 6.9476)
    private fun north(meters: Double) = MapPoint(neumarkt.latitude + meters / 110_574.0, neumarkt.longitude)

    @Test fun mastsOfOneStopAreNamedOnce() {
        val masts = listOf(
            StopMast("Neumarkt", "Neumarkt", north(0.0)),
            StopMast("Neumarkt", "Neumarkt", north(60.0)),
            StopMast("Neumarkt", "Neumarkt", north(150.0)),
            StopMast("Mauritiuskirche", "Mauritiuskirche", north(40.0))
        )
        val shown = groupStops(masts, center = null)
        assertEquals(listOf("Mauritiuskirche", "Neumarkt"), shown.map { it.label })
        // Shown at the mast nearest the middle of its masts.
        assertEquals(north(60.0), shown.single { it.label == "Neumarkt" }.point)
    }

    @Test fun theSameNameFarAwayIsAnotherStopAndUnnamedMastsStayApart() {
        val masts = listOf(
            StopMast("Kirche", "Kirche", north(0.0)),
            StopMast("Kirche", "Kirche", north(2_000.0)),
            StopMast(null, null, north(10.0)),
            StopMast(null, null, north(20.0))
        )
        assertEquals(4, groupStops(masts, center = null).size)
    }

    @Test fun theSameMastFromTwoTilesCountsOnce() {
        val masts = listOf(StopMast(null, null, north(10.0)), StopMast(null, null, north(10.0)))
        assertEquals(1, groupStops(masts, center = null).size)
    }

    @Test fun aStopIsNearWhenOneOfItsMastsIsInTheRing() {
        val masts = listOf(
            StopMast("Rand", "Rand", north(380.0)),
            StopMast("Rand", "Rand", north(500.0)),
            StopMast("Weit", "Weit", north(700.0))
        )
        val shown = groupStops(masts, center = neumarkt).associateBy { it.label }
        assertTrue(shown.getValue("Rand").near)
        assertFalse(shown.getValue("Weit").near)
        assertTrue(groupStops(masts, center = null).none { it.near })
    }

    @Test fun aStopReachingBeyondTheScreenIsShownAtAMastOnIt() {
        // Three masts in a row; the middle one is the usual place, but only the first lies on screen.
        val masts = listOf(
            StopMast("Poststraße", "Poststraße", north(0.0)),
            StopMast("Poststraße", "Poststraße", north(200.0)),
            StopMast("Poststraße", "Poststraße", north(400.0))
        )
        assertEquals(north(200.0), groupStops(masts, center = null).single().point)
        val screen = MapArea(neumarkt.latitude - .001, neumarkt.longitude - .001, neumarkt.latitude + .0005, neumarkt.longitude + .001)
        assertEquals(north(0.0), groupStops(masts, center = null, area = screen).single().point)
    }

    @Test fun mastsNamedByTheirPlatformAreOneStopUnderTheNameTheyShare() {
        // Bonn's bus station as the tiles hold it (2.12.2026): one mast per platform, 5 to 15 m apart, a few metres east of the station.
        val zob = MapPoint(50.7320, 7.0995)
        fun east(meters: Double) = MapPoint(zob.latitude, zob.longitude + meters / (111_320.0 * Math.cos(Math.toRadians(zob.latitude))))
        val platforms = listOf("A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3", "C4", "D1", "D2", "F2", "D1 Ausstieg")
        val masts = platforms.mapIndexed { i, platform ->
            StopMast(
                "Bonn Hauptbahnhof $platform",
                "Bonn Hauptbahnhof $platform",
                east(i * 6.0)
            )
        } +
            StopMast(
                "Bonn Hauptbahnhof",
                "Bonn Hauptbahnhof",
                east(40.0)
            ) + StopMast("Colmantstraße / Hauptbahnhof", "Colmantstraße / Hauptbahnhof", east(-200.0))
        val shown = groupStops(masts, center = null)
        assertEquals(listOf("Bonn Hauptbahnhof", "Colmantstraße / Hauptbahnhof"), shown.map { it.label })
        assertEquals("Bonn Hauptbahnhof", shown[0].name)
    }

    @Test fun aStopsOwnNameKeepsItsNumbersAndLettersWhenNoOtherMastSharesIt() {
        assertEquals(
            listOf("Linie 7", "Siedlung B"),
            groupStops(
                listOf(
                    StopMast("Siedlung B", "Siedlung B", north(0.0)),
                    StopMast("Linie 7", "Linie 7", north(800.0))
                ),
                center = null
            ).map { it.label }
        )
        assertEquals("Hauptbahnhof", stopName("Hauptbahnhof Steig 3"))
        assertEquals("Hauptbahnhof", stopName("Hauptbahnhof Gleis 2"))
        assertEquals("Neumarkt", stopName("Neumarkt"))
        // An abbreviation is part of the name, not a platform.
        assertEquals("Bonn-Beuel Bf", stopName("Bonn-Beuel Bf"))
    }

    @Test fun theSelectedStopIsTheNearestWithinOneStopsSpread() {
        val neumarkt = ShownStop("Neumarkt", "Neumarkt", north(0.0), near = true)
        val church = ShownStop("Mauritiuskirche", "Mauritiuskirche", north(180.0), near = true)
        val stops = listOf(church, neumarkt)
        assertTrue(selectedStop(stops, north(20.0)) === neumarkt)
        assertTrue(selectedStop(stops, north(150.0)) === church)
        assertEquals(null, selectedStop(stops, north(600.0)))
        assertEquals(null, selectedStop(stops, null))
    }
}
