package de.quervia.app.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WalkLineTest {
    @Test fun aNumberNeverBreaksFromItsUnit() {
        val line = walkLine(300, 111.4, " zu Zollstockgürtel · Gleis\u00A01")
        assertEquals("Fußweg 5\u00A0Min. ·\u00A0111\u00A0m zu Zollstockgürtel · Gleis\u00A01", line)
        assertFalse(Regex("""\d \S""").containsMatchIn(line))
    }
}
