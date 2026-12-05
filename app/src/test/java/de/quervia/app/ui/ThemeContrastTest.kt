package de.quervia.app.ui

import androidx.compose.ui.graphics.toArgb
import de.quervia.app.transit.contrast
import org.junit.Assert.assertTrue
import org.junit.Test

/** The edge of a control stands out from the surface it sits on by at least 3:1, by day and at night (WCAG 1.4.11). */
class ThemeContrastTest {
    private fun rgb(colour: androidx.compose.ui.graphics.Color) = colour.toArgb() and 0xffffff

    @Test fun theEdgeOfAControlReachesThreeToOneOnTheSurface() {
        for (dark in listOf(false, true)) {
            val p = paletteFor(dark)
            val ratio = contrast(rgb(p.control), rgb(p.surface))
            assertTrue("dark=$dark: $ratio", ratio >= 3.0)
        }
    }

    /** Also on the map grey, where the round buttons to the own position float over the map. */
    @Test fun theEdgeOfAControlReachesThreeToOneOnTheMapGround() {
        for (dark in listOf(false, true)) {
            val p = paletteFor(dark)
            val ratio = contrast(rgb(p.control), rgb(p.ground))
            assertTrue("dark=$dark: $ratio", ratio >= 3.0)
        }
    }
}
