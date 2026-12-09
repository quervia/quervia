package de.quervia.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.LineState
import de.quervia.app.transit.pillLook
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The type steps of DESIGN.md live in Theme.kt, and parts take their size from there. A size written at the call, or a
 * TextStyle built from scratch, loses Barlow and its tabular figures: the line band and "pünktlich" were drawn in the system font
 * that way while their columns were measured in Barlow.
 */
class TypeStepsTest {
    // Unit tests run in the module directory.
    private val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "Theme.kt" }.toList()

    @Test fun theStepsHaveTheSizesOfTheDesign() {
        val steps = Quervia.type
        assertEquals(
            listOf(36.sp, 45.sp, 28.sp, 24.sp, 22.sp, 18.sp, 16.sp, 15.sp, 14.sp, 13.sp, 12.sp, 13.sp),
            listOf(
                steps.display, steps.displayWide, steps.headline, steps.headlineSmall, steps.placeName, steps.time, steps.title, steps.body,
                steps.bodySmall, steps.note, steps.label, steps.lineNumber
            ).map { it.fontSize }
        )
    }

    @Test fun everyStepIsSetInTheAppsTypeWithTabularFigures() {
        val steps = Quervia.type
        listOf(
            steps.display, steps.displayWide, steps.headline, steps.headlineSmall, steps.placeName, steps.time, steps.title, steps.body,
            steps.bodySmall, steps.note, steps.label
        ).forEach {
            assertNotNull("family of a ${it.fontSize} step", it.fontFamily)
            assertEquals("tnum", it.fontFeatureSettings)
            assertEquals(0.sp, it.letterSpacing)
        }
        assertEquals(LineNumbers, steps.lineNumber.fontFamily)
        assertEquals(FontWeight.Bold, steps.lineNumber.fontWeight)
    }

    @Test fun partsTakeTheirSizeFromTheSteps() {
        val found = sources.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                // The attribution on the map is the one size DESIGN.md names as set in place (10 sp): ATTRIBUTION_SIZE in MapFrame.kt.
                val fixed = Regex("""fontSize\s*=\s*[0-9.]+\.sp""").containsMatchIn(line)
                val fromScratch = Regex("""\bTextStyle\(""").containsMatchIn(line)
                if (fixed || fromScratch) "${file.name}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("Sizes set at the call instead of a step from Theme.kt:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun mutedTextStaysReadableOnEveryGround() {
        for (dark in listOf(false, true)) {
            val p = paletteFor(dark)
            for (ground in listOf(p.surface, p.ground)) {
                val ratio = contrast(p.muted, ground)
                assertTrue("muted auf ${ground.toArgb().toUInt().toString(16)} (dunkel $dark): $ratio", ratio >= 4.5)
            }
        }
    }

    @Test fun aPillBehindTheRiderKeepsItsNumberReadable() {
        for (dark in listOf(false, true)) {
            val p = paletteFor(dark)
            val look = pillLook(LineColors(0xFF0000, 0xFFFFFF), LineState.BEHIND, p)
            val ratio = contrast(look.number, look.fill!!)
            assertTrue("Nummer auf grauer Pille (dunkel $dark): $ratio", ratio >= 4.5)
        }
    }

    @Test fun theCourseNeverFadesItsWords() {
        // What lies behind the rider is muted, never faded below it: only the rail may be drawn faint.
        val course = sources.filter { it.name == "TransitTimeline.kt" || it.name == "StepsSheet.kt" }
        assertEquals(2, course.size)
        val faded = course.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                val fades = Regex("""\.alpha\(|copy\(alpha|graphicsLayer""").containsMatchIn(line) && "BEHIND_RAIL_ALPHA" !in line
                val pale = Regex("""color = colors\.(control|edge|line|walk|ridden)\b""").containsMatchIn(line) && "Divider" !in line
                if (fades || pale) "${file.name}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("Words fainter than muted in the course:\n" + faded.joinToString("\n"), faded.isEmpty())
    }

    private fun contrast(a: Color, b: Color): Double {
        val (l1, l2) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (l1 + 0.05) / (l2 + 0.05)
    }

    @Test fun theSourcesAreFound() {
        assertTrue(sources.any { it.name == "MainActivity.kt" })
    }
}
