package de.quervia.app.guidance

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeChipTest {
    private val area = EdgeArea(1080f, 1600f, 300f, 200f, 30f)
    private val half = IntSize(250, 40)

    private fun chip(x: Float, y: Float) = Rect(x - half.width, y - half.height, x + half.width, y + half.height)

    @Test fun withNothingInTheWayTheChipStandsWhereTheEdgeMeetsTheWayToTheStop() {
        val clear = clearEdgeSpot(540f, -400f, area, half, emptyList())
        assertEquals(edgeSpot(540f, -400f, area, half), clear)
    }

    @Test fun aChipOverANameSlidesAlongItsEdgeAndStillPointsAtTheStop() {
        // A stop far to the right: the chip stands at the right edge, where a stop name lies.
        val first = edgeSpot(3000f, 900f, area, half)!!
        val name = Rect(first.x - 100f, first.y - 30f, first.x + 100f, first.y + 30f)
        val moved = clearEdgeSpot(3000f, 900f, area, half, listOf(name))!!
        assertEquals(first.x, moved.x, .01f)
        assertFalse(name.overlaps(chip(moved.x, moved.y)))
        // It still lies on the free map and its arrow points right, at the stop.
        assertTrue(moved.y - half.height >= area.top + area.margin && moved.y + half.height <= area.height - area.bottom - area.margin)
        assertTrue(moved.angle in 45f..135f)
    }

    @Test fun whereTheWholeEdgeIsTakenTheChipIsLeftOut() {
        val wall = Rect(0f, 0f, 1080f, 1600f)
        assertNull(clearEdgeSpot(3000f, 900f, area, half, listOf(wall)))
    }

    @Test fun noChipWhileTheStopIsInView() {
        assertNull(clearEdgeSpot(540f, 900f, area, half, emptyList()))
    }
}
