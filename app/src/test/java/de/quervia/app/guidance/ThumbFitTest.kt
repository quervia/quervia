package de.quervia.app.guidance

import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbFitTest {
    // Ten pixels a letter; the side button "Andere" 60 px, 8 px between the two.
    private val width = { label: String -> label.length * 10 }

    private fun fit(row: Int) = thumbFit("Linie 18 nehmen", "18 nehmen", beside = 68, row = row, width = width)

    @Test fun theWholeLabelBesideTheOtherWhereBothFit() = assertEquals(ThumbFit("Linie 18 nehmen", stacked = false), fit(218))

    @Test fun withoutLineButWithTheVerbWhereTheWholeOneDoesNot() {
        assertEquals(ThumbFit("18 nehmen", stacked = false), fit(217))
        assertEquals(ThumbFit("18 nehmen", stacked = false), fit(158))
    }

    @Test fun stackedWhereNotEvenTheShortOneFitsBesideTheOther() {
        // Alone in the row the whole label fits again.
        assertEquals(ThumbFit("Linie 18 nehmen", stacked = true), fit(157))
        assertEquals(ThumbFit("18 nehmen", stacked = true), fit(149))
    }

    @Test fun whereTheColumnHasNoHeightToSpareTheyStayBesideEachOtherWithTheShortLabel() {
        fun tight(row: Int) = fit(row).neverStacked("18 nehmen")
        assertEquals(ThumbFit("18 nehmen", stacked = false), tight(157))
        assertEquals(ThumbFit("18 nehmen", stacked = false), tight(120))
        assertEquals("where the whole label fits it stays", ThumbFit("Linie 18 nehmen", stacked = false), tight(218))
    }
}
