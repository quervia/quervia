package de.quervia.app.transit

import androidx.compose.ui.graphics.toArgb
import de.quervia.app.ui.paletteFor
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineColorsTest {
    private val start = Instant.parse("2026-12-02T07:00:00Z")

    private fun ride(mode: String, color: Int? = null, textColor: Int? = null, service: String? = null) = TransitLeg(
        mode, "1", null, null, null, null, null, start, start.plusSeconds(600), 1_000.0, emptyList(),
        color = color, textColor = textColor, service = service
    )

    @Test fun `a colour is written as css hex without its alpha`() {
        assertEquals("#0066ad", 0x0066AD.cssHex())
        assertEquals("#0a7a3b", 0xFF0A7A3B.toInt().cssHex())
        assertEquals("#000000", 0xFF000000.toInt().cssHex())
    }

    @Test fun `a line without its own colour takes the colour of its vehicle type`() {
        assertEquals(0xA3122A, ride("RAIL", service = "LONG_DISTANCE").lineColors().background)
        assertEquals(0x006E7A, ride("RAIL", service = "REGIONAL").lineColors().background)
        // An older service that does not tell trains apart: regional, the most common train.
        assertEquals(0x006E7A, ride("RAIL").lineColors().background)
        assertEquals(0x1F7A3A, ride("RAIL", service = "SUBURBAN").lineColors().background)
        assertEquals(0x1456B8, ride("SUBWAY").lineColors().background)
        assertEquals(0xD4007A, ride("TRAM").lineColors().background)
        assertEquals(0x7A3FA0, ride("BUS").lineColors().background)
        assertEquals(0x7A3FA0, ride("COACH").lineColors().background)
        assertEquals(0x0A75A3, ride("FERRY").lineColors().background)
        assertEquals(0x5A6068, ride("GONDOLA").lineColors().background)
    }

    @Test fun `every colour of a vehicle type carries white text at 4,5 to 1 or more`() {
        val modes = listOf(
            "RAIL" to "LONG_DISTANCE",
            "RAIL" to "REGIONAL",
            "RAIL" to "SUBURBAN",
            "SUBWAY" to null,
            "TRAM" to null,
            "BUS" to null,
            "FERRY" to null,
            "FUNICULAR" to null
        )
        modes.forEach { (mode, service) ->
            val colors = ride(mode, service = service).lineColors()
            assertTrue("$mode $service", contrast(modeColor(mode, service), 0xFFFFFF) >= 4.5)
            assertEquals("$mode $service", 0xFFFFFF, colors.content)
            assertFalse("$mode $service", colors.edged(dark = false))
        }
    }

    @Test fun `the operator's colour and text colour are used where the text is readable on it`() {
        val red = ride("RAIL", color = 0xC00000, textColor = 0xFFFFFF, service = "REGIONAL").lineColors()
        assertEquals(LineColors(0xC00000, 0xFFFFFF), red)
        val yellow = ride("RAIL", color = 0xFFC82E, textColor = 0x000000).lineColors()
        assertEquals(LineColors(0xFFC82E, 0x000000), yellow)
    }

    @Test fun `unreadable or missing text colours become white or ink, whichever stands out more`() {
        // White on National Express orange is 2.96:1; ink is 6.2:1.
        assertEquals(LineColors(0xFF6418, 0x111418), ride("RAIL", color = 0xFF6418, textColor = 0xFFFFFF).lineColors())
        assertEquals(LineColors(0xFFC82E, 0x111418), ride("RAIL", color = 0xFFC82E).lineColors())
        assertEquals(LineColors(0x0066AD, 0xFFFFFF), ride("RAIL", color = 0x0066AD).lineColors())
        // Text colour without a line colour: kept only if it is readable on the vehicle type's colour.
        assertEquals(LineColors(0xD4007A, 0xFFFFFF), ride("TRAM", textColor = 0xD4007A).lineColors())
        listOf(0x000000, 0xFFFFFF, 0x777777, 0xFFC82E, 0x816DA6, 0x00FF00).forEach { background ->
            assertTrue(Integer.toHexString(background), contrast(ride("BUS", color = background).lineColors().content, background) >= 4.5)
        }
    }

    @Test fun `light line colours get an edge on white ground and nearly black ones in the dark design`() {
        val yellow = ride("RAIL", color = 0xFFC82E).lineColors()
        assertTrue(yellow.edged(dark = false))
        assertFalse(yellow.edged(dark = true))
        assertTrue(ride("BUS", color = 0xFFFFFF).lineColors().edged(dark = false))
        assertFalse(ride("RAIL", color = 0xC00000).lineColors().edged(dark = false))
        // Orange #ff6418 is 2.96:1 to white, just below the 3:1.
        assertTrue(ride("RAIL", color = 0xFF6418).lineColors().edged(dark = false))
        // In the dark: below 1.5:1 to the surface #20252b.
        val black = ride("BUS", color = 0x000000).lineColors()
        assertTrue(contrast(0x000000, 0x20252B) < 1.5)
        assertTrue(black.edged(dark = true))
        assertFalse(black.edged(dark = false))
        assertTrue(ride("BUS", color = 0x2A2F35).lineColors().edged(dark = true))
        assertFalse(ride("RAIL", color = 0xA3122A).lineColors().edged(dark = true))
    }

    @Test fun `no colour of a vehicle type gets an edge, light or dark`() {
        listOf(
            "RAIL" to "LONG_DISTANCE",
            "RAIL" to "REGIONAL",
            "RAIL" to "SUBURBAN",
            "SUBWAY" to null,
            "TRAM" to null,
            "BUS" to null,
            "FERRY" to null,
            "FUNICULAR" to null
        ).forEach { (mode, service) ->
            val colors = ride(mode, service = service).lineColors()
            assertFalse("$mode $service hell", colors.edged(dark = false))
            assertFalse("$mode $service dunkel", colors.edged(dark = true))
        }
    }

    @Test fun `the dark surface the edge rule measures against is the one of the dark design`() {
        assertEquals(0x20252B, paletteFor(dark = true).surface.toArgb() and 0xFFFFFF)
    }

    @Test fun `a head in line colour is darkened by a quarter at night and its text keeps 4,5 to 1`() {
        val tram = LineColors(0xD4007A, 0xFFFFFF)
        assertEquals(tram, tram.asHead(dark = false))
        // 0xD4 * 0.75 = 159 = 0x9F
        assertEquals(0x9F005C, tram.asHead(dark = true).background)
        listOf(0xFFCB2E, 0x777777, 0x00A651, 0x111418).forEach { colour ->
            val head = LineColors(colour, readableOn(colour)).asHead(dark = true)
            assertTrue(contrast(head.content, head.background) >= 4.5)
        }
    }

    @Test fun `contrast follows the WCAG formula`() {
        assertEquals(21.0, contrast(0x000000, 0xFFFFFF), 1e-9)
        assertEquals(1.0, contrast(0x123456, 0x123456), 1e-9)
        assertEquals(4.5, contrast(0x767676, 0xFFFFFF), .05)
    }

    @Test fun `only a hash and six hex digits make a line colour`() {
        assertEquals(0xFFC82E, parseLineColor("#ffc82e"))
        assertEquals(0xC00000, parseLineColor("#C00000"))
        listOf(null, "", "rot", "ffc82e", "#fff", "#ffc82e00", "#gggggg").forEach { assertNull(it, parseLineColor(it)) }
    }
}
