package de.quervia.app.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JoinedTest {
    private fun broken(text: String, width: Int) = breakJoined(AnnotatedString(text)) { it.length <= width }.text

    private fun lines(text: String, width: Int) = broken(text, width).split('\n')

    @Test
    fun aTextThatFitsStaysAsItIs() {
        val text = "Köln Barbarossaplatz${SEP}10:27"
        assertEquals(text, broken(text, 40))
    }

    @Test
    fun theDotGoesWhereTheLineWraps() {
        assertEquals("Aussteigen: Köln Barbarossaplatz\n10:27", broken("Aussteigen: Köln Barbarossaplatz${SEP}10:27", 34))
        assertEquals("Bonn Hbf${SEP}Aussteigen\ndein Ziel", broken("Bonn Hbf${SEP}Aussteigen${SEP}dein Ziel", 22))
    }

    @Test
    fun noLineBeginsOrEndsWithTheDotAndShortPartsStayWhole() {
        val parts = listOf("10:30 ab Köln Neumarkt, Gleis 2", "2 Min. Fußweg", "dein Ziel", "10:27", "pünktlich", "an 11:05")
        val text = parts.joinToString(SEP)
        for (width in 12..text.length) {
            val shown = lines(text, width)
            shown.forEach {
                assertTrue("„$it“ at $width", !it.trim().startsWith("·") && !it.trim().endsWith("·"))
            }
            // A short part longer than the line cannot stand whole on one; it wraps between its words instead.
            parts.filter { it.split(' ').size <= 3 && it.length <= width }.forEach { part ->
                assertTrue("„$part“ broken at $width: $shown", shown.any { part in it })
            }
        }
    }

    @Test
    fun aLongPartWrapsBetweenItsWords() {
        assertEquals(
            "Fußweg 4 Min.${SEP}210 m zu\nKöln Neumarkt${SEP}Gleis 2",
            broken("Fußweg 4 Min.${SEP}210 m zu Köln Neumarkt${SEP}Gleis 2", 27)
        )
    }

    @Test
    fun aShortPartWiderThanTheLineWrapsBetweenItsWordsAndKeepsItsDot() {
        assertEquals("Aussteigen: Köln\nDom/Hbf${SEP}10:11", broken("Aussteigen: Köln Dom/Hbf${SEP}10:11", 18))
    }

    @Test
    fun noLineBreaksAfterTheSlashInAName() {
        val kept = keepSlashed(AnnotatedString("Aussteigen: Köln Dom/Hbf${SEP}10:11"))
        assertEquals("Aussteigen: Köln Dom/\u2060Hbf${SEP}10:11", kept.text)
        assertEquals("Linie 1 / 7", keepSlashed(AnnotatedString("Linie 1 / 7")).text)
    }

    @Test
    fun jointsWrittenWithPlainSpacesCountToo() {
        assertEquals("Zug RB 26\nRichtung Köln-Mülheim", broken("Zug RB 26 · Richtung Köln-Mülheim", 22))
    }

    @Test
    fun stylesStayOnTheirParts() {
        val text = buildAnnotatedString {
            append("Köln Barbarossaplatz")
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("${SEP}pünktlich") }
        }
        val shown = breakJoined(text) { it.length <= 22 }
        assertEquals("Köln Barbarossaplatz\npünktlich", shown.text)
        val bold = shown.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals("pünktlich", shown.text.substring(bold.start, bold.end).trim())
    }

    @Test
    fun aShortLastWordWrapsWithTheWordBeforeIt() {
        val text = keepTail(AnnotatedString("Richtung Köln Buchheim Herler Str.${SEP}2\u00A0Halte"))
        for (width in 12..40) {
            val lines = breakJoined(text) { it.length <= width }.text.split('\n')
            assertTrue("$width: $lines", lines.none { it.trim() == "Str." })
        }
    }
}
