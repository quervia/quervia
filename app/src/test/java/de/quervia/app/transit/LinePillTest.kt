package de.quervia.app.transit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.paletteFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinePillTest {
    private val tram = LineColors(0xD4007A, 0xFFFFFF)
    private val yellow = LineColors(0xFFCB2E, 0x111418)
    private val nearBlack = LineColors(0x15171A, 0xFFFFFF)

    private fun Color.rgb() = toArgb() and 0xFFFFFF

    @Test fun `ahead is the pill in line colour, with an edge only where the colour vanishes in the surface`() {
        listOf(false, true).forEach { dark ->
            val palette = paletteFor(dark)
            val look = pillLook(tram, LineState.AHEAD, palette)
            assertEquals(0xD4007A, look.fill!!.rgb())
            assertEquals(0xFFFFFF, look.number.rgb())
            assertNull(look.outline)
            assertFalse(look.dashed)
            assertNull(look.strike)
        }
        assertEquals(paletteFor(false).edge, pillLook(yellow, LineState.AHEAD, paletteFor(false)).outline)
        assertNull(pillLook(yellow, LineState.AHEAD, paletteFor(true)).outline)
    }

    @Test fun `ahead in the head of its own colour swaps the colours`() {
        val look = pillLook(tram, LineState.AHEAD, paletteFor(false), PillGround.LINE)
        assertEquals(0xFFFFFF, look.fill!!.rgb())
        assertEquals(0xD4007A, look.number.rgb())
    }

    @Test fun `ahead on the banner of the waiting head is filled, with an edge only where the line is nearly as dark`() {
        val navy = LineColors(0x101820, 0xFFFFFF)
        for (dark in listOf(false, true)) {
            val palette = paletteFor(dark)
            val edged = pillLook(navy, LineState.AHEAD, palette, PillGround.BANNER)
            assertEquals("dark $dark", 0x101820, edged.fill!!.rgb())
            assertEquals("dark $dark", palette.onBannerOutline, edged.outline)
            assertEquals(1.dp, edged.outlineWidth)
            val plain = pillLook(tram, LineState.AHEAD, palette, PillGround.BANNER)
            assertEquals("dark $dark", 0xD4007A, plain.fill!!.rgb())
            assertNull("dark $dark", plain.outline)
        }
    }

    @Test fun `behind is grey with the number in text`() {
        listOf(false, true).forEach { dark ->
            val palette = paletteFor(dark)
            val look = pillLook(tram, LineState.BEHIND, palette)
            assertEquals(palette.edge, look.fill)
            assertNull(look.outline)
            assertEquals(palette.text, look.number)
        }
    }

    @Test fun `offered is a faint tint with a dashed outline and the number in text`() {
        listOf(false to .16f, true to .07f).forEach { (dark, share) ->
            val palette = paletteFor(dark)
            val look = pillLook(tram, LineState.OFFERED, palette)
            assertTrue(look.dashed)
            assertEquals(2.dp, look.outlineWidth)
            assertEquals(palette.text, look.number)
            // The tint lies between surface and line colour, at the share the design gives.
            val surface = palette.surface.rgb()
            val red = { c: Int -> c shr 16 and 0xff }
            val expected = red(surface) + (red(0xD4007A) - red(surface)) * share
            assertEquals(expected, red(look.fill!!.rgb()).toFloat(), 1.5f)
        }
    }

    @Test fun `the dashed outline of an offer stands 3 to 1 against the surface for very light and very dark lines`() {
        listOf(false, true).forEach { dark ->
            val palette = paletteFor(dark)
            listOf(yellow, nearBlack, tram, LineColors(0xFFFFFF, 0x111418), LineColors(0x000000, 0xFFFFFF)).forEach { line ->
                val outline = pillLook(line, LineState.OFFERED, palette).outline!!.rgb()
                assertTrue(
                    "${Integer.toHexString(line.background)} dark=$dark: ${Integer.toHexString(outline)}",
                    contrast(outline, palette.surface.rgb()) >= 3.0
                )
            }
        }
        // A colour that already stands out keeps its own hue.
        assertEquals(0xD4007A, offerOutline(0xD4007A, paletteFor(false)).rgb())
        assertNotEquals(0xFFCB2E, offerOutline(0xFFCB2E, paletteFor(false)).rgb())
    }

    @Test fun `lost is an outline in control with a muted number`() {
        listOf(false, true).forEach { dark ->
            val palette = paletteFor(dark)
            val look = pillLook(tram, LineState.LOST, palette)
            assertNull(look.fill)
            assertEquals(palette.control, look.outline)
            assertEquals(1.5.dp, look.outlineWidth)
            assertFalse(look.dashed)
            assertEquals(palette.muted, look.number)
            assertNull(look.strike)
        }
    }

    @Test fun `cancelled is an outline with a strike over the number in the number's colour`() {
        listOf(false, true).forEach { dark ->
            val palette = paletteFor(dark)
            val look = pillLook(tram, LineState.CANCELLED, palette)
            assertNull(look.fill)
            assertEquals(palette.control, look.outline)
            assertEquals(palette.text, look.number)
            assertEquals(palette.text, look.strike)
        }
    }

    @Test fun `neutral is an outline in control with the number in text`() {
        listOf(false, true).forEach { dark ->
            val palette = paletteFor(dark)
            val look = pillLook(tram, LineState.NEUTRAL, palette)
            assertNull(look.fill)
            assertEquals(palette.control, look.outline)
            assertEquals(palette.text, look.number)
            assertNull(look.strike)
        }
    }

    @Test fun `on a dark head the outline states turn light and the number white`() {
        listOf(false, true).forEach { dark ->
            val palette = paletteFor(dark)
            listOf(LineState.LOST, LineState.CANCELLED, LineState.NEUTRAL).forEach { state ->
                val look = pillLook(tram, state, palette, PillGround.BANNER)
                assertEquals(0x8B929A, look.outline!!.rgb())
                assertEquals(Color.White, look.number)
                assertTrue(contrast(look.outline!!.rgb(), palette.banner.rgb()) >= 3.0)
            }
            val cancelled = pillLook(tram, LineState.CANCELLED, palette, PillGround.BANNER)
            assertEquals(Color.White, cancelled.strike)
            assertEquals(Color.White, pillLook(tram, LineState.CANCELLED, palette, PillGround.LINE).strike)
        }
    }

    @Test fun `TalkBack says the line and the state the look carries`() {
        assertEquals("Linie 16", pillSpoken("16", LineState.AHEAD))
        assertEquals("Linie 16", pillSpoken("16", LineState.BEHIND))
        assertEquals("Linie 16, fällt aus", pillSpoken("16", LineState.CANCELLED))
        assertEquals("Linie 3, Vorschlag", pillSpoken("3", LineState.OFFERED))
        assertEquals("Linie RE5, nicht mehr erreichbar", pillSpoken("RE5", LineState.LOST))
    }
}
