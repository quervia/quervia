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
internal const val BOARDING_PILL = "boarding-pill"
private const val BOARDING = "boarding"
internal const val NEXT_STOP_LABEL = "next-stop-label"
internal const val VEHICLE = "vehicle"

/** The source of the route's stretches, each with its [LOOK]. */
internal const val ROUTE_SOURCE = "route"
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
    style.addSource(GeoJsonSource(ROUTE_SOURCE, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val round = arrayOf(lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND))
    underNames(
        LineLayer(
            ROUTE_CASING,
            ROUTE_SOURCE
        ).withProperties(lineColor(Expression.toColor(Expression.get("casing"))), lineWidth(widthBy(CASING)), *round)
    )
    underNames(
        LineLayer(ROUTE_LINE, ROUTE_SOURCE).withFilter(Expression.has("color"))
            .withProperties(lineColor(Expression.toColor(Expression.get("color"))), lineWidth(widthBy(LINE)), *round)
    )
    underNames(
        LineLayer(CAR_CORE, ROUTE_SOURCE).withFilter(lookIs(RouteLook.CAR))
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
}

/**
 * Added last, above the names: the pills on the route, the vehicle and the names of its stops, each kept clear of the others. The
 * name of the stop acted at next is placed first and always: the pills, the vehicle and the other names give way to it.
 */
internal fun addRouteMarks(style: Style, colors: Palette, stopText: Float) {
    style.addSource(GeoJsonSource(ROUTE_LABELS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    // The trip's order: where two names would overlap, the earlier one stays.
    style.addLayer(stopNames(ROUTE_LABELS, colors, stopText).withFilter(Expression.not(Expression.get("next"))))
    style.addSource(GeoJsonSource(ROUTE_PILLS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val boarding = Expression.get(BOARDING)
    style.addLayer(pills(ROUTE_PILLS).withFilter(Expression.not(boarding)))
    // The line to board at the stop acted at next always shows: that stop's name takes a side clear of it.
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
    // MapLibre places the symbols of the topmost layer first: added last, the next stop's name wins every collision.
    style.addLayer(
        stopNames(NEXT_STOP_LABEL, colors, stopText).withFilter(Expression.get("next"))
            .withProperties(textAllowOverlap(true), textVariableAnchorOffset(nextLabelAnchor))
    )
}

/** A layer of the route's pills from [ROUTE_PILLS]: one at a stop hangs below the stop's ring and name, one on a track sits on it. */
private fun pills(id: String): SymbolLayer {
    val atStop = Expression.get("atStop")
    return SymbolLayer(id, ROUTE_PILLS).withProperties(
        iconImage(Expression.get("image")),
        iconAllowOverlap(false),
        iconAnchor(
            Expression.switchCase(atStop, Expression.literal(Property.ICON_ANCHOR_TOP), Expression.literal(Property.ICON_ANCHOR_CENTER))
        ),
        iconOffset(Expression.switchCase(atStop, Expression.literal(arrayOf(0f, PILL_BELOW)), Expression.literal(arrayOf(0f, 0f))))
    )
}

/** A layer of the route's stop names from [ROUTE_LABELS]: the next stop's in bold and ink, the others quiet. */
private fun stopNames(id: String, colors: Palette, stopText: Float): SymbolLayer {
    val next = Expression.get("next")
    return SymbolLayer(id, ROUTE_LABELS).withProperties(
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
        RouteLook.RIDE, RouteLook.SCHEMATIC -> line ?: colors.text.toArgb()
        RouteLook.RIDDEN, RouteLook.CANCELLED -> colors.ridden.toArgb()
        // Mixed about half-way toward the halo it lies on, so the offer is lighter than a taken ride and stays apart from the map.
        RouteLook.OFFERED -> mix(colors.surface, (line ?: 0).asColor(), OFFER_SHARE).toArgb()
        RouteLook.BIKE, RouteLook.CAR -> colors.text.toArgb()
        RouteLook.WALK, RouteLook.WALKED -> null
    }
}

private const val OFFER_SHARE = .5f

/** How far below its stop a pill hangs, in dp: clear of the ring and a line of its name. */
internal const val PILL_BELOW = 26f
private const val LABEL_HALO = 1.5f

/** Room kept clear around a stop's name, in dp. */
private const val LABEL_PADDING = 6f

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

/** Sets the route and its pills; images of pills are made once per line and state. The map sets the stop names where they fit. */
internal fun updateRoute(style: Style, route: MapRoute, colors: Palette, context: Context) {
    style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(routeFeatures(route.legs, colors))
    val densityDpi = context.resources.displayMetrics.densityDpi
    val typeface by lazy { ResourcesCompat.getFont(context, R.font.barlow_semicondensed_bold) }
    val boarding = route.boardingPills()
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
                    it.addBooleanProperty(BOARDING, pill in boarding)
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
