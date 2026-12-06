package de.quervia.app.transit

import java.io.File
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The website (web/) draws line numbers, line bands and the map in the app's line colours. It reads
 * web/src/generated/line-colors.json, which is [sharedLineColors]: the colour of each vehicle type, and cases of [lineColors] and
 * [LineColors.edged] that the website's e2e tests draw and check. The test fails as soon as the app's colours or rules change without
 * regenerating it: `UPDATE_SHARED_LINE_COLORS=1 ./gradlew testDebugUnitTest --tests '*WebLineColorsTest'`.
 */
class WebLineColorsTest {
    // Unit tests run in the module directory.
    private val file = File("../web/src/generated/line-colors.json")

    @Test fun theWebsiteUsesTheAppsLineColours() {
        val expected = sharedLineColors()
        if (System.getenv("UPDATE_SHARED_LINE_COLORS") == "1") {
            file.parentFile.mkdirs()
            file.writeText(expected)
        }
        assertTrue("${file.path} fehlt", file.exists())
        assertEquals("${file.path} ist veraltet; siehe Kommentar in WebLineColorsTest", expected, file.readText())
    }
}

/** The vehicle types as the website looks them up: the mode, a train's service after a slash, and "*" for any other. */
private val SHARED_MODES = listOf("RAIL/LONG_DISTANCE", "RAIL/SUBURBAN", "RAIL", "SUBWAY", "TRAM", "BUS", "COACH", "FERRY", "*")

/** Colours from timetable data as the gateway sends them, and the vehicle type they fall back to. */
private data class ColourCase(val mode: String, val service: String? = null, val color: Int? = null, val textColor: Int? = null)

/** The cases of LineColorsTest: readable and unreadable text colours, light and nearly black lines, and no colours at all. */
private val SHARED_CASES = listOf(
    ColourCase("RAIL", "REGIONAL", 0xC00000, 0xFFFFFF),
    ColourCase("RAIL", color = 0xFFC82E, textColor = 0x000000),
    ColourCase("RAIL", color = 0xFF6418, textColor = 0xFFFFFF),
    ColourCase("RAIL", color = 0xFFC82E),
    ColourCase("RAIL", color = 0x0066AD),
    ColourCase("TRAM", textColor = 0xD4007A),
    ColourCase("BUS", color = 0x000000),
    ColourCase("BUS", color = 0xFFFFFF),
    ColourCase("BUS", color = 0x777777),
    ColourCase("BUS", color = 0x816DA6),
    ColourCase("BUS", color = 0x00FF00),
    ColourCase("BUS", color = 0x2A2F35),
    ColourCase("RAIL", "LONG_DISTANCE"),
    ColourCase("RAIL", "SUBURBAN"),
    ColourCase("GONDOLA")
)

internal fun sharedLineColors(): String {
    fun hex(colour: Int?) = colour?.let { "\"" + String.format(Locale.ROOT, "#%06x", it) + "\"" } ?: "null"
    fun text(value: String?) = value?.let { "\"$it\"" } ?: "null"
    val modes = SHARED_MODES.joinToString(",") { key ->
        val mode = key.substringBefore("/")
        val service = key.substringAfter("/", "").ifEmpty { null }
        "\"$key\":${hex(modeColor(if (mode == "*") "OTHER" else mode, service))}"
    }
    val cases = SHARED_CASES.joinToString(",\n", "[\n", "\n]") { case ->
        val colors = TransitLeg(
            case.mode, "1", null, null, null, null, null, Instant.EPOCH, Instant.EPOCH, 0.0, emptyList(),
            color = case.color, textColor = case.textColor, service = case.service
        ).lineColors()
        "  {\"mode\":\"${case.mode}\",\"service\":${text(
            case.service
        )},\"color\":${hex(case.color)},\"textColor\":${hex(case.textColor)}," +
            "\"background\":${hex(colors.background)},\"content\":${hex(colors.content)}," +
            "\"edgedLight\":${colors.edged(dark = false)},\"edgedDark\":${colors.edged(dark = true)}}"
    }
    return "{\n\"modes\":{$modes},\n\"cases\":$cases\n}\n"
}
