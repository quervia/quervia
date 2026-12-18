package de.quervia.app.map

import androidx.compose.ui.graphics.toArgb
import de.quervia.app.transit.cssHex
import de.quervia.app.ui.Palette
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection

internal data class MapStyleSetup(
    val colors: Palette,
    val densityDpi: Int,
    val stopText: Float,
    val navigating: Boolean,
    val fixedView: Boolean
)

/** Prepares the MapLibre [Style.Builder] with all symbols, stop icons, rider arrow and place pins. */
internal fun buildMapStyle(themedStyle: String, colors: Palette, densityDpi: Int): Style.Builder =
    Style.Builder().fromJson(themedStyle).apply {
        PoiKind.entries.forEach { withImage(it.image, poiSymbol(it, densityDpi, dark = colors.dark)) }
        withImage(STOP_IMAGE, stopSymbol(densityDpi, dark = colors.dark))
        withImage(STOP_DOT, stopDot(densityDpi))
        withImage(RIDER_ARROW, riderArrow(densityDpi, colors.accent.toArgb(), colors.surface.toArgb()))
        withImage(DOT_ROOM, dotRoom(densityDpi))
        withImage(PLACE_PIN, placePin(densityDpi, colors.text.toArgb(), colors.surface.toArgb()))
        withImage(PLACE_PIN_STOP, placePin(densityDpi, colors.text.toArgb(), colors.surface.toArgb(), pinStopSign(densityDpi, colors.dark)))
    }

/** Installs route, transfer, stop, endpoint, place pin, accuracy and rider layers onto a freshly loaded [style]. */
internal fun installMapLayers(style: Style, config: MapStyleSetup) {
    // The route with its stops and transfers lies below the map's names: a name keeps its letters over the route, while
    // start, destination and the own position stay on top of everything and the names move aside for them. The stops'
    // dots, symbols only so they give way to the route's marks, stay below the route.
    val names = style.layers.firstOrNull { it is SymbolLayer && it.id != "stops-dot" }?.id
    val underNames: (Layer) -> Unit = { layer ->
        if (names != null) style.addLayerBelow(layer, names) else style.addLayer(layer)
    }
    addRouteLayers(style, config.colors, config.densityDpi, underNames)
    addTransferAndStopLayers(style, config.colors, underNames)
    addEndpointAndPlaceLayers(style, config.colors)
    addRiderLayers(style, config.colors)
    addRouteMarks(style, config.colors, config.stopText)
    // While a route is followed the map is quiet: place symbols only once zoomed far in, as in the car; stops stay.
    if (config.navigating) PLACE_SYMBOL_LAYERS.forEach { style.getLayer(it)?.minZoom = QUIET_PLACE_ZOOM }
    if (config.fixedView) PLACE_NAME_LAYERS.forEach { style.getLayer(it)?.setProperties(visibility(Property.NONE)) }
}

private fun addTransferAndStopLayers(style: Style, colors: Palette, underNames: (Layer) -> Unit) {
    // A transfer whose two stops read as one place: a white capsule edged in ink from where one ride is left to where the
    // next is boarded, the walk between them dotted inside it; at one and the same stop a ring of the capsule's size.
    style.addSource(GeoJsonSource(TRANSFERS, emptyFeatures()))
    val capsule = Expression.eq(Expression.geometryType(), Expression.literal("LineString"))
    underNames(
        LineLayer("transfer-casing", TRANSFERS).withFilter(capsule)
            .withProperties(lineColor(colors.text.toArgb()), lineWidth(TRANSFER_CASING_DP), lineCap("round"), lineJoin("round"))
    )
    underNames(
        LineLayer("transfer", TRANSFERS).withFilter(capsule)
            .withProperties(lineColor(colors.surface.toArgb()), lineWidth(TRANSFER_LINE_DP), lineCap("round"), lineJoin("round"))
    )
    underNames(
        CircleLayer("transfer-stop", TRANSFERS).withFilter(Expression.not(capsule))
            .withProperties(
                circleRadius(TRANSFER_RING_RADIUS_DP),
                circleColor(colors.surface.toArgb()),
                circleStrokeColor(colors.text.toArgb()),
                circleStrokeWidth(TRANSFER_RING_STROKE_DP)
            )
    )
    // Where a ride is boarded or left: a white dot ringed in its line colour, grey for a cancelled ride; the stops a ride
    // passes smaller.
    style.addSource(GeoJsonSource(RIDE_STOPS, emptyFeatures()))
    underNames(
        CircleLayer(RIDE_STOPS, RIDE_STOPS).withProperties(
            circleRadius(
                Expression.switchCase(
                    Expression.get("passed"),
                    Expression.literal(PASSED_STOP_RADIUS_DP),
                    Expression.literal(RIDE_STOP_RADIUS_DP)
                )
            ),
            circleColor(colors.surface.toArgb()),
            circleStrokeColor(Expression.toColor(Expression.get("color"))),
            circleStrokeWidth(RIDE_STOP_STROKE_DP)
        )
    )
}

private fun addEndpointAndPlaceLayers(style: Style, colors: Palette) {
    style.addSource(GeoJsonSource("points", emptyFeatures()))
    // Same symbols as the search fields: the start a hollow ring, the destination a filled dot.
    val start = Expression.eq(Expression.get("kind"), Expression.literal(PointKind.START.key))
    style.addLayer(
        CircleLayer("endpoints", "points").withProperties(
            circleRadius(ENDPOINT_RADIUS_DP),
            circleColor(Expression.switchCase(start, Expression.color(colors.surface.toArgb()), Expression.color(colors.accent.toArgb()))),
            circleStrokeColor(
                Expression.switchCase(start, Expression.color(colors.accent.toArgb()), Expression.color(colors.surface.toArgb()))
            ),
            circleStrokeWidth(
                Expression.switchCase(
                    start,
                    Expression.literal(START_STROKE_DP),
                    Expression.literal(DESTINATION_STROKE_DP)
                )
            )
        )
    )
    // The place view's place: a pin with its tip on it, unlike the own position's disc; a stop's pin carries its H. The
    // names move aside for it.
    style.addSource(GeoJsonSource("place", emptyFeatures()))
    val pin = Expression.switchCase(Expression.get("stop"), Expression.literal(PLACE_PIN_STOP), Expression.literal(PLACE_PIN))
    style.addLayer(
        SymbolLayer("place", "place").withProperties(
            iconImage(pin),
            iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            iconOffset(arrayOf(0f, PIN_EDGE_DP)),
            iconAllowOverlap(true)
        )
    )
}

private fun addRiderLayers(style: Style, colors: Palette) {
    val accent = colors.accent.toArgb().cssHex()
    val casing = colors.surface.toArgb().cssHex()
    style.addSource(GeoJsonSource("accuracy", emptyFeatures()))
    style.addLayer(
        FillLayer("accuracy", "accuracy").withProperties(fillColor(accent), fillOpacity(ACCURACY_OPACITY), fillOutlineColor(accent))
    )
    style.addSource(GeoJsonSource("rider", emptyFeatures()))
    // The halo lies flat on the tilted map like the arrow; on the flat planning map it is the same circle as before.
    style.addLayer(
        CircleLayer("rider-halo", "rider").withProperties(
            circleRadius(POSITION_HALO_DP),
            circleColor(accent),
            circleOpacity(HALO_OPACITY),
            circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
        )
    )
    // With a direction of travel the rider is an arrow turned to it, flat on the map, so it keeps pointing the way
    // of travel when the user turns the map; without one a dot.
    val turned = Expression.has(HEADING)
    style.addLayer(
        CircleLayer("rider", "rider").withFilter(Expression.not(turned))
            .withProperties(
                circleRadius(POSITION_DOT_DP),
                circleColor(accent),
                circleStrokeColor(casing),
                circleStrokeWidth(POSITION_RIM_DP)
            )
    )
    style.addLayer(
        SymbolLayer(RIDER_ARROW, "rider").withFilter(turned).withProperties(
            iconImage(RIDER_ARROW),
            iconRotate(Expression.toNumber(Expression.get(HEADING))),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            iconAllowOverlap(true),
            iconIgnorePlacement(true)
        )
    )
}

private fun emptyFeatures() = FeatureCollection.fromFeatures(emptyArray<Feature>())

private const val TRANSFER_CASING_DP = 16f
private const val TRANSFER_LINE_DP = 12f
private const val TRANSFER_RING_RADIUS_DP = 6f
private const val TRANSFER_RING_STROKE_DP = 2f
private const val PASSED_STOP_RADIUS_DP = 3.5f
private const val RIDE_STOP_RADIUS_DP = 4.5f
private const val RIDE_STOP_STROKE_DP = 2.5f
private const val ENDPOINT_RADIUS_DP = 7f
private const val START_STROKE_DP = 3f
private const val DESTINATION_STROKE_DP = 2f
private const val ACCURACY_OPACITY = .12f
private const val HALO_OPACITY = .2f
