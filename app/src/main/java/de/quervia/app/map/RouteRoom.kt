package de.quervia.app.map

import android.util.DisplayMetrics
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapLeg
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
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
    // A line's squares begin a step from its ends and leave gaps where it bends sharply: its ends and bends hold those.
    style.addLayer(room(ROUTE_ROOM_POINTS, ROUTE_ROOM_POINTS, Property.SYMBOL_PLACEMENT_POINT))
}

/** The room the base map's names keep from the drawn route, its halo included, in dp. */
internal const val ROUTE_ROOM_CLEAR_DP = 4f

private const val ROUTE_ROOM_IMAGE = "route-room"

/** The side of the empty image the room is scaled from, in dp. */
private const val ROUTE_ROOM_IMAGE_DP = 10f

/** How far apart the squares of room stand along the route, in dp: well under the narrowest square, a walk's 16 dp. */
private const val ROUTE_ROOM_STEP_DP = 6f

/**
 * The ends of the drawn stretches and the points where they bend by more than [ROUTE_ROOM_BEND_DEGREES], each with its stretch's
 * [LOOK], for the room around the route: along a straight run the line's own squares hold it.
 */
internal fun routeRoomPoints(legs: List<MapLeg>): FeatureCollection = FeatureCollection.fromFeatures(
    legs.filter { it.points.size >= 2 }.flatMap { leg ->
        val points = leg.points.distinct()
        points.filterIndexed { i, point ->
            i == 0 || i == points.lastIndex || bends(points[i - 1], point, points[i + 1])
        }.map { point ->
            Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).also { it.addStringProperty(LOOK, leg.look.name) }
        }
    }.toTypedArray()
)

/** Whether the way from [before] through [at] to [after] turns by more than [ROUTE_ROOM_BEND_DEGREES]. */
private fun bends(before: MapPoint, at: MapPoint, after: MapPoint): Boolean {
    val across = cos(Math.toRadians(at.latitude))
    fun heading(from: MapPoint, to: MapPoint) = atan2(to.latitude - from.latitude, (to.longitude - from.longitude) * across)
    val turn = Math.toDegrees(abs(heading(before, at) - heading(at, after)))
    return minOf(turn, FULL_TURN - turn) > ROUTE_ROOM_BEND_DEGREES
}

private const val FULL_TURN = 360.0

/** A route bending less than this, in degrees, at a point keeps within the room of the squares along it. */
private const val ROUTE_ROOM_BEND_DEGREES = 10.0
