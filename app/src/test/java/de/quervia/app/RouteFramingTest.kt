package de.quervia.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the map moves to a route: free map is 1000 x 600 px between the search card and the sheet. */
class RouteFramingTest {
    private fun framing(vararg points: Pair<Float, Float>, zoomedIn: Boolean = false) =
        needsFraming(points.toList(), left = 40f, top = 300f, right = 1040f, bottom = 900f, zoomedIn = zoomedIn)

    @Test fun aRouteSqueezedIntoAFewPixelsOfAMapOfTheWholeCountryIsZoomedInTo() {
        // Köln–Bonn on the start view of Germany (#217): all points on free map, but only about 10 px apart.
        assertTrue(framing(520f to 590f, 524f to 600f, 517f to 598f))
    }

    @Test fun aRouteFillingAGoodPartOfTheFreeMapStaysWhereItIs() {
        // A quarter of the width is enough, so switching to a slightly shorter connection does not move the map.
        assertFalse(framing(300f to 590f, 560f to 600f))
        assertFalse(framing(500f to 320f, 520f to 480f))
    }

    @Test fun aPointOutsideTheFreeMapAlwaysMovesTheMap() {
        assertTrue(framing(500f to 590f, 520f to 250f))
        assertTrue(framing(500f to 590f, 30f to 600f))
        assertTrue(framing(500f to 590f, 520f to 905f, zoomedIn = true))
    }

    @Test fun aShortRouteOnAMapAtStreetLevelIsNotZoomedFurther() {
        assertFalse(framing(520f to 590f, 524f to 600f, zoomedIn = true))
    }

    @Test fun aSinglePointOnFreeMapHasNothingToShowLarger() {
        assertFalse(framing(520f to 590f))
        assertFalse(framing(520f to 590f, 520f to 590f))
        assertFalse(framing())
    }

    // #264: the ring of five minutes on foot (400 m) fits the free map at its shorter side, with 16 dp (here 42 px) to spare.
    @Test fun theWalkRingFitsTheShorterSideOfTheFreeMap() {
        // At zoom 15 the ring is 400 m × 1.5 px = 600 px wide in radius: upright on 1080 px wide free map it needs to zoom out,
        // to a radius of 540 − 42 = 498 px.
        val upright = ringZoom(15.0, 1.5, 1080f, 1400f, 42f)!!
        assertEquals(498.0, 1.5 * WALK_RING_METERS * Math.pow(2.0, upright - 15.0), .01)
        // Across the height is the shorter side.
        val across = ringZoom(15.0, 1.5, 1700f, 800f, 42f)!!
        assertEquals(358.0, 1.5 * WALK_RING_METERS * Math.pow(2.0, across - 15.0), .01)
        assertTrue(across < upright)
        // A large free map allows zooming in further; the caller keeps street level as the closest view.
        assertTrue(ringZoom(15.0, 1.5, 3000f, 3000f, 42f)!! > 15.0)
        // Without room or measure there is nothing to fit.
        assertNull(ringZoom(15.0, 1.5, 80f, 800f, 42f))
        assertNull(ringZoom(15.0, 0.0, 1080f, 1400f, 42f))
        // The view on the own position stays between zoom 14 and 15 (#264): below 14 the map loses its names and stops.
        assertEquals(14.5, ringStartZoom(14.5, 15.0), 0.0)
        assertEquals(15.0, ringStartZoom(15.6, 15.0), 0.0)
        assertEquals(14.0, ringStartZoom(13.8, 15.0), 0.0)
        assertEquals(15.0, ringStartZoom(null, 15.0), 0.0)
        // A view the user had closer than street level is kept as the upper end.
        assertEquals(16.0, ringStartZoom(17.0, 16.0), 0.0)
        // MapLibre's world is 512 dp wide at zoom 0: at the equator a metre is 512 / 40 075 km dp there, in Köln 1 / cos(51°) as much.
        assertEquals(2.625 * 512 * 32768 / 40_075_016.686, pixelsPerMeter(15.0, 0.0, 2.625f), 1e-9)
        assertEquals(pixelsPerMeter(15.0, 0.0, 1f) / Math.cos(Math.toRadians(50.94)), pixelsPerMeter(15.0, 50.94, 1f), 1e-9)
    }
}
