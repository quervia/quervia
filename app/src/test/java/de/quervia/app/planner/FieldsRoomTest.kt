package de.quervia.app.planner

import org.junit.Assert.assertEquals
import org.junit.Test

class FieldsRoomTest {
    // As measured across at font scale 2.0: status bar 63 px, labelled fields 214 and 298 px, bare ones 172 px each.
    private val need = FieldsNeed(labelled = 602, bare = 434, focusedOnly = 259)
    private val row = 147
    private val listMin = 126

    private fun stage(room: Int, focused: Boolean = true) = fieldsStage(room, need, focused, row, listMin)

    @Test fun withoutTheKeyboardNothingGivesWay() = assertEquals(FieldsStage.LABELLED, stage(1080))

    @Test fun theLabelsGoFirstWhereBothFieldsAndARowStillFitWithoutThem() {
        assertEquals(FieldsStage.LABELLED, stage(749))
        assertEquals(FieldsStage.BARE, stage(748))
        assertEquals(FieldsStage.BARE, stage(581))
    }

    @Test fun thenTheFieldNotTypedInGoesAndTheListKeepsAtLeastItsMinimum() {
        assertEquals(FieldsStage.FOCUSED_ONLY, stage(580))
        // The keyboard across at 2.0 leaves 394 px.
        assertEquals(FieldsStage.FOCUSED_ONLY, stage(394))
        assertEquals(FieldsStage.FOCUSED_ONLY, stage(385))
    }

    @Test fun lastTheFieldScrollsWithTheList() {
        assertEquals(FieldsStage.SCROLLING, stage(384))
        assertEquals(FieldsStage.SCROLLING, stage(0))
    }

    @Test fun withNothingTypedInBothFieldsStayAndNoListNeedsRoom() {
        assertEquals(FieldsStage.LABELLED, stage(602, focused = false))
        assertEquals(FieldsStage.BARE, stage(601, focused = false))
        assertEquals(FieldsStage.SCROLLING, stage(433, focused = false))
    }

    @Test fun aBareFieldLosesItsLabelAndGainsTheWiderPadding() {
        assertEquals(172, bareFieldHeight(labelled = 298, label = 168, extraPadding = 42, minimum = 147))
        assertEquals(147, bareFieldHeight(labelled = 150, label = 84, extraPadding = 42, minimum = 147))
    }
}
