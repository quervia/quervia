package de.quervia.app.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.DisplayMetrics
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt

/**
 * Places of interest from the OpenMapTiles `poi` layer, grouped into a few kinds. Each kind gets a line symbol
 * drawn in code on the same 24-unit grid as [Glyphs], so the map still needs no sprite and asks nobody for icons.
 * A `poi` class not listed here is shown as [OTHER] from a closer zoom.
 */
internal enum class PoiKind(val colour: Int, val path: String, val classes: List<String>) {
    FOOD(
        0xff737980.toInt(),
        "M7 3v6a2 2 0 0 0 4 0V3M9 3v18M17 21V3c-2.5 1.5-3.5 4.5-3.5 9H17",
        listOf("restaurant", "fast_food", "food_court")
    ),
    DRINK(
        0xff737980.toInt(),
        "M5 8h11v4a5 5 0 0 1-5 5h-1a5 5 0 0 1-5-5zM16 9h1.5a2.5 2.5 0 0 1 0 5H16M6 21h9",
        listOf("cafe", "ice_cream", "bar", "beer", "pub", "biergarten")
    ),
    SHOP(
        0xff737980.toInt(),
        "M5 8h14l-1 13H6zM9 8V6a3 3 0 0 1 6 0v2",
        listOf(
            "shop", "grocery", "supermarket", "convenience", "bakery", "butcher", "clothing_store", "alcohol_shop", "books",
            "florist", "furniture", "hardware", "doityourself", "jewelry", "gift", "electronics", "mobile_phone", "shoes", "sports",
            "toys", "optician", "hairdresser", "bicycle", "car", "department_store", "mall", "marketplace", "laundry", "music"
        )
    ),
    HEALTH(0xff737980.toInt(), "M12 5v14M5 12h14", listOf("hospital", "pharmacy", "doctors", "doctor", "dentist", "clinic", "veterinary")),
    CULTURE(
        0xff737980.toInt(),
        "M3 9l9-5 9 5M5 10v9M9.5 10v9M14.5 10v9M19 10v9M3 21h18",
        listOf(
            "museum", "art_gallery", "theatre", "cinema", "attraction", "castle", "monument", "memorial", "zoo", "aquarium",
            "library", "arts_centre", "viewpoint", "ruins"
        )
    ),
    EDUCATION(0xff737980.toInt(), "M2 9l10-5 10 5-10 5zM6 11v5c3 2 9 2 12 0v-5", listOf("school", "college", "university", "kindergarten")),
    LODGING(
        0xff737980.toInt(),
        "M3 19V6M3 15h18v4M21 15v-2a3 3 0 0 0-3-3h-7v5M7 11.5h.01",
        listOf("lodging", "hotel", "hostel", "guest_house", "motel", "campsite")
    ),
    LEISURE(
        0xff737980.toInt(),
        "M12 21v-6M12 3l6 12H6z",
        listOf("park", "garden", "playground", "stadium", "sports_centre", "swimming", "swimming_pool", "golf", "pitch", "dog_park")
    ),
    TRANSIT(
        0xff737980.toInt(),
        "M8 3h8a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H8a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3zM5 11h14M8 21l2-4M16 21l-2-4",
        listOf("aerialway", "harbor", "ferry_terminal")
    ),
    WORSHIP(0xff737980.toInt(), "M4 21V11l8-7 8 7v10M10 21v-5h4v5", listOf("place_of_worship")),
    OTHER(0xff737980.toInt(), "M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5", emptyList());

    val image get() = "poi-${name.lowercase()}"

    /** The text colour under the symbol, darker than the symbol so the name stays readable on the light map. */
    val text get() = TEXT_COLOURS.getValue(this)
}

/**
 * One quiet grey for every kind, so places do not shout over the route; the symbol tells the kinds apart.
 * Day colours only: the night style swaps each one for a lighter counterpart like every other colour of the map.
 */
private val TEXT_COLOURS = PoiKind.entries.associateWith { "#4f555c" }

/** Entrances would bury the map; parking and toilets are not what people look for on it. Stops are drawn on their own ([STOP_CLASSES]). */
internal val HIDDEN_POI_CLASSES = listOf("entrance", "parking", "bicycle_parking", "toilets", "post_box", "atm", "vending_machine")

/** `["match", class, [...], "poi-food", ..., "poi-other"]`: the image of each poi feature. */
internal fun poiImageExpression(): String = poiMatch { it.image }

/** The same match, yielding each kind's text colour. */
internal fun poiTextColourExpression(): String = poiMatch { it.text }

// OpenMapTiles files bookshops under the class library; the subclass tells them apart from public libraries.
private fun poiMatch(value: (PoiKind) -> String): String = PoiKind.entries.filter { it.classes.isNotEmpty() }
    .joinToString(
        ",",
        """["case",["==",["get","subclass"],"books"],"${value(PoiKind.SHOP)}",["match",["get","class"],""",
        ""","${value(PoiKind.OTHER)}"]]"""
    ) { kind ->
        kind.classes.joinToString(",", "[", "]") { "\"$it\"" } + ",\"${value(kind)}\""
    }

/** At night the ring takes the map's ground and the circle steps back, so the symbols do not outshine the dark map. */
internal const val POI_NIGHT_RING = "#101316"
internal const val POI_NIGHT_DISC = "#4a515b"
internal const val POI_NIGHT_GLYPH = "#e9ebed"

/** Symbols are drawn on a grid of 24 units, like Material symbols. */
private const val SYMBOL_GRID = 24f
private const val SYMBOL_STROKE = 2.6f

/** The ring that sets a symbol off the map. */
private const val RING_DP = 1.5f

/** The place symbol fills about 60 % of its circle. */
private const val GLYPH_SHARE = .6f

/** A filled grey circle with a ring and the kind's line symbol, [sizeDp] across: white on grey by day, see the night colours above. */
internal fun poiSymbol(kind: PoiKind, densityDpi: Int, sizeDp: Float = 18f, dark: Boolean = false): Bitmap {
    val scale = densityDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()
    val size = (sizeDp * scale).toInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { density = densityDpi }
    val canvas = Canvas(bitmap)
    val radius = size / 2f
    val ring = RING_DP * scale
    val glyph = if (dark) POI_NIGHT_GLYPH.toColorInt() else Color.WHITE
    canvas.drawCircle(
        radius,
        radius,
        radius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) POI_NIGHT_RING.toColorInt() else Color.WHITE
        }
    )
    canvas.drawCircle(
        radius,
        radius,
        radius - ring,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) POI_NIGHT_DISC.toColorInt() else kind.colour
        }
    )
    val unit = size * GLYPH_SHARE / SYMBOL_GRID
    canvas.translate(radius - SYMBOL_GRID / 2 * unit, radius - SYMBOL_GRID / 2 * unit)
    canvas.scale(unit, unit)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = glyph
        style = Paint.Style.STROKE
        strokeWidth = SYMBOL_STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    if (kind == PoiKind.OTHER) line.style = Paint.Style.FILL_AND_STROKE
    canvas.drawPath(PathParser().parsePathString(kind.path).toPath().asAndroidPath(), line)
    return bitmap
}

/**
 * The `poi` classes drawn as stops: OpenMapTiles files bus stops and stations under `bus`, and train, tram, light rail and
 * underground stops under `railway`.
 */
internal val STOP_CLASSES = listOf("bus", "railway")

/**
 * Words in the names of sightseeing bus stops, in lower case: Köln's „CityTour Haltestelle 4: Neumarkt“ is tagged like a
 * bus stop, but no timetable serves it (MOTIS does not know it). Measured 1.12.2026 in Köln, Berlin, Dresden and Heidelberg:
 * no stop of a timetable carries one of these words.
 */
internal val TOUR_STOP_WORDS = listOf("citytour", "city tour", "city-tour", "sightseeing", "hop on", "hop-on", "stadtrundfahrt")

internal const val STOP_IMAGE = "stop-h"

/** The stop sign's colours: a yellow disc with a green H, the same by day and at night, like the sign itself. */
internal const val STOP_DISC = "#f7d117"
internal const val STOP_GLYPH = "#0a7a3b"

/** A stop as a small dot, where its H would crowd the map: the yellow disc with a green rim, as the base map's stops. */
internal const val STOP_DOT = "stop-dot"

private const val STOP_DOT_RADIUS_DP = 3f
private const val STOP_DOT_RIM_DP = 1f

/** The colours of a stop's dot or H: its [disc] and its [glyph], the H and the rim around the disc. */
internal data class StopInk(val disc: Int, val glyph: Int)

/** The stop sign's own yellow and green. */
internal val SIGN_INK = StopInk(opaque(STOP_DISC), opaque(STOP_GLYPH))

/** An opaque colour from "#rrggbb", without Android's parser, which the style's constants are read without. */
private fun opaque(hex: String) = (OPAQUE_ALPHA or hex.removePrefix("#").toLong(radix = 16)).toInt()

private const val OPAQUE_ALPHA = 0xff000000L

/**
 * While a guidance runs the stops not on the route step back in [ridden] grey, the H a [ground] glyph on it: the route is the only
 * colour on the map then.
 */
internal fun quietInk(ridden: Int, ground: Int, dot: Boolean) = StopInk(ridden, if (dot) ridden else ground)

/** The image of [STOP_DOT] at the screen's density, in [ink]. */
internal fun stopDot(densityDpi: Int, ink: StopInk = SIGN_INK): Bitmap {
    val scale = densityDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()
    val size = (2 * (STOP_DOT_RADIUS_DP + STOP_DOT_RIM_DP) * scale).toInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { density = densityDpi }
    val canvas = Canvas(bitmap)
    val middle = size / 2f
    canvas.drawCircle(middle, middle, middle, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.glyph })
    canvas.drawCircle(middle, middle, STOP_DOT_RADIUS_DP * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.disc })
    return bitmap
}

/** The H on the same 24-unit grid as the place symbols. */
internal const val STOP_PATH = "M8.5 6.5v11M15.5 6.5v11M8.5 12h7"

/** Inside the white ring a rim in the glyph's colour, then the disc. */
private const val STOP_DISC_INSET_DP = 2.75f

/** How large the H is on the map, in dp. */
internal const val STOP_SIZE_DP = 22f

/**
 * The stop sign's H: a yellow disc with a green rim and a green H, [sizeDp] across, inside a thin ring that sets it off the map,
 * white by day and in the map's ground at night.
 */
internal fun stopSymbol(densityDpi: Int, sizeDp: Float = STOP_SIZE_DP, dark: Boolean = false, ink: StopInk = SIGN_INK): Bitmap {
    val scale = densityDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()
    val size = (sizeDp * scale).toInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { density = densityDpi }
    val canvas = Canvas(bitmap)
    val radius = size / 2f
    val green = ink.glyph
    canvas.drawCircle(
        radius,
        radius,
        radius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) POI_NIGHT_RING.toColorInt() else Color.WHITE
        }
    )
    canvas.drawCircle(radius, radius, radius - RING_DP * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = green })
    canvas.drawCircle(radius, radius, radius - STOP_DISC_INSET_DP * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.disc })
    val unit = size / SYMBOL_GRID
    canvas.scale(unit, unit)
    canvas.drawPath(
        PathParser().parsePathString(STOP_PATH).toPath().asAndroidPath(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = green
            style = Paint.Style.STROKE
            strokeWidth = SYMBOL_STROKE
            strokeCap = Paint.Cap.SQUARE
        }
    )
    return bitmap
}

internal const val RIDER_ARROW = "rider-arrow"

/** An arrow pointing up on the 24-unit grid; the map turns it to the direction of travel. */
private const val RIDER_ARROW_PATH = "M12 3L19.5 20.5 12 16.2 4.5 20.5Z"

/** How large the arrow is drawn: larger than the dot with its edge (24 dp), as the arrow fills less of its square. */
internal const val RIDER_ARROW_DP = 34f

/** Twice the 3 dp edge around the dot. */
private const val ARROW_EDGE_DP = 6f

/**
 * The rider as an arrow: [fill] like the dot, with an edge in [edge] around it like the dot's, so it stands out on the
 * route line it lies on.
 */
internal fun riderArrow(densityDpi: Int, fill: Int, edge: Int, sizeDp: Float = RIDER_ARROW_DP): Bitmap {
    val scale = densityDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()
    val size = (sizeDp * scale).toInt().coerceAtLeast(1)
    val bitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { density = densityDpi }
    val canvas = Canvas(bitmap)
    val unit = size / SYMBOL_GRID
    canvas.scale(unit, unit)
    val path = PathParser().parsePathString(RIDER_ARROW_PATH).toPath().asAndroidPath()
    // The edge is drawn as a wide stroke below the fill, so half of it shows outside.
    canvas.drawPath(
        path,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = edge
            style = Paint.Style.STROKE
            strokeWidth = ARROW_EDGE_DP / (unit / scale)
            strokeJoin = Paint.Join.ROUND
        }
    )
    canvas.drawPath(
        path,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fill
            style = Paint.Style.FILL
        }
    )
    return bitmap
}

internal const val DOT_ROOM = "dot-room"

/** How much room a dot on the map keeps free of names: the own position's dot with its edge, 12 dp around its middle. */
internal const val DOT_ROOM_DP = 24f

/** An empty square of [sizeDp]: it draws nothing, but other symbols keep out of it. */
internal fun dotRoom(densityDpi: Int, sizeDp: Float = DOT_ROOM_DP): Bitmap {
    val scale = densityDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()
    val size = (sizeDp * scale).toInt().coerceAtLeast(1)
    return createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { density = densityDpi }
}
