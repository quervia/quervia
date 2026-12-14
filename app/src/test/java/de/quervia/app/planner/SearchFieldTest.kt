package de.quervia.app.planner

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class SearchFieldTest {
    @Test fun controlCharactersAreDroppedAndTheTextIsCapped() {
        assertEquals("Köln Dom", searchText("Köln\u0000 Dom\n"))
        assertEquals(200, searchText("a".repeat(250)).length)
    }

    @Test fun theTapOnASelectedPointKeepsItsTextSelected() {
        val tapped = TextFieldValue("Bonn Hbf", TextRange(3))
        assertEquals(TextRange(0, 8), typedValue(tapped, "Bonn Hbf", "Bonn Hbf", selectOnFocus = true).selection)
        assertEquals(tapped, typedValue(tapped, "Bonn Hbf", "Bonn Hbf", selectOnFocus = false))
    }

    @Test fun aMapPointNeverBreaksNextToTheDot() {
        val text = Endpoint(de.quervia.app.data.MapPoint(50.7355, 7.0939)).fieldText()
        assertEquals("Kartenpunkt\u00A0·\u00A050.7355, 7.0939", text)
        assertEquals("Köln Dom", Endpoint(de.quervia.app.data.MapPoint(50.9, 6.9), label = "Köln Dom").fieldText())
    }

    @Test fun aCleanedTextPutsTheCursorAtItsEnd() {
        val pasted = TextFieldValue("Dom\n", TextRange(4))
        assertEquals(TextFieldValue("Dom", TextRange(3)), typedValue(pasted, searchText(pasted.text), "", selectOnFocus = false))
    }

    @Test fun theLabelAsksWhereToWhileTheDestinationFieldIsEmpty() {
        assertEquals("Ziel · Suche oder Karte", fieldLabel(PointSelection.DESTINATION, active = true, pill = false, empty = true))
        assertEquals("Wohin?", fieldLabel(PointSelection.DESTINATION, active = false, pill = false, empty = true))
        assertEquals("Ziel", fieldLabel(PointSelection.DESTINATION, active = false, pill = false, empty = false))
        assertEquals("Wohin?", fieldLabel(PointSelection.START, active = false, pill = true, empty = false))
        assertEquals("Start", fieldLabel(PointSelection.START, active = false, pill = false, empty = true))
    }
}
