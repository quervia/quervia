package de.quervia.app.map

import de.quervia.app.planner.MapRoute
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** How far a stop's name stands from its ring, in ems. */
internal const val LABEL_OFFSET = .9f

/** A stop name's place in the trip. */
internal const val ORDER = "order"

/** Whether a stop's name stands west of its ring on the screen, towards the middle, which keeps it off the map's edges. */
private const val LEANS_WEST = "leansWest"

/**
 * The sides a stop's name tries, towards the middle of the route first, then away from it, then below and above its ring.
 * The names of MapLibre's anchors are the side of the text that touches the ring: "right" puts the name west of it.
 */
internal fun leaningAnchors(): Expression {
    fun side(anchor: String, x: Float, y: Float) = "\"$anchor\", [$x, $y]"
    val west = side("right", -LABEL_OFFSET, 0f)
    val east = side("left", LABEL_OFFSET, 0f)
    val rest = side("top", 0f, LABEL_OFFSET) + ", " + side("bottom", 0f, -LABEL_OFFSET)
    return Expression.raw(
        """["case", ["get", "$LEANS_WEST"], ["literal", [$west, $east, $rest]], ["literal", [$east, $west, $rest]]]"""
    )
}

/**
 * For each of the route's names, by their order, whether it stands east of the middle between the route's westernmost and
 * easternmost points, so it leans west towards that middle; a route with nothing drawn yet has no names to lean.
 */
internal fun MapRoute.leaningWest(): List<Boolean> {
    val points = legs.flatMap { it.points }.ifEmpty { labels.map { it.at } }
    val west = points.minOfOrNull { it.longitude } ?: return emptyList()
    val middle = (west + points.maxOf { it.longitude }) / 2
    return labels.map { it.at.longitude > middle }
}

/**
 * Sets the stop names of [route]; a name stands west of its ring first where [leansWest] says so for it, by the names' order.
 * MapLibre turns a name to another side only where it would cover another, never where it would run off the map, so the side
 * towards the middle comes first.
 */
internal fun setLabels(style: Style, route: MapRoute, leansWest: List<Boolean>) {
    style.getSourceAs<GeoJsonSource>(ROUTE_LABELS)?.setGeoJson(
        FeatureCollection.fromFeatures(
            route.labels.mapIndexed { i, label ->
                Feature.fromGeometry(Point.fromLngLat(label.at.longitude, label.at.latitude)).also {
                    it.addStringProperty("text", listOfNotNull(label.text, label.action).joinToString("\n"))
                    it.addBooleanProperty("next", label.next)
                    it.addNumberProperty(ORDER, i)
                    it.addBooleanProperty(LEANS_WEST, leansWest.getOrElse(i) { false })
                }
            }.toTypedArray()
        )
    )
}
