package de.quervia.app.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * The complete map style for the OpenMapTiles schema of the world tiles. Tiles come only from the own endpoint; glyphs
 * are bundled assets (Noto Sans, OFL) and the place symbols are drawn in code ([poiSymbol]), so there is no sprite, font or style
 * request to anyone else. The map is kept quiet, close to one grey: colour belongs to the route drawn on it.
 */
internal fun worldStyle(base: String): String = JSONObject().apply {
    put("version", STYLE_SPEC_VERSION)
    put("glyphs", "asset://glyphs/{fontstack}/{range}.pbf")
    put(
        "sources",
        JSONObject().put(
            "world",
            JSONObject()
                .put("type", "vector").put("tiles", JSONArray().put("$base/tiles/{z}/{x}/{y}"))
                .put("minzoom", 0).put("maxzoom", TILES_MAX_ZOOM)
                .put("attribution", MAP_ATTRIBUTION)
        )
            // The stops the map shows as H, one per stop, filled by the app from the tiles' stops.
            .put(
                STOPS_SOURCE,
                JSONObject().put("type", "geojson").put("data", JSONObject().put("type", "FeatureCollection").put("features", JSONArray()))
            )
    )
    put("layers", JSONArray(APP_LAYERS.replace("LABEL", LABEL)).put(JSONObject(STOPS_NEAR_LAYER.replace("LABEL", LABEL))))
}.toString()

/** The MapLibre style specification this style follows. */
private const val STYLE_SPEC_VERSION = 8

/** The own tiles go up to zoom 14; the map draws them larger beyond that. */
private const val TILES_MAX_ZOOM = 14

internal const val MAP_ATTRIBUTION = "© OpenMapTiles © OpenStreetMap contributors · ODbL"

/** The source of the congestion on motorways and of where it lies; the location table's licence (CC BY 4.0) asks for both. */
internal const val JAM_ATTRIBUTION = "Die Autobahn GmbH des Bundes, verortet mit der Location Code List der BASt (CC BY 4.0)"

/** The sources of the terrain tiles in Germany ask for their names wherever the heights are used. */
internal const val HEIGHTS_ATTRIBUTION =
    "Terrain Tiles (AWS Open Data): EU-DEM, erstellt mit Copernicus-Daten der Europäischen Union; SRTM, U.S. Geological Survey"

/** DB-IP's licence (CC BY 4.0) asks for its name wherever its data is used. */
internal const val ROUGH_START_ATTRIBUTION = "IP Geolocation by DB-IP (db-ip.com), CC BY 4.0"

// Only Latin glyph ranges ship with the app: a feature without a German or Latin name stays unlabelled instead of showing gaps.
internal const val LABEL = """["coalesce",["get","name:de"],["get","name:latin"]]"""

/**
 * Every layer that draws place symbols, and the names of fountains that look like them; while a route is followed they show
 * only once zoomed far in ([QUIET_PLACE_ZOOM]).
 */
internal val PLACE_SYMBOL_LAYERS = listOf("poi-major", "poi", "poi-shop", "poi-other", "fountain-labels")

/**
 * The names of cities, towns, suburbs and quarters. The trip's inset leaves them out: its title names the place already, and its
 * edge would cut them.
 */
internal val PLACE_NAME_LAYERS = listOf("place-labels-local", "place-labels-district", "place-labels")

/**
 * From this zoom on place symbols show while a route is followed (in the car and in the guidance on the phone): at the
 * following zoom the street and the route speak alone. Stops stay on the phone.
 */
internal const val QUIET_PLACE_ZOOM = 18f

/** Every layer that draws stops; Android Auto hides them. */
internal val STOP_LAYERS = listOf("stops-dot", "stops", "stops-near")

/**
 * `poi` features of the stop classes: bus stops and stations, tram, light rail, underground and train stops; without the stops
 * of sightseeing buses ([TOUR_STOP_WORDS]), which the tiles file like any bus stop and tell apart only by their name.
 */
internal val STOP_FILTER = """["all",["in",["get","class"],["literal",${STOP_CLASSES.joinToString(",", "[", "]") { "\"$it\"" }}]],""" +
    """["!",["any",${TOUR_STOP_WORDS.joinToString(",") { """["in","$it",["downcase",["coalesce",["get","name"],""]]]""" }}]]]"""

/** The name sits beside the H, as on the sketches, and moves to another side where something else is in the way. */
private const val STOP_LAYOUT = """{"icon-image":"$STOP_IMAGE","icon-size":1,"symbol-sort-key":["get","rank"],"text-field":LABEL,"text-font":["Noto Sans Regular"],
    "text-size":12,"text-max-width":8,"text-variable-anchor":["left","right","top","bottom"],
    "text-radial-offset":1.1,"text-justify":"auto","text-optional":true}"""

/** Names of stops in the ink of the other names that matter on the map. */
private const val STOP_PAINT = """{"text-color":"#111418","text-halo-color":"#ffffff","text-halo-width":1.5}"""

private fun String.withStops() = replace("STOP_LAYOUT", STOP_LAYOUT).replace("STOP_PAINT", STOP_PAINT)
    .replace("STOP_FILTER", STOP_FILTER).replace("STOP_DISC", STOP_DISC).replace("STOP_GLYPH", STOP_GLYPH)

/**
 * Stops on the start map: [WORLD_LAYERS] draw every bus, tram and train stop as a small dot from zoom 14 and as the stop
 * sign's H with its name from zoom 16. The tiles hold each mast of a stop on its own, so in the app the H come from
 * [STOPS_SOURCE] instead, one per stop ([groupStops]); the website keeps the tiles' masts. The ones in walking distance are
 * drawn by this layer, which only the app has: H with their name from zoom 14, hidden until the start map has a precise
 * position ([showStops]). It comes last, so its symbols are placed before every other label.
 */
internal val STOPS_NEAR_LAYER = """{"id":"stops-near","type":"symbol","source":"$STOPS_SOURCE","minzoom":14,"filter":["==",["get","near"],true],
    "layout":STOP_LAYOUT_HIDDEN,"paint":STOP_PAINT}""".replace(
    "STOP_LAYOUT_HIDDEN",
    STOP_LAYOUT.dropLast(1) + ""","visibility":"none"}"""
).withStops()

internal const val STOPS_SOURCE = "stops"

/**
 * Words in the names of fountains, in lower case. The tiles file a fountain's basin as a lake, with nothing but its name to
 * tell it apart: in Köln and Bonn (2.12.2026) a few square metres each, e.g. Römerbrunnen, Domfontäne, Wasserstele, Kaiserbrunnen.
 * Blue names belong to water seen as an area; a fountain's name comes late and in the grey of the place names. A pond or lake
 * named after a fountain (Brunnenweiher) stays water.
 */
internal val FOUNTAIN_WORDS = listOf("brunnen", "fontäne", "fontaene", "fountain", "wasserstele", "wasserspiel")
private val WATER_WORDS = listOf("weiher", "see", "teich")

/** Whether a `water_name` feature is a fountain ([FOUNTAIN_WORDS]). */
internal val FOUNTAIN_FILTER = run {
    fun anyWord(words: List<String>) =
        """["any",${words.joinToString(",") { """["in","$it",["downcase",["coalesce",["get","name"],""]]]""" }}]"""
    """["all",${anyWord(FOUNTAIN_WORDS)},["!",${anyWord(WATER_WORDS)}]]"""
}

// The poi layers sit below the street names: a later symbol layer is placed first, and street names matter more for finding the way.
internal val WORLD_LAYERS = """[
    {"id":"background","type":"background","paint":{"background-color":"#efefeb"}},
    {"id":"landcover-ice","type":"fill","source":"world","source-layer":"landcover","filter":["==",["get","class"],"ice"],"paint":{"fill-color":"#f6f7f7"}},
    {"id":"landcover-sand","type":"fill","source":"world","source-layer":"landcover","filter":["==",["get","class"],"sand"],"paint":{"fill-color":"#ebe9df"}},
    {"id":"landcover-wood","type":"fill","source":"world","source-layer":"landcover","filter":["==",["get","class"],"wood"],"paint":{"fill-color":"#e0e6d9"}},
    {"id":"landcover-grass","type":"fill","source":"world","source-layer":"landcover","filter":["in",["get","class"],["literal",["grass","farmland","wetland"]]],
     "paint":{"fill-color":"#e6eadf","fill-opacity":0.7}},
    {"id":"landuse-residential","type":"fill","source":"world","source-layer":"landuse","minzoom":8,
     "filter":["in",["get","class"],["literal",["residential","suburb","neighbourhood"]]],"paint":{"fill-color":"#e9eae5"}},
    {"id":"landuse-work","type":"fill","source":"world","source-layer":"landuse","minzoom":10,
     "filter":["in",["get","class"],["literal",["industrial","commercial","retail","railway"]]],"paint":{"fill-color":"#e7e6e8"}},
    {"id":"park","type":"fill","source":"world","source-layer":"park","paint":{"fill-color":"#dde6d5","fill-opacity":0.8}},
    {"id":"water","type":"fill","source":"world","source-layer":"water","filter":["!=",["get","brunnel"],"tunnel"],"paint":{"fill-color":"#b8d2e1"}},
    {"id":"waterway","type":"line","source":"world","source-layer":"waterway","minzoom":8,"filter":["!=",["get","brunnel"],"tunnel"],
     "paint":{"line-color":"#b8d2e1","line-width":["interpolate",["linear"],["zoom"],8,0.5,14,2,17,6]}},
    {"id":"buildings","type":"fill","source":"world","source-layer":"building","paint":{"fill-color":"#dddfd9"}},
    {"id":"boundary-state","type":"line","source":"world","source-layer":"boundary","minzoom":4,
     "filter":["all",["==",["get","admin_level"],4],["!=",["get","maritime"],1]],
     "paint":{"line-color":"#bdb9c2","line-width":1,"line-dasharray":[3,2]}},
    {"id":"boundary-country","type":"line","source":"world","source-layer":"boundary",
     "filter":["all",["==",["get","admin_level"],2],["!=",["get","maritime"],1]],
     "paint":{"line-color":"#9a95a1","line-width":["interpolate",["linear"],["zoom"],2,0.6,8,1.5]}},
    {"id":"rail","type":"line","source":"world","source-layer":"transportation","minzoom":10,
     "filter":["all",["==",["get","class"],"rail"],["!=",["get","brunnel"],"tunnel"]],
     "paint":{"line-color":"#bfc2bf","line-width":["interpolate",["linear"],["zoom"],10,0.6,16,2],"line-dasharray":[4,3]}},
    {"id":"ferry","type":"line","source":"world","source-layer":"transportation","minzoom":8,"filter":["==",["get","class"],"ferry"],
     "paint":{"line-color":"#a3bccb","line-width":1,"line-dasharray":[3,3]}},
    {"id":"roads-major-casing","type":"line","source":"world","source-layer":"transportation","minzoom":4,
     "filter":["in",["get","class"],["literal",["motorway","trunk","primary"]]],
     "paint":{"line-color":"#c6c9c3","line-width":["interpolate",["linear"],["zoom"],4,["match",["get","class"],["motorway","trunk"],1.6,1.2],8,["match",["get","class"],["motorway","trunk"],3.2,2.2],14,["match",["get","class"],["motorway","trunk"],7.5,6.5],17,16]}},
    {"id":"roads","type":"line","source":"world","source-layer":"transportation","minzoom":12,
     "filter":["in",["get","class"],["literal",["minor","service","track","path","busway"]]],
     "paint":{"line-color":"#fdfdfc","line-width":["interpolate",["linear"],["zoom"],12,0.5,14,2,17,8]}},
    {"id":"roads-medium","type":"line","source":"world","source-layer":"transportation","minzoom":8,
     "filter":["in",["get","class"],["literal",["secondary","tertiary"]]],
     "paint":{"line-color":"#fdfdfc","line-width":["interpolate",["linear"],["zoom"],8,0.5,14,3.5,17,12]}},
    {"id":"roads-major","type":"line","source":"world","source-layer":"transportation","minzoom":4,
     "filter":["in",["get","class"],["literal",["motorway","trunk","primary"]]],
     "paint":{"line-color":"#fafaf6","line-width":["interpolate",["linear"],["zoom"],4,["match",["get","class"],["motorway","trunk"],0.7,0.4],8,["match",["get","class"],["motorway","trunk"],1.8,1],14,["match",["get","class"],["motorway","trunk"],6,5],17,14]}},
    {"id":"stops-dot","type":"circle","source":"world","source-layer":"poi","minzoom":14,"filter":STOP_FILTER,
     "paint":{"circle-radius":3,"circle-color":"STOP_DISC","circle-stroke-color":"STOP_GLYPH","circle-stroke-width":1}},
    {"id":"poi-other","type":"symbol","source":"world","source-layer":"poi","minzoom":18,
     "filter":["all",["has","name"],["!",["in",["get","class"],["literal",POI_HIDDEN]]],["==",POI_IMAGE,"poi-other"]],
     "layout":POI_LAYOUT,"paint":POI_PAINT},
    {"id":"poi-shop","type":"symbol","source":"world","source-layer":"poi","minzoom":17,
     "filter":["all",["has","name"],["!",["in",["get","class"],["literal",POI_HIDDEN]]],["==",POI_IMAGE,"poi-shop"]],
     "layout":POI_LAYOUT,"paint":POI_PAINT},
    {"id":"poi","type":"symbol","source":"world","source-layer":"poi","minzoom":16,
     "filter":["all",["has","name"],["!",["in",["get","class"],["literal",POI_HIDDEN]]],["!",["in",POI_IMAGE,["literal",["poi-other","poi-shop"]]]]],
     "layout":POI_LAYOUT,"paint":POI_PAINT},
    {"id":"poi-major","type":"symbol","source":"world","source-layer":"poi","minzoom":13,"maxzoom":16,
     "filter":["all",["has","name"],["in",["get","class"],["literal",["hospital","museum","attraction","castle","zoo","stadium","college"]]],["<=",["get","rank"],3]],
     "layout":POI_LAYOUT,"paint":POI_PAINT},
    {"id":"stops","type":"symbol","source":"world","source-layer":"poi","minzoom":16,"filter":STOP_FILTER,"layout":STOP_LAYOUT,"paint":STOP_PAINT},
    {"id":"road-labels","type":"symbol","source":"world","source-layer":"transportation_name","minzoom":13,
     "layout":{"symbol-placement":"line","text-field":LABEL,"text-font":["Noto Sans Regular"],"text-size":12},
     "paint":{"text-color":"#4a4f56","text-halo-color":"#ffffff","text-halo-width":1.5}},
    {"id":"water-labels","type":"symbol","source":"world","source-layer":"water_name",
     "filter":["all",["in",["get","class"],["literal",["ocean","sea","lake","bay"]]],["!",FOUNTAIN]],
     "layout":{"text-field":LABEL,"text-font":["Noto Sans Regular"],"text-size":["match",["get","class"],"ocean",14,12],"text-max-width":8},
     "paint":{"text-color":"#5b7f93","text-halo-color":"#ffffff","text-halo-width":1}},
    {"id":"fountain-labels","type":"symbol","source":"world","source-layer":"water_name","minzoom":17,
     "filter":["all",["==",["get","class"],"lake"],FOUNTAIN],
     "layout":{"text-field":LABEL,"text-font":["Noto Sans Regular"],"text-size":11,"text-max-width":8},
     "paint":{"text-color":"#4f555c","text-halo-color":"#ffffff","text-halo-width":1.5}},
    {"id":"place-labels-local","type":"symbol","source":"world","source-layer":"place","minzoom":13,
     "filter":["in",["get","class"],["literal",["quarter","neighbourhood","hamlet"]]],
     "layout":{"text-field":LABEL,"text-font":["Noto Sans Regular"],"text-size":11},
     "paint":{"text-color":"#555b62","text-halo-color":"#ffffff","text-halo-width":1.5}},
    {"id":"place-labels-district","type":"symbol","source":"world","source-layer":"place","minzoom":10,
     "filter":["in",["get","class"],["literal",["suburb","village"]]],
     "layout":{"text-field":LABEL,"text-font":["Noto Sans Regular"],"text-size":13,PLACE_ANCHORS},
     "paint":{"text-color":"#111418","text-halo-color":"#ffffff","text-halo-width":2}},
    {"id":"place-labels","type":"symbol","source":"world","source-layer":"place","minzoom":4,
     "filter":["in",["get","class"],["literal",["city","town"]]],
     "layout":{"text-field":LABEL,"text-font":["Noto Sans Bold"],"text-size":["interpolate",["linear"],["zoom"],4,["match",["get","class"],"city",11,10],10,["match",["get","class"],"city",17,14]],
               "symbol-sort-key":["get","rank"],PLACE_ANCHORS},
     "paint":{"text-color":"#111418","text-halo-color":"#ffffff","text-halo-width":2}},
    {"id":"state-labels","type":"symbol","source":"world","source-layer":"place","minzoom":4,"maxzoom":8,"filter":["==",["get","class"],"state"],
     "layout":{"text-field":LABEL,"text-font":["Noto Sans Regular"],"text-size":11,"text-transform":"uppercase","text-letter-spacing":0.1},
     "paint":{"text-color":"#7d7884","text-halo-color":"#ffffff","text-halo-width":1}},
    {"id":"country-labels","type":"symbol","source":"world","source-layer":"place","maxzoom":8,"filter":["==",["get","class"],"country"],
     "layout":{"text-field":LABEL,"text-font":["Noto Sans Bold"],"text-size":["interpolate",["linear"],["zoom"],1,10,6,16],"text-max-width":7,
               "symbol-sort-key":["get","rank"]},
     "paint":{"text-color":"#45414b","text-halo-color":"#ffffff","text-halo-width":2}}
]"""
    .withStops()
    .replace(
        "POI_LAYOUT",
        """{"icon-image":POI_IMAGE,"icon-size":1,"symbol-sort-key":["get","rank"],"text-field":LABEL,"text-font":["Noto Sans Regular"],
        "text-size":11,"text-max-width":8,"text-anchor":"top","text-offset":[0,0.9],"text-optional":true}"""
    )
    // A town's name stands on its point; where that is taken, e.g. by the start or destination of a route, it moves to a side.
    // The offset clears the room the start keeps (12 dp around its middle) also when the town's point lies right under it.
    .replace("PLACE_ANCHORS", """"text-variable-anchor":["center","left","right","top","bottom"],"text-radial-offset":1.1""")
    .replace("FOUNTAIN", FOUNTAIN_FILTER)
    .replace("POI_PAINT", """{"text-color":POI_TEXT,"text-halo-color":"#ffffff","text-halo-width":1.5}""")
    // Stops have layers of their own.
    .replace("POI_HIDDEN", (HIDDEN_POI_CLASSES + STOP_CLASSES).joinToString(",", "[", "]") { "\"$it\"" })
    .replace("POI_IMAGE", poiImageExpression())
    .replace("POI_TEXT", poiTextColourExpression())

/**
 * The app's layers: [WORLD_LAYERS] with the stops' dots and H drawn from [STOPS_SOURCE], one per stop, those beyond walking distance.
 * The dots are a symbol ([STOP_DOT]) rather than circles: circles take no part in placing the labels, so a dot would show through
 * the name of a route's stop or a pill; as a symbol it gives way to them, and to every other name, without moving any aside.
 */
internal val APP_LAYERS = listOf("stops-dot", "stops").fold(WORLD_LAYERS) { layers, id ->
    val start = layers.indexOf("""{"id":"$id",""").also { require(it >= 0) { "$id layer not found" } }
    val head = layers.substring(start, layers.indexOf(STOP_FILTER, start) + STOP_FILTER.length)
    layers.replace(
        head,
        head.replace(""""source":"world","source-layer":"poi"""", """"source":"$STOPS_SOURCE"""")
            .replace(STOP_FILTER, """["!=",["get","near"],true]""")
    )
}.let { layers ->
    val start = layers.indexOf("""{"id":"stops-dot",""")
    val end = layers.indexOf("}}", start) + 2
    val dot = layers.substring(start, end)
    layers.replace(
        dot,
        dot.replace(""""type":"circle"""", """"type":"symbol"""").replace(
            Regex(""""paint":\{[^}]*\}"""),
            """"layout":{"icon-image":"$STOP_DOT","icon-allow-overlap":false,"icon-ignore-placement":true}"""
        )
    )
}

/** Night variant of the world style: the same layers, with each light colour swapped for its dark counterpart in one pass. */
internal fun darkMapStyle(style: String): String = Regex("#[0-9a-fA-F]{6}").replace(style) { NIGHT[it.value.lowercase()] ?: it.value }

private val NIGHT = mapOf(
    "#efefeb" to "#101316", "#f6f7f7" to "#1b1f23", "#ebe9df" to "#1a1b19", "#e0e6d9" to "#131a16", "#e6eadf" to "#141a17",
    "#e9eae5" to "#15191d", "#e7e6e8" to "#18191d", "#dde6d5" to "#141d18", "#b8d2e1" to "#17303f", "#dddfd9" to "#1c2126",
    "#bdb9c2" to "#45414d", "#9a95a1" to "#676270", "#bfc2bf" to "#3a4047", "#a3bccb" to "#2f4a5a", "#fdfdfc" to "#343b45",
    "#fafaf6" to "#444d59", "#4a4f56" to "#aeb4bb", "#ffffff" to "#101316", "#5b7f93" to "#6f9bb2", "#555b62" to "#9ea5ad",
    "#111418" to "#e9ebed", "#7d7884" to "#a39eab", "#45414b" to "#c9c5d0",
    // The edge under the main roads: darker than the ground at night, so a road keeps its outline where it crosses another or a bridge.
    "#c6c9c3" to "#0d1013",
    // Place-of-interest names, see PoiKind.
    "#4f555c" to "#b3b9c0"
)
