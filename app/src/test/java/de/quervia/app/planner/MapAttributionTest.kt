package de.quervia.app.planner

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapAttributionTest {
    // The strip above the connections: 1000 by 400 px.
    private val strip = Rect(0f, 0f, 1000f, 400f)

    @Test fun theLineStandsWhereItFitsAndCoversUnderATenth() = assertTrue(attributionStands(800, 49, 1000, strip))

    @Test fun theSignWhereTheLineWouldCoverATenthOfTheMap() = assertFalse(attributionStands(800, 50, 1000, strip))

    @Test fun theSignWhereTheLineIsWiderThanItsRoom() = assertFalse(attributionStands(801, 10, 800, null))

    @Test fun beforeTheMapIsMeasuredOnlyTheWidthCounts() = assertTrue(attributionStands(800, 300, 800, null))
}

class FirstRowShiftTest {
    private val view = 100f..400f

    @Test fun noShiftWhileTheFirstRowStandsWhole() = assertEquals(0, firstRowShift(view, 250f..400f))

    @Test fun largeTypeLeavesRoomForTheNextRow() = assertEquals(150, firstRowShift(view, 250f..380f, secondBottom = 520f))

    @Test fun aTallColumnKeepsTheTimeAboveTwoWholeRows() = assertEquals(0, firstRowShift(100f..520f, 250f..380f, secondBottom = 520f))

    @Test fun theTimeStaysWhenTheSecondRowWouldStillBeCut() = assertEquals(0, firstRowShift(view, 250f..380f, secondBottom = 560f))

    @Test fun theFirstRowToTheTopWhereTheTimeLineCutsIt() = assertEquals(150, firstRowShift(view, 250f..450f))
}
