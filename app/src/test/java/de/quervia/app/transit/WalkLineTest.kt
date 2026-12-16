package de.quervia.app.transit

import de.quervia.app.guidance.distanceLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WalkLineTest {
    @Test fun aNumberNeverBreaksFromItsUnit() {
        val line = walkLine(300, 111.4, " zu Zollstockgürtel · Gleis\u00A01")
        assertEquals("Fußweg 5\u00A0Min. ·\u00A0100\u00A0m zu Zollstockgürtel · Gleis\u00A01", line)
        assertFalse(Regex("""\d \S""").containsMatchIn(line))
    }

    /** One walk has one length: the chosen trip and "Schritte" round it as the guidance row and the head do. */
    @Test fun aWalkHasTheLengthTheGuidanceGivesIt() {
        for ((meters, shown) in listOf(216.0 to "200", 182.0 to "200", 87.0 to "90", 745.0 to "750", 1_240.0 to "1,2")) {
            assertEquals(shown, distanceLabel(meters).substringBefore(' '))
            val line = walkLine(180, meters, "")
            assertEquals("Fußweg 3\u00A0Min. ·\u00A0${distanceLabel(meters).replace(' ', '\u00A0')}", line)
        }
    }
}
