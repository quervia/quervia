package de.quervia.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import de.quervia.app.transit.cssHex
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The website (web/src/theme.css) wears the app's colours. Its custom properties are written by hand, so this test keeps
 * them equal to [paletteFor] by day and at night: a colour changed in Theme.kt fails here until theme.css follows.
 */
class WebThemeTest {
    // Unit tests run in the module directory.
    private val css = File("../web/src/theme.css").readText()

    private fun hex(colour: Color) = colour.toArgb().cssHex()

    private fun expected(p: Palette) = mapOf(
        "ground" to p.ground, "surface" to p.surface, "text" to p.text, "muted" to p.muted, "accent" to p.accent, "on-accent" to p.onAccent,
        "line" to p.line, "edge" to p.edge, "control" to p.control, "track" to p.track, "live" to p.liveDot, "warn" to p.warn,
        "warn-surface" to p.warnSurface, "transfer" to p.transfer, "transfer-surface" to p.transferSurface, "walk" to p.walk,
        "banner" to p.banner
    ).mapValues { hex(it.value) }

    /** The colour properties of one block: the light one is everything before the dark media query, the dark one is inside it. */
    private fun properties(block: String) =
        Regex("""--([a-z-]+):\s*(#[0-9a-f]{6});""").findAll(block).associate { it.groupValues[1] to it.groupValues[2] }

    @Test fun theWebsiteUsesTheAppsDayColours() {
        val light = css.substringBefore("@media (prefers-color-scheme: dark)")
        assertEquals(expected(paletteFor(false)), properties(light))
    }

    @Test fun theWebsiteUsesTheAppsNightColours() {
        val dark = css.substringAfter("@media (prefers-color-scheme: dark)")
        assertEquals(expected(paletteFor(true)), properties(dark))
    }
}
