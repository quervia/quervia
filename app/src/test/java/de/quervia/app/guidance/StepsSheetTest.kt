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

    @Test fun acrossTheMarkerOpensInTheUpperThirdBelowAWholeRow() {
        // The marker from 400 to 430 lies in the upper third (0..100) from 330 to 400 scrolled; 330 is the first row there.
        assertEquals(330, upperThirdScroll(top = 400, bottom = 430, viewport = 300, max = 600, tops = tops))
        // Near the start nothing scrolls: the marker at 40..80 is in the upper third already.
        assertEquals(0, upperThirdScroll(top = 40, bottom = 80, viewport = 300, max = 600, tops = tops))
        // No row begins in 450..520: the marker itself is the top.
        assertEquals(520, upperThirdScroll(top = 520, bottom = 550, viewport = 300, max = 600, tops = listOf(0, 120)))
        // A marker higher than the third keeps its top at the top.
        assertEquals(400, upperThirdScroll(top = 400, bottom = 560, viewport = 300, max = 600, tops = listOf(0, 120)))
        // Never further than the course scrolls, and there at the last row's top it reaches, so no row is cut at the top.
        assertEquals(200, upperThirdScroll(top = 420, bottom = 450, viewport = 300, max = 250, tops = tops))
        // A row top within reach that would push the marker out of view gives way to the course's end.
        assertEquals(250, upperThirdScroll(top = 420, bottom = 450, viewport = 300, max = 250, tops = listOf(0, 120)))
        // A row top that would leave the marker below the third, where the course's end brings it there, gives way to the end.
        assertEquals(250, upperThirdScroll(top = 330, bottom = 360, viewport = 300, max = 250, tops = listOf(0, 120, 200, 330)))
    }
}
