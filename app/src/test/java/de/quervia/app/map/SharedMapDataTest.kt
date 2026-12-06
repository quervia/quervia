package de.quervia.app.map

import de.quervia.app.transit.cssHex
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The website (web/) draws the same map as the app. It reads web/src/generated/map-style.json, which is this
 * file's [sharedMapData]; the test fails as soon as the app's style or place symbols change without regenerating it:
 * `UPDATE_SHARED_MAP_DATA=1 ./gradlew testDebugUnitTest --tests '*SharedMapDataTest'`.
 */
class SharedMapDataTest {
    // Unit tests run in the module directory.
    private val file = File("../web/src/generated/map-style.json")

    @Test fun theWebsiteUsesTheAppsMapStyleAndPlaceSymbols() {
        val expected = sharedMapData()
        if (System.getenv("UPDATE_SHARED_MAP_DATA") == "1") {
            file.parentFile.mkdirs()
            file.writeText(expected)
        }
        assertTrue("${file.path} fehlt", file.exists())
        assertEquals("${file.path} ist veraltet; siehe Kommentar in SharedMapDataTest", expected, file.readText())
    }
}

/**
 * Layers with labels resolved, their night variant, and what the website needs to draw each place symbol like [poiSymbol] and the
 * stop H like [stopSymbol], by day and at night. The stops in walking distance are the app's alone.
 */
internal fun sharedMapData(): String {
    val layers = WORLD_LAYERS.replace("LABEL", LABEL)
    val kinds = PoiKind.entries.joinToString(",\n", "[\n", "\n]") {
        val colour = it.colour.cssHex()
        """  {"image":"${it.image}","colour":"$colour","path":"${it.path}","filled":${it == PoiKind.OTHER}}"""
    }
    return "{\n\"attribution\":\"$MAP_ATTRIBUTION\",\n\"layers\":$layers,\n\"darkLayers\":${darkMapStyle(
        layers
    )},\n\"poiKinds\":$kinds,\n" +
        "\"poiNight\":{\"ring\":\"$POI_NIGHT_RING\",\"disc\":\"$POI_NIGHT_DISC\",\"glyph\":\"$POI_NIGHT_GLYPH\"},\n" +
        "\"stop\":{\"image\":\"$STOP_IMAGE\",\"disc\":\"$STOP_DISC\"," +
        "\"glyph\":\"$STOP_GLYPH\",\"path\":\"$STOP_PATH\",\"size\":${STOP_SIZE_DP.toInt()}}\n}\n"
}
