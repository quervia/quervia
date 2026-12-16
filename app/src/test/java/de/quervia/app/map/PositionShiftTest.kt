package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PositionShiftTest {
    private val room = DiscRoom(disc = 20f, clear = 8f, most = 48f)

    private fun shift(at: Float, keep: Float = 500f, keepIn: ClosedFloatingPointRange<Float> = 20f..980f) =
        positionShift(at, 0f..1000f, keep, keepIn, room)

    @Test fun aDiscWholeOnTheMapOrWhollyOffItStays() {
        assertNull(shift(20f))
        assertNull(shift(500f))
        assertNull(shift(-20f))
        assertNull(shift(1020f))
    }

    @Test fun aDiscCutByTheEdgeMovesTheShorterWayInOrOut() {
        // Its middle 2 px inside: 26 px in, with the clearance, or 22 px out.
        assertEquals(-22f, shift(2f)!!, .01f)
        // Its middle 10 px inside: 18 px in, or 30 px out.
        assertEquals(18f, shift(10f)!!, .01f)
        assertEquals(-18f, shift(990f)!!, .01f)
    }

    @Test fun noShiftTakesTheFramedPlaceOffTheMap() {
        // In would push the place past the far edge, out past the near one: the other way is taken.
        assertEquals(-30f, shift(10f, keep = 975f)!!, .01f)
        assertEquals(18f, shift(10f, keep = 25f)!!, .01f)
    }

    @Test fun thePlaceKeepsItsOwnRoomNotTheFreeMap() {
        // Out would lift the place to 48 px, above where its pin stands whole (from 55 px): the map moves the disc in.
        assertEquals(26f, shift(2f, keep = 70f, keepIn = 55f..1000f)!!, .01f)
        assertEquals(-22f, shift(2f, keep = 70f)!!, .01f)
    }

    @Test fun beyondTheLongestShiftNothingMoves() {
        assertNull(positionShift(10f, 0f..1000f, 500f, 20f..980f, DiscRoom(20f, 8f, most = 10f)))
    }

    @Test fun bothAxesShiftOnTheirOwn() {
        val free = Rect(0f, 100f, 1000f, 600f)
        val keepIn = Rect(20f, 140f, 980f, 580f)
        assertEquals(Offset(18f, 0f), positionOffset(Offset(10f, 300f), Offset(500f, 300f), free, keepIn, room))
        assertEquals(Offset(0f, -18f), positionOffset(Offset(500f, 590f), Offset(500f, 300f), free, keepIn, room))
    }

    @Test fun anAccuracyCircleUpTo48DpCountsAsTheDisc() {
        assertEquals(20f, DiscRoom.of(1f).disc)
        assertEquals(30f, DiscRoom.of(1f, circle = 30f).disc)
        assertEquals(48f, DiscRoom.of(1f, circle = 120f).disc)
        assertEquals(20f, DiscRoom.of(1f, circle = 5f).disc)
        // The circle of 30 at 25 from the free map's edge is cut: the map shifts it whole with 8 to spare.
        assertEquals(13f, positionShift(25f, 0f..1000f, 500f, 20f..980f, DiscRoom.of(1f, circle = 30f))!!, .001f)
    }

    @Test fun at300MetresAcrossTheShorterSideTheZoomShowsThem() {
        val zoom = zoomShowing(300.0, 1000f, 50.0, 2f)
        assertEquals(1000.0, 300.0 * pixelsPerMeter(zoom, 50.0, 2f), .01)
    }
}
