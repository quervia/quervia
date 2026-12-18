package de.quervia.app.map

import de.quervia.app.transit.contrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldStyleTest {
    private val colour = Regex("#[0-9a-fA-F]{6}")

    @Test fun theNightStyleLeavesNoDaytimeColourBehindAndKeepsEverythingElse() {
        for (day in listOf(WORLD_LAYERS, STOPS_NEAR_LAYER)) {
            val night = darkMapStyle(day)
            // The stop sign is yellow and green by day and at night; every other colour has a night counterpart.
            val dayColours = colour.findAll(day).map { it.value }.toSet() - setOf(STOP_DISC, STOP_GLYPH)
            assertTrue(colour.findAll(night).none { it.value in dayColours })
            assertEquals(day.replace(colour, "#"), night.replace(colour, "#"))
        }
    }

    @Test fun nightStreetsStandOutFromEveryGroundTheyCross() {
        val night = darkMapStyle(WORLD_LAYERS)
        fun colourOf(layer: String) = Regex("""(?s)\{"id":"$layer".*?-color":"#([0-9a-f]{6})"""").find(night)!!
            .groupValues[1].toInt(radix = 16)
        val grounds = listOf("background", "landuse-residential", "landuse-work", "buildings").associateWith(::colourOf)
        val side = colourOf("roads")
        val main = colourOf("roads-major")
        val edge = colourOf("roads-major-casing")
        assertEquals(side, colourOf("roads-medium"))
        grounds.forEach { (ground, colour) ->
            assertTrue("Nebenstraße auf $ground: ${contrast(side, colour)}", contrast(side, colour) >= SIDE_STREET_CONTRAST)
            assertTrue("Hauptstraße auf $ground: ${contrast(main, colour)}", contrast(main, colour) >= MAIN_ROAD_CONTRAST)
            // The edge is darker than the ground, so a main road keeps its outline where it crosses another street.
            assertTrue("Rand auf $ground", contrast(edge, 0) < contrast(colour, 0))
        }
        assertTrue(contrast(main, 0) > contrast(side, 0))
    }

    @Test fun stopsKeepTheirSignColoursAtNight() {
        val night = darkMapStyle(WORLD_LAYERS)
        assertTrue(STOP_DISC in night && STOP_GLYPH in night)
    }

    @Test fun stopsHaveTheirOwnLayersAndNoPlaceLayerDrawsThem() {
        val layers = Regex("""\{"id":"([a-z-]+)"[^\n]*\n?[^\n]*""").findAll(WORLD_LAYERS + "\n" + STOPS_NEAR_LAYER)
            .associate { it.groupValues[1] to it.value }
        listOf("stops-dot", "stops").forEach { assertTrue(it, STOP_FILTER in layers.getValue(it)) }
        // In the app the H come from the grouped stops, one per stop; the website keeps the tiles' stops.
        assertTrue(
            APP_LAYERS.contains(
                """"id":"stops-dot","type":"symbol","source":"$STOPS_SOURCE","minzoom":14,"filter":["!=",["get","near"],true]"""
            )
        )
        // The app's dots give way to the names, which circles would not: they take part in placing the labels without moving any.
        assertTrue(""""layout":{"icon-image":"$STOP_DOT","icon-allow-overlap":false,"icon-ignore-placement":true}""" in APP_LAYERS)
        assertTrue(
            APP_LAYERS.contains(
                """"id":"stops","type":"symbol","source":"$STOPS_SOURCE","minzoom":16,"filter":["!=",["get","near"],true]"""
            )
        )
        assertTrue(""""source":"$STOPS_SOURCE","minzoom":14,"filter":["==",["get","near"],true]""" in STOPS_NEAR_LAYER)
        assertTrue(""""icon-image":"$STOP_IMAGE"""" in layers.getValue("stops"))
        assertTrue(""""minzoom":16""" in layers.getValue("stops"))
        assertTrue(""""minzoom":14""" in layers.getValue("stops-dot"))
        // Hidden until the app sets the filter around the own position; only the app has this layer, not the website.
        assertTrue(""""visibility":"none"""" in STOPS_NEAR_LAYER)
        assertTrue("stops-near" !in WORLD_LAYERS)
        listOf("poi-other", "poi-shop", "poi").forEach { id ->
            STOP_CLASSES.forEach {
                assertTrue(
                    "$id: $it",
                    "\"$it\"" in layers.getValue(id).substringAfter("\"filter\"").substringBefore("\"layout\"")
                )
            }
        }
        assertTrue(STOP_CLASSES.none { "\"$it\"" in layers.getValue("poi-major") })
        // Place symbols a zoom later than the stops' H, the major places until then (design thread).
        assertTrue(
            """"minzoom":16,""" in layers.getValue("poi") &&
                """"minzoom":17,""" in layers.getValue("poi-shop") &&
                """"minzoom":18,""" in layers.getValue("poi-other") &&
                """"maxzoom":16,""" in layers.getValue("poi-major")
        )
    }

    @Test fun everyPlaceClassBelongsToOneKindAndHiddenOnesToNone() {
        val listed = PoiKind.entries.flatMap { it.classes }
        assertEquals(listed.size, listed.toSet().size)
        assertTrue(HIDDEN_POI_CLASSES.none { it in listed })
        assertTrue((STOP_CLASSES - HIDDEN_POI_CLASSES.toSet()).size == STOP_CLASSES.size && STOP_CLASSES.none { it in listed })
    }

    @Test fun eachKindHasItsSymbolAndTextColourInTheStyle() {
        PoiKind.entries.forEach {
            assertTrue(it.name, "\"${it.image}\"" in WORLD_LAYERS)
            assertTrue(it.name, "\"${it.text}\"" in WORLD_LAYERS)
        }
    }

    @Test fun sightseeingBusStopsAreNoStops() {
        // The filter compares with the lower-cased name, so the words must be lower case themselves.
        TOUR_STOP_WORDS.forEach {
            assertEquals(it, it.lowercase(), it)
            assertTrue(it, """["in","$it",["downcase",["coalesce",["get","name"],""]]]""" in STOP_FILTER)
        }
        assertTrue(STOP_FILTER.startsWith("""["all",["in",["get","class"]"""))
    }

    @Test fun fountainsHaveTheirOwnGreyLayerAndTheWaterNamesLeaveThemOut() {
        // The filter compares with the lower-cased name.
        FOUNTAIN_WORDS.forEach { assertEquals(it, it.lowercase(), it) }
        val layers = Regex(
            """\{"id":"([a-z-]+)"[^\n]*\n?[^\n]*\n?[^\n]*"""
        ).findAll(WORLD_LAYERS).associate { it.groupValues[1] to it.value }
        assertTrue(layers.getValue("water-labels").contains("""["!",$FOUNTAIN_FILTER]"""))
        assertTrue(layers.getValue("fountain-labels").contains(""""minzoom":17"""))
    }
}

// At night the streets stay faint enough not to glare, yet readable on every ground they cross.
private const val SIDE_STREET_CONTRAST = 1.35
private const val MAIN_ROAD_CONTRAST = 1.8
