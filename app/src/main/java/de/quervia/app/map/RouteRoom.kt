package de.quervia.app.map

import android.util.DisplayMetrics
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.RouteLook
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.symbolPlacement
import org.maplibre.android.style.layers.PropertyFactory.symbolSpacing
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** The layers of room along the route; tests read what they hold. */
internal const val ROUTE_ROOM = "route-room"
internal const val ROUTE_ROOM_POINTS = "route-room-points"

/** The width of the halo a stretch of [look] lies on, in dp. */
internal fun haloWidth(look: RouteLook): Float = CASING.getValue(look)

/**
 * Room along the drawn route that the base map's names and symbols keep off: empty squares as wide as each stretch's halo with
 * [ROUTE_ROOM_CLEAR_DP] to spare on both sides, close together along it and on each of its points ([routeRoomPoints]).
 * Placed after the route's own marks, which lie above, and before every name of the base map, which lies below: a name takes
 * another of its sides beside the route or is left out; the route's marks keep their places.
 */
@Suppress("SpreadOperator") // Once per style.
internal fun addRouteRoom(style: Style) {
    style.addImage(ROUTE_ROOM_IMAGE, dotRoom(DisplayMetrics.DENSITY_DEFAULT, ROUTE_ROOM_IMAGE_DP))
    style.addSource(GeoJsonSource(ROUTE_ROOM_POINTS, FeatureCollection.fromFeatures(emptyArray<Feature>())))
    val size = Expression.match(
        Expression.get(LOOK),
        Expression.literal(0f),
        *CASING.flatMap { (look, width) -> listOf(Expression.stop(look.name, (width + 2 * ROUTE_ROOM_CLEAR_DP) / ROUTE_ROOM_IMAGE_DP)) }
            .toTypedArray()
    )
    fun room(id: String, source: String, placement: String) = SymbolLayer(id, source).withProperties(
        iconImage(ROUTE_ROOM_IMAGE),
        iconSize(size),
        symbolPlacement(placement),
        symbolSpacing(ROUTE_ROOM_STEP_DP),
        iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
        iconAllowOverlap(true),
        iconIgnorePlacement(false)
    )
    style.addLayer(room(ROUTE_ROOM, ROUTE_SOURCE, Property.SYMBOL_PLACEMENT_LINE))
    // A line's squares begin a step from its ends and from each tile's edge: its points fill those gaps, and its bends.
    style.addLayer(room(ROUTE_ROOM_POINTS, ROUTE_ROOM_POINTS, Property.SYMBOL_PLACEMENT_POINT))
}

/** The room the base map's names keep from the drawn route, its halo included, in dp. */
internal const val ROUTE_ROOM_CLEAR_DP = 4f

private const val ROUTE_ROOM_IMAGE = "route-room"

/** The side of the empty image the room is scaled from, in dp. */
private const val ROUTE_ROOM_IMAGE_DP = 10f

/** How far apart the squares of room stand along the route, in dp: well under the narrowest square, a walk's 16 dp. */
private const val ROUTE_ROOM_STEP_DP = 6f

/** Every point of the drawn stretches, with its stretch's [LOOK], for the room around the route. */
internal fun routeRoomPoints(legs: List<MapLeg>): FeatureCollection = FeatureCollection.fromFeatures(
    legs.filter { it.points.size >= 2 }.flatMap { leg ->
        leg.points.distinct().map { point ->
            Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).also { it.addStringProperty(LOOK, leg.look.name) }
        }
    }.toTypedArray()
)
