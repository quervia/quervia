package de.quervia.app.guidance

import org.junit.Assert.assertEquals
import org.junit.Test

class StepsSheetTest {
    // Rows of the course begin at these pixels; the viewport is 300 high.
    private val tops = listOf(0, 120, 200, 330, 400, 520)

    @Test fun aMarkerInViewFromTheStartLeavesTheCourseAtItsTop() {
        assertEquals(0, rowAlignedScroll(top = 120, bottom = 250, viewport = 300, max = 400, tops = tops))
    }

    @Test fun aMarkerFurtherDownScrollsToTheFirstRowThatLeavesItAndTheNextRowInView() {
        // At least 480 - 300 = 180 must scroll; the row at 200 is the first whole one from there, and the marker at 400 stays.
        assertEquals(200, rowAlignedScroll(top = 400, bottom = 480, viewport = 300, max = 400, tops = tops))
    }

    @Test fun withoutARowBetweenTheLeastScrollAndTheMarkerItScrollsJustEnough() {
        // At least 450 - 300 = 150, at most to the marker at 190: no row begins in 150..190.
        assertEquals(150, rowAlignedScroll(top = 190, bottom = 450, viewport = 300, max = 400, tops = tops))
    }

    @Test fun neverFurtherThanTheCourseScrolls() {
        assertEquals(330, rowAlignedScroll(top = 520, bottom = 620, viewport = 300, max = 330, tops = tops))
        assertEquals(300, rowAlignedScroll(top = 520, bottom = 620, viewport = 300, max = 300, tops = tops))
    }

    @Test fun aViewportTooLowForMarkerAndNextRowKeepsTheMarkerWholeAtItsTop() {
        // 400 + 80 + 231 below needs 711 - 268 = 443 scrolled, past the marker's top: the marker's top is the top instead.
        assertEquals(400, rowAlignedScroll(top = 400, bottom = 711, viewport = 268, max = 600, tops = tops))
    }
}
