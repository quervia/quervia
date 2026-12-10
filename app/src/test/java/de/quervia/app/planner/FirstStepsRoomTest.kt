package de.quervia.app.planner

import org.junit.Assert.assertEquals
import org.junit.Test

class FirstStepsRoomTest {
    // The label 20 px, two steps of 30 px each.
    private val heights = listOf(20, 30, 30)

    @Test fun theLabelAndBothStepsWhereTheyFit() = assertEquals(3, wholeRows(heights, 80))

    @Test fun theLabelAndTheFirstStepWhereTheSecondWouldBeCut() = assertEquals(2, wholeRows(heights, 79))

    @Test fun nothingWhereNotEvenOneStepStandsWholeBelowTheLabel() {
        assertEquals(0, wholeRows(heights, 49))
        assertEquals(0, wholeRows(heights, 0))
        assertEquals(0, wholeRows(heights, -10))
    }
}
