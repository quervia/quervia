package de.quervia.app.map

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import de.quervia.app.R
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.Vehicle
import de.quervia.app.transit.LineState
import de.quervia.app.transit.asColor
import de.quervia.app.transit.cssHex
import de.quervia.app.transit.mix
import de.quervia.app.transit.pillLook
import de.quervia.app.ui.Palette
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconOffset
import org.maplibre.android.style.layers.PropertyFactory.iconPitchAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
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
internal const val CAR_CORE = "car-core"
internal const val WALK_ROUTE = "walk-route"
internal const val WALKED_ROUTE = "walked-route"
internal const val ROUTE_PILLS = "route-pills"
internal const val ROUTE_LABELS = "route-labels"
internal const val VEHICLE = "vehicle"

private const val ROUTE = "route"
private const val WALK_DOT = "walk-dot"
private const val WALKED_DOT = "walked-dot"

/** The halo under each look, in dp; the line on it below. Rides on a 10 dp halo, a cancelled one thin on 7 dp, walks on 8 dp. */
private val CASING = mapOf(
    RouteLook.RIDE to 10f, RouteLook.RIDDEN to 10f, RouteLook.OFFERED to 10f, RouteLook.CANCELLED to 7f,
    RouteLook.SCHEMATIC to 7f, RouteLook.WALK to 8f, RouteLook.WALKED to 8f, RouteLook.BIKE to 10f, RouteLook.CAR to 12f
)
private val LINE = mapOf(
    RouteLook.RIDE to 6f,
    RouteLook.RIDDEN to 6f,
    RouteLook.OFFERED to 6f,
    RouteLook.CANCELLED to 3f,
    RouteLook.SCHEMATIC to 3f,
    RouteLook.BIKE to 6f,
    RouteLook.CAR to 8.5f
)

/** The car route's light core, which makes it the only hollow line. */
private const val CAR_CORE_DP = 3.5f

@Suppress("SpreadOperator") // Built once per style.
private fun widthBy(widths: Map<RouteLook, Float>): Expression = Expression.match(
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
    style.addSource(GeoJsonSource(ROUTE, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val round = arrayOf(lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND))
    underNames(
        LineLayer(
            ROUTE_CASING,
            ROUTE
        ).withProperties(lineColor(Expression.toColor(Expression.get("casing"))), lineWidth(widthBy(CASING)), *round)
    )
    underNames(
        LineLayer(ROUTE_LINE, ROUTE).withFilter(Expression.has("color"))
            .withProperties(lineColor(Expression.toColor(Expression.get("color"))), lineWidth(widthBy(LINE)), *round)
    )
    underNames(
        LineLayer(CAR_CORE, ROUTE).withFilter(lookIs(RouteLook.CAR))
            .withProperties(lineColor(Expression.toColor(Expression.get("casing"))), lineWidth(CAR_CORE_DP), *round)
    )
    underNames(
        LineLayer(WALK_ROUTE, ROUTE).withFilter(lookIs(RouteLook.WALK)).withProperties(linePattern(WALK_DOT), lineWidth(WALK_DOT_DP))
    )
    underNames(
        LineLayer(WALKED_ROUTE, ROUTE).withFilter(lookIs(RouteLook.WALKED)).withProperties(linePattern(WALKED_DOT), lineWidth(WALK_DOT_DP))
    )
}

/** Added last, above the names: the pills on the route and the names of its stops, each kept clear of the others. */
internal fun addRouteMarks(style: Style, colors: Palette, stopText: Float) {
    style.addSource(GeoJsonSource(ROUTE_LABELS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val next = Expression.get("next")
    style.addLayer(
        SymbolLayer(ROUTE_LABELS, ROUTE_LABELS).withProperties(
            textField(Expression.get("text")),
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
            textVariableAnchorOffset(leaningAnchors()),
            // Room around a stop's name, so a street name close to it gives way instead of touching it.
            textPadding(LABEL_PADDING),
            textJustify(Property.TEXT_JUSTIFY_AUTO),
            symbolSortKey(Expression.get(ORDER))
        )
    )
    style.addSource(GeoJsonSource(ROUTE_PILLS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    // A pill at a stop hangs below the stop's ring and name, as what to do there; one on a track sits on it.
    val atStop = Expression.get("atStop")
    style.addLayer(
        SymbolLayer(ROUTE_PILLS, ROUTE_PILLS).withProperties(
            iconImage(Expression.get("image")),
            iconAllowOverlap(false),
            iconAnchor(
                Expression.switchCase(atStop, Expression.literal(Property.ICON_ANCHOR_TOP), Expression.literal(Property.ICON_ANCHOR_CENTER))
            ),
            iconOffset(Expression.switchCase(atStop, Expression.literal(arrayOf(0f, PILL_BELOW)), Expression.literal(arrayOf(0f, 0f))))
        )
    )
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
}

/** The colour a stretch is drawn in; walks have none, they are dots. */
internal fun MapLeg.drawnColor(colors: Palette): Int? {
    val line = line?.background
    return when (look) {
        RouteLook.RIDE, RouteLook.SCHEMATIC -> line ?: colors.text.toArgb()
        RouteLook.RIDDEN, RouteLook.CANCELLED -> colors.ridden.toArgb()
        // Mixed about half-way toward the halo it lies on, so the offer is lighter than a taken ride and stays apart from the map.
        RouteLook.OFFERED -> mix(colors.surface, (line ?: 0).asColor(), OFFER_SHARE).toArgb()
        RouteLook.BIKE, RouteLook.CAR -> colors.text.toArgb()
        RouteLook.WALK, RouteLook.WALKED -> null
    }
}

private const val OFFER_SHARE = .5f

/** How far below its stop a pill hangs, in pixels of the image: clear of the ring and a line of its name. */
private const val PILL_BELOW = 26f
private const val LABEL_HALO = 1.5f

/** How far a stop's name stands from its ring, in ems. */
private const val LABEL_OFFSET = .9f

/** Room kept clear around a stop's name, in dp. */
private const val LABEL_PADDING = 6f

/** A stop name's place in the trip: where two would overlap, the earlier one stays. */
private const val ORDER = "order"

/** Whether a stop's name stands west of its ring, towards the middle of the route, which keeps it off the map's edges. */
private const val LEANS_WEST = "leansWest"

/**
 * The sides a stop's name tries, towards the middle of the route first, then away from it, then below and above its ring.
 * The names of MapLibre's anchors are the side of the text that touches the ring: "right" puts the name west of it.
 */
private fun leaningAnchors(): Expression {
    fun side(anchor: String, x: Float, y: Float) = "\"$anchor\", [$x, $y]"
    val west = side("right", -LABEL_OFFSET, 0f)
    val east = side("left", LABEL_OFFSET, 0f)
    val rest = side("top", 0f, LABEL_OFFSET) + ", " + side("bottom", 0f, -LABEL_OFFSET)
    return Expression.raw(
        """["case", ["get", "$LEANS_WEST"], ["literal", [$west, $east, $rest]], ["literal", [$east, $west, $rest]]]"""
    )
}

/** The longitude halfway between the route's westernmost and easternmost points. */
private fun MapRoute.middleLongitude(): Double {
    val points = legs.flatMap { it.points }.ifEmpty { labels.map { it.at } }
    return (points.minOf { it.longitude } + points.maxOf { it.longitude }) / 2
}

/** The stretches of the route as features: their look, their colour and the halo they lie on. */
internal fun routeFeatures(legs: List<MapLeg>, colors: Palette): FeatureCollection = FeatureCollection.fromFeatures(
    legs.filter { it.points.size >= 2 }.map { leg ->
        Feature.fromGeometry(LineString.fromLngLats(leg.points.map { Point.fromLngLat(it.longitude, it.latitude) })).also { feature ->
            feature.addStringProperty(LOOK, leg.look.name)
            leg.drawnColor(colors)?.let { feature.addStringProperty("color", it.cssHex()) }
            val edged = leg.look == RouteLook.RIDE && leg.line?.edged(colors.dark) == true
            feature.addStringProperty("casing", (if (edged) colors.edge else colors.surface).toArgb().cssHex())
        }
    }.toTypedArray()
)

/** Sets the route, its pills and its stop names; images of pills are made once per line and state. */
internal fun updateRoute(style: Style, route: MapRoute, colors: Palette, context: Context) {
    style.getSourceAs<GeoJsonSource>(ROUTE)?.setGeoJson(routeFeatures(route.legs, colors))
    val densityDpi = context.resources.displayMetrics.densityDpi
    val typeface by lazy { ResourcesCompat.getFont(context, R.font.barlow_semicondensed_bold) }
    style.getSourceAs<GeoJsonSource>(ROUTE_PILLS)?.setGeoJson(
        FeatureCollection.fromFeatures(
            route.pills.map { pill ->
                val image = "pill-${pill.label}-${pill.state}-${pill.line.background}-${colors.dark}"
                if (style.getImage(image) == null) {
                    val look = pillLook(pill.line, pill.state, colors)
                    val scale = if (pill.state == LineState.CANCELLED) CANCELLED_PILL_SCALE else 1f
                    style.addImage(image, pillMark(densityDpi, pill.label, look, PillInk(colors.surface.toArgb(), typeface), scale))
                }
                Feature.fromGeometry(Point.fromLngLat(pill.at.longitude, pill.at.latitude)).also {
                    it.addStringProperty("image", image)
                    it.addStringProperty("label", pill.label)
                    it.addStringProperty("state", pill.state.name)
                    it.addBooleanProperty("atStop", pill.atStop)
                }
            }.toTypedArray()
        )
    )
    style.getSourceAs<GeoJsonSource>(ROUTE_LABELS)?.setGeoJson(
        FeatureCollection.fromFeatures(
            route.labels.mapIndexed { i, label ->
                Feature.fromGeometry(Point.fromLngLat(label.at.longitude, label.at.latitude)).also {
                    it.addStringProperty("text", listOfNotNull(label.text, label.action).joinToString("\n"))
                    it.addBooleanProperty("next", label.next)
                    it.addNumberProperty(ORDER, i)
                    it.addBooleanProperty(LEANS_WEST, label.at.longitude > route.middleLongitude())
                }
            }.toTypedArray()
        )
    )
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
private const val CANCELLED_PILL_SCALE = 1.15f
private const val OPAQUE = 0xff000000.toInt()
