package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PositionShiftTest {
    private val room = DiscRoom(disc = 20f, clear = 8f, most = 48f, keepClear = 20f)

    private fun shift(at: Float, keep: Float = 500f) = positionShift(at, 0f, 1000f, keep, room)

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

    @Test fun beyondTheLongestShiftNothingMoves() {
        assertNull(positionShift(10f, 0f, 1000f, 500f, DiscRoom(20f, 8f, most = 10f, keepClear = 20f)))
    }

    @Test fun bothAxesShiftOnTheirOwn() {
        val free = Rect(0f, 100f, 1000f, 600f)
        assertEquals(Offset(18f, 0f), positionOffset(Offset(10f, 300f), Offset(500f, 300f), free, room))
        assertEquals(Offset(0f, -18f), positionOffset(Offset(500f, 590f), Offset(500f, 300f), free, room))
    }
}
