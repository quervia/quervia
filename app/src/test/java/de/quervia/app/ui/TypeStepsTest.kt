package de.quervia.app.ui

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
        val steps = OpenMaps.type
        assertEquals(
            listOf(36.sp, 45.sp, 28.sp, 24.sp, 22.sp, 18.sp, 16.sp, 15.sp, 14.sp, 13.sp, 12.sp, 13.sp, 14.sp),
            listOf(
                steps.display, steps.displayWide, steps.headline, steps.headlineSmall, steps.placeName, steps.time, steps.title, steps.body,
                steps.bodySmall, steps.note, steps.label, steps.lineNumber, steps.lineBadge
            ).map { it.fontSize }
        )
    }

    @Test fun everyStepIsSetInTheAppsTypeWithTabularFigures() {
        val steps = OpenMaps.type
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
                // The attribution on the map is the one size DESIGN.md names as set in place (10 sp): ATTRIBUTION_SIZE in PlannerScreen.kt.
                val fixed = Regex("""fontSize\s*=\s*[0-9.]+\.sp""").containsMatchIn(line)
                val fromScratch = Regex("""\bTextStyle\(""").containsMatchIn(line)
                if (fixed || fromScratch) "${file.name}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("Sizes set at the call instead of a step from Theme.kt:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun theSourcesAreFound() {
        assertTrue(sources.any { it.name == "MainActivity.kt" })
    }
}
