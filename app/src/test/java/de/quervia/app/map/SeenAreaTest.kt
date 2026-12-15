package de.quervia.app.map

import de.quervia.app.data.MapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
