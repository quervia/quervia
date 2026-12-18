package de.quervia.app.map

import de.quervia.app.data.MapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.geometry.VisibleRegion
import org.maplibre.geojson.Point

class SeenAreaTest {
    // A screen on the ground turned by 45°, so its corners are not a box of latitudes and longitudes.
    private val seen = SeenArea(listOf(MapPoint(1.0, 0.0), MapPoint(0.0, 1.0), MapPoint(-1.0, 0.0), MapPoint(0.0, -1.0)))

    @Test fun aLineLeavingAndComingBackIsTwoPieces() {
        // West to east through the middle, out past the east corner, then back in from the north.
        val line = listOf(MapPoint(0.0, -0.5), MapPoint(0.0, 2.0), MapPoint(0.5, 2.0), MapPoint(0.5, 0.0))
        val pieces = seen.pieces(line)
        assertEquals(2, pieces.size)
        assertEquals(MapPoint(0.0, -0.5), pieces[0].first())
        assertEquals(1.0, pieces[0].last().longitude, 1e-9)
        assertEquals(0.5, pieces[1].first().longitude, 1e-9)
        assertEquals(MapPoint(0.5, 0.0), pieces[1].last())
    }

    @Test fun aLineWhollyInViewIsOnePieceOfItsOwnPoints() {
        val line = listOf(MapPoint(0.0, 0.0), MapPoint(0.2, 0.1), MapPoint(-0.2, 0.3))
        assertEquals(listOf(line), seen.pieces(line))
        assertTrue(seen.contains(MapPoint(0.4, 0.4)))
        assertFalse(seen.contains(MapPoint(0.6, 0.6)))
    }

    @Test fun visibleRegionWithNullCornersFallsBackWithoutThrowing() {
        val area = seenAreaOf(null, null, LatLng(50.9, 7.0), LatLng(50.9, 6.9))
        assertTrue(area.corners.isEmpty())
        val line = listOf(MapPoint(50.9, 6.9), MapPoint(50.95, 6.95))
        assertEquals(listOf(line), area.pieces(line))
        assertTrue(area.contains(MapPoint(50.9, 6.9)))
        assertTrue(seenAreaOf(null).corners.isEmpty())
    }

    @Test fun visibleRegionWithUnwrappedWorldLongitudesWrapsIntoValidMapPoints() {
        val world = VisibleRegion(
            LatLng(60.0, -210.0),
            LatLng(60.0, 210.0),
            LatLng(-60.0, -210.0),
            LatLng(-60.0, 210.0),
            LatLngBounds.from(60.0, 180.0, -60.0, -180.0)
        )
        val area = seenAreaOf(world)
        assertEquals(4, area.corners.size)
        assertEquals(150.0, area.corners[0].longitude, 1e-9)
        assertEquals(-150.0, area.corners[1].longitude, 1e-9)
        assertEquals(-150.0, area.corners[2].longitude, 1e-9)
        assertEquals(150.0, area.corners[3].longitude, 1e-9)
    }

    @Test fun coordinateConversionWrapsAntimeridianClampsPolesAndRejectsNonFinite() {
        val eastWrap = LatLng(12.5, 181.25).toMapPoint()
        assertNotNull(eastWrap)
        assertEquals(12.5, eastWrap!!.latitude, 1e-9)
        assertEquals(-178.75, eastWrap.longitude, 1e-9)

        val westWrap = LatLng(-12.5, -181.25).toMapPoint()
        assertNotNull(westWrap)
        assertEquals(-12.5, westWrap!!.latitude, 1e-9)
        assertEquals(178.75, westWrap.longitude, 1e-9)

        assertEquals(0.0, LatLng(0.0, 360.0).toMapPoint()!!.longitude, 1e-9)
        assertEquals(0.0, LatLng(0.0, -360.0).toMapPoint()!!.longitude, 1e-9)
        assertEquals(180.0, LatLng(0.0, 180.0).toMapPoint()!!.longitude, 1e-9)
        assertEquals(-180.0, LatLng(0.0, -180.0).toMapPoint()!!.longitude, 1e-9)

        val northPole = mapPointOf(92.0, 545.0)
        assertEquals(90.0, northPole!!.latitude, 1e-9)
        assertEquals(-175.0, northPole.longitude, 1e-9)

        val southPole = Point.fromLngLat(-545.0, -92.0).toMapPoint()
        assertEquals(-90.0, southPole!!.latitude, 1e-9)
        assertEquals(175.0, southPole.longitude, 1e-9)

        assertNull(mapPointOf(Double.NaN, 7.0))
        assertNull(mapPointOf(50.0, Double.POSITIVE_INFINITY))
        assertNull(mapPointOf(Double.NEGATIVE_INFINITY, 7.0))
    }

    @Test fun circleReachStaysValidAcrossAntimeridianAndPoles() {
        val acrossEast = circleReach(MapPoint(0.0, 179.999), 500.0)
        assertEquals(4, acrossEast.size)
        assertTrue(acrossEast[1].longitude < -179.0)

        val acrossWest = circleReach(MapPoint(0.0, -179.999), 500.0)
        assertEquals(4, acrossWest.size)
        assertTrue(acrossWest[3].longitude > 179.0)

        val nearNorthPole = circleReach(MapPoint(89.999, 10.0), 500.0)
        assertEquals(4, nearNorthPole.size)
        assertEquals(90.0, nearNorthPole[0].latitude, 1e-9)

        val atSouthPole = circleReach(MapPoint(-90.0, -170.0), 500.0)
        assertEquals(4, atSouthPole.size)
        assertEquals(-90.0, atSouthPole[2].latitude, 1e-9)

        assertEquals(listOf(MapPoint(50.0, 7.0)), circleReach(MapPoint(50.0, 7.0), Double.NaN))
    }
}
