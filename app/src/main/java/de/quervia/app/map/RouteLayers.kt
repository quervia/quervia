package de.quervia.app.map

import androidx.compose.ui.graphics.toArgb
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.Vehicle
import de.quervia.app.transit.cssHex
import de.quervia.app.transit.mix
import de.quervia.app.ui.Palette
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circlePitchAlignment
import org.maplibre.android.style.layers.PropertyFactory.circlePitchScale
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconPadding
import org.maplibre.android.style.layers.PropertyFactory.iconPitchAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.linePattern
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.symbolSortKey
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textJustify
import org.maplibre.android.style.layers.PropertyFactory.textPadding
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.textVariableAnchorOffset
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** The property of a stretch of the route with its [RouteLook]. */
internal const val LOOK = "look"

/** The layers that draw the route; tests read what they drew. */
internal const val ROUTE_CASING = "route-casing"
internal const val ROUTE_LINE = "route-line"
internal const val OFFERED_LINE = "offered-line"
internal const val CAR_CORE = "car-core"
internal const val WALK_ROUTE = "walk-route"
internal const val WALKED_ROUTE = "walked-route"
internal const val OFFERED_WALK_ROUTE = "offered-walk-route"
internal const val ROUTE_PILLS = "route-pills"
internal const val ROUTE_LABELS = "route-labels"
internal const val BOARDING_PILL = "boarding-pill"
internal const val BOARDING = "boarding"
internal const val NEXT_STOP_LABEL = "next-stop-label"
internal const val END_STOP_LABELS = "end-stop-labels"
internal const val ENDPOINTS_ROOM = "endpoints-room"
internal const val RIDER_ROOM = "rider-room"
internal const val NEXT_TURN = "next-turn"

/** Whether a stop's name is that of where the route's rides begin or end. */
internal const val END = "end"
internal const val VEHICLE = "vehicle"

/** The source of the route's stretches, each with its [LOOK]. */
internal const val ROUTE_SOURCE = "route"
private const val WALK_DOT = "walk-dot"
private const val WALKED_DOT = "walked-dot"
private const val OFFERED_WALK_DOT = "offered-walk-dot"

/** The halo under each look, in dp; the line on it below. Rides on a 10 dp halo, a cancelled one thin on 7 dp, walks on 8 dp. */
internal val CASING = mapOf(
    RouteLook.RIDE to 10f, RouteLook.RIDDEN to 10f, RouteLook.OFFERED to 10f, RouteLook.CANCELLED to 7f,
    RouteLook.SCHEMATIC to 7f, RouteLook.WALK to 8f, RouteLook.WALKED to 8f, RouteLook.OFFERED_WALK to 8f, RouteLook.BIKE to 10f,
    RouteLook.CAR to 12f, RouteLook.DRIVEN to 12f
)

internal val LINE = mapOf(
    RouteLook.RIDE to 6f,
    RouteLook.RIDDEN to 6f,
    RouteLook.OFFERED to 6f,
    RouteLook.CANCELLED to 3f,
    RouteLook.SCHEMATIC to 3f,
    RouteLook.BIKE to 6f,
    RouteLook.CAR to CAR_BAND_DP,
    RouteLook.DRIVEN to CAR_BAND_DP
)

/** The car's band, its ink edges included, in dp; at the far end of the tilted map it is drawn wider ([widenCarBand]). */
internal const val CAR_BAND_DP = 8.5f

/** The car route's light core, which makes it the only hollow line. */
internal const val CAR_CORE_DP = 3.5f

@Suppress("SpreadOperator") // Built once per style, and again only where the car's band widens.
internal fun widthBy(widths: Map<RouteLook, Float>): Expression = Expression.match(
    Expression.get(LOOK),
    Expression.literal(0f),
    *widths.flatMap { (look, width) -> listOf(Expression.stop(look.name, width)) }.toTypedArray()
)

// A plain comparison: a "match" whose label is a literal array is no valid filter, and MapLibre then draws every feature.
private fun lookIs(look: RouteLook) = Expression.eq(Expression.get(LOOK), look.name)

/**
 * The route's layers, all below the map's names ([underNames]): the halo of every stretch, the lines, the car route's core and the
 * dotted walks; above the names the pills on the route and the names of its stops, which take precedence over the map's own.
 */
@Suppress("SpreadOperator") // Once per style; the shared round ends are spread into each layer.
internal fun addRouteLayers(style: Style, colors: Palette, densityDpi: Int, underNames: (Layer) -> Unit) {
    style.addImage(WALK_DOT, walkDot(densityDpi, colors.text.toArgb()))
    style.addImage(WALKED_DOT, walkDot(densityDpi, colors.ridden.toArgb()))
    style.addImage(OFFERED_WALK_DOT, walkDot(densityDpi, mix(colors.surface, colors.text, OFFER_SHARE).toArgb()))
    style.addSource(GeoJsonSource(ROUTE_SOURCE, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val round = arrayOf(lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND))
    underNames(
        LineLayer(
            ROUTE_CASING,
            ROUTE_SOURCE
        ).withProperties(lineColor(Expression.toColor(Expression.get("casing"))), lineWidth(widthBy(CASING)), *round)
    )
    underNames(
        LineLayer(ROUTE_LINE, ROUTE_SOURCE).withFilter(Expression.all(Expression.has("color"), Expression.not(lookIs(RouteLook.OFFERED))))
            .withProperties(lineColor(Expression.toColor(Expression.get("color"))), lineWidth(widthBy(LINE)), *round)
    )
    // An offered ride in its full line colour, dashed like its pill; square dash ends, as round ones would close the gaps.
    underNames(
        LineLayer(OFFERED_LINE, ROUTE_SOURCE).withFilter(lookIs(RouteLook.OFFERED)).withProperties(
            lineColor(Expression.toColor(Expression.get("color"))),
            lineWidth(LINE.getValue(RouteLook.OFFERED)),
            lineDasharray(OFFER_DASH),
            lineCap(Property.LINE_CAP_BUTT),
            lineJoin(Property.LINE_JOIN_ROUND)
        )
    )
    underNames(
        LineLayer(CAR_CORE, ROUTE_SOURCE).withFilter(Expression.any(lookIs(RouteLook.CAR), lookIs(RouteLook.DRIVEN)))
            .withProperties(lineColor(Expression.toColor(Expression.get("casing"))), lineWidth(CAR_CORE_DP), *round)
    )
    underNames(
        LineLayer(WALK_ROUTE, ROUTE_SOURCE).withFilter(lookIs(RouteLook.WALK)).withProperties(linePattern(WALK_DOT), lineWidth(WALK_DOT_DP))
    )
    underNames(
        LineLayer(
            WALKED_ROUTE,
            ROUTE_SOURCE
        ).withFilter(lookIs(RouteLook.WALKED)).withProperties(linePattern(WALKED_DOT), lineWidth(WALK_DOT_DP))
    )
    // The way to an offered ride not taken yet, as light as the offer's stroke.
    underNames(
        LineLayer(OFFERED_WALK_ROUTE, ROUTE_SOURCE).withFilter(lookIs(RouteLook.OFFERED_WALK))
            .withProperties(linePattern(OFFERED_WALK_DOT), lineWidth(WALK_DOT_DP))
    )
    // The next manoeuvre by bicycle or car: a white dot ringed in ink, as a stop on a ride is ringed in its line. It keeps its size
    // on the screen wherever it lies: on the tilted map the far end would shrink it to half.
    style.addSource(GeoJsonSource(NEXT_TURN, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    underNames(
        CircleLayer(NEXT_TURN, NEXT_TURN).withProperties(
            circleRadius(TURN_MARK_DP / 2 - TURN_RING_DP),
            circleColor(colors.surface.toArgb()),
            circleStrokeColor(colors.text.toArgb()),
            circleStrokeWidth(TURN_RING_DP),
            circlePitchScale(Property.CIRCLE_PITCH_SCALE_VIEWPORT),
            circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT)
        )
    )
}

/** The mark on the next manoeuvre: its whole width and its ring, in dp. */
internal const val TURN_MARK_DP = 14f
private const val TURN_RING_DP = 2f

/**
 * Added last, above the names: the pills on the route, the vehicle, room for start, destination and the own position, and the
 * names of the stops, each kept clear of the others. MapLibre places the symbols of the topmost layer first: the name of the stop
 * acted at next always stands, and the names of where the rides begin and end ([END]) come before the room around the dots, the
 * pills and the other names, which give way to them.
 */
internal fun addRouteMarks(style: Style, colors: Palette, stopText: Float) {
    addRouteRoom(style)
    style.addSource(GeoJsonSource(ROUTE_LABELS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val next = Expression.get("next")
    val end = Expression.get(END)
    // The trip's order: where two names would overlap, the earlier one stays.
    style.addLayer(stopNames(ROUTE_LABELS, colors, stopText).withFilter(Expression.all(Expression.not(next), Expression.not(end))))
    style.addSource(GeoJsonSource(ROUTE_PILLS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val boarding = Expression.get(BOARDING)
    style.addLayer(pills(ROUTE_PILLS).withFilter(Expression.not(boarding)))
    // The line to board next always shows, even where it touches a name of the base map.
    style.addLayer(pills(BOARDING_PILL).withFilter(boarding).withProperties(iconAllowOverlap(true)))
    style.addSource(GeoJsonSource(VEHICLE, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    style.addLayer(
        SymbolLayer(VEHICLE, VEHICLE).withProperties(
            iconImage(Expression.get("image")),
            iconRotate(Expression.toNumber(Expression.get(HEADING))),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            iconAllowOverlap(true),
            textAllowOverlap(true)
        )
    )
    // An empty symbol of the dot's size: a town's name, a pill or another stop's name moves beside the dot or yields.
    style.addLayer(SymbolLayer(ENDPOINTS_ROOM, "points").withProperties(iconImage(DOT_ROOM), iconAllowOverlap(true)))
    style.addLayer(SymbolLayer(RIDER_ROOM, "rider").withProperties(iconImage(DOT_ROOM), iconAllowOverlap(true)))
    // Above the dots' room: the name of the stop where a ride begins or ends stands beside its ring, which is often the start's
    // or the destination's dot, closer than that room reaches at small fonts; its side is already chosen clear of the map's edges.
    style.addLayer(stopNames(END_STOP_LABELS, colors, stopText).withFilter(Expression.all(Expression.not(next), end)))
    // Added last, the next stop's name wins every collision.
    style.addLayer(
        stopNames(NEXT_STOP_LABEL, colors, stopText).withFilter(next)
            .withProperties(textAllowOverlap(true), textVariableAnchorOffset(nextLabelAnchor))
    )
}

/**
 * A layer of the route's pills from [ROUTE_PILLS], each sitting on its own track; a name of the base map, with its own 2 dp,
 * keeps [PILL_PADDING] more from it.
 */
private fun pills(id: String): SymbolLayer = SymbolLayer(id, ROUTE_PILLS).withProperties(
    iconImage(Expression.get("image")),
    iconAllowOverlap(false),
    iconAnchor(Property.ICON_ANCHOR_CENTER),
    iconPadding(PILL_PADDING)
)

/** Room kept clear around a pill, in dp: with a base map name's own 2 dp, 8 dp between them. */
internal const val PILL_PADDING = 6f

/** A layer of the route's stop names from [ROUTE_LABELS]: the next stop's in bold and ink, the others quiet. */
private fun stopNames(id: String, colors: Palette, stopText: Float): SymbolLayer {
    val next = Expression.get("next")
    return SymbolLayer(id, ROUTE_LABELS).withProperties(
        textField(stopNameText()),
        textFont(
            Expression.switchCase(
                next,
                Expression.literal(arrayOf("Noto Sans Bold")),
                Expression.literal(arrayOf("Noto Sans Regular"))
            )
        ),
        textSize(stopText),
        textColor(Expression.switchCase(next, Expression.color(colors.text.toArgb()), Expression.color(colors.muted.toArgb()))),
        textHaloColor(colors.surface.toArgb()),
        textHaloWidth(LABEL_HALO),
        textVariableAnchorOffset(labelAnchors()),
        // Room around a stop's name, so a street name close to it gives way instead of touching it.
        textPadding(LABEL_PADDING),
        textJustify(Property.TEXT_JUSTIFY_AUTO),
        symbolSortKey(Expression.get(ORDER))
    )
}

/** The colour a stretch is drawn in; walks have none, they are dots. */
internal fun MapLeg.drawnColor(colors: Palette): Int? {
    val line = line?.background
    return when (look) {
        // An offer keeps its full colour: a lighter one fell below the 3:1 a graphic needs on the map; its dashes tell it apart.
        RouteLook.RIDE, RouteLook.SCHEMATIC, RouteLook.OFFERED -> line ?: colors.text.toArgb()
        RouteLook.RIDDEN, RouteLook.CANCELLED, RouteLook.DRIVEN -> colors.ridden.toArgb()
        RouteLook.BIKE, RouteLook.CAR -> colors.text.toArgb()
        RouteLook.WALK, RouteLook.WALKED, RouteLook.OFFERED_WALK -> null
    }
}

/** The way to an offered ride is mixed this share toward the halo it lies on, lighter than a walk of the trip. */
private const val OFFER_SHARE = .5f

/** An offered ride's dash and gap, in widths of its line: twice as long as wide, gaps one and a half. */
internal val OFFER_DASH = arrayOf(2f, 1.5f)

private const val LABEL_HALO = 1.5f

/** Room kept clear around a stop's name, in dp: with a base map name's own 2 dp, 8 dp between them. */
internal const val LABEL_PADDING = 6f

/** The stretches of the route as features: their look, their colour and the halo they lie on. */
internal fun routeFeatures(legs: List<MapLeg>, colors: Palette): FeatureCollection = FeatureCollection.fromFeatures(
    legs.filter { it.points.size >= 2 }.map { leg ->
        Feature.fromGeometry(LineString.fromLngLats(leg.points.map { Point.fromLngLat(it.longitude, it.latitude) })).also { feature ->
            feature.addStringProperty(LOOK, leg.look.name)
            leg.drawnColor(colors)?.let { feature.addStringProperty("color", it.cssHex()) }
            val edged = (leg.look == RouteLook.RIDE || leg.look == RouteLook.OFFERED) && leg.line?.edged(colors.dark) == true
            feature.addStringProperty("casing", (if (edged) colors.edge else colors.surface).toArgb().cssHex())
        }
    }.toTypedArray()
)

/** Sets the route and the mark on its next manoeuvre. The map sets its pills ([setPills]) and stop names where they fit. */
internal fun updateRoute(style: Style, route: MapRoute, colors: Palette) {
    style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(routeFeatures(route.legs, colors))
    style.getSourceAs<GeoJsonSource>(ROUTE_ROOM_POINTS)?.setGeoJson(routeRoomPoints(route.legs))
    val turn = route.turn?.let { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) }
    style.getSourceAs<GeoJsonSource>(NEXT_TURN)?.setGeoJson(FeatureCollection.fromFeatures(listOfNotNull(turn)))
}

/** Shows the vehicle, or none; its image in the line's colours is made once per line. */
internal fun updateVehicle(style: Style, vehicle: Vehicle?, colors: Palette, densityDpi: Int) {
    val features = listOfNotNull(vehicle).map { v ->
        val image = "vehicle-${v.line.background}-${v.line.content}-${colors.dark}"
        if (style.getImage(image) == null) {
            style.addImage(image, vehicleMark(densityDpi, v.line.background or OPAQUE, v.line.content or OPAQUE, colors.surface.toArgb()))
        }
        Feature.fromGeometry(Point.fromLngLat(v.at.longitude, v.at.latitude)).also {
            it.addStringProperty("image", image)
            it.addNumberProperty(HEADING, v.heading)
        }
    }
    style.getSourceAs<GeoJsonSource>(VEHICLE)?.setGeoJson(FeatureCollection.fromFeatures(features.toTypedArray()))
}

/** The cancelled pill stands on its thin line 1.15 times the usual size. */
private const val OPAQUE = 0xff000000.toInt()

/**
 * The one side the next stop's name takes: the first of its [SIDES]. Its layer sets the name even over others, and MapLibre
 * would then keep the side it used before or take the first of a list of sides it does not know, not the one chosen here.
 */
private val nextLabelAnchor: Expression
    get() {
        val offset = { side: LabelSide -> "[\"literal\", [\"${side.anchor}\", [${side.x * LABEL_OFFSET}, ${side.y * LABEL_OFFSET}]]]" }
        val cases = LabelSide.entries.joinToString(", ") { "\"${it.letter}\", ${offset(it)}" }
        return Expression.raw("""["match", ["get", "$FIRST_SIDE"], $cases, ${offset(sideOrder(false).first())}]""")
    }
