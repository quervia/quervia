package de.quervia.app.map

import android.content.Context
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import de.quervia.app.R
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.RoutePill
import de.quervia.app.transit.LineState
import de.quervia.app.transit.pillLook
import de.quervia.app.ui.Palette
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** The pill of the ride boarded next, which stays on the map even where it would touch a name of the base map. */
internal fun MapRoute.boardingPills(): List<RoutePill> = if (labels.any { it.next }) pills.filter { it.nearBoarding } else emptyList()

/** Whether this pill is one of [pills] wherever it was placed: placing it on the screen moves it along its leg. */
internal fun RoutePill.isOneOf(pills: List<RoutePill>) = pills.any { it.copy(at = at) == this }

/** Sets the route's [pills], the [boarding] ones always shown; images of pills are made once per line and state. */
internal fun setPills(style: Style, pills: List<RoutePill>, boarding: List<RoutePill>, colors: Palette, context: Context) {
    val densityDpi = context.resources.displayMetrics.densityDpi
    val typeface by lazy { ResourcesCompat.getFont(context, R.font.barlow_semicondensed_bold) }
    style.getSourceAs<GeoJsonSource>(ROUTE_PILLS)?.setGeoJson(
        FeatureCollection.fromFeatures(
            pills.map { pill ->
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
                    it.addBooleanProperty(BOARDING, pill.isOneOf(boarding))
                }
            }.toTypedArray()
        )
    )
}

/** The size of a pill's image on the map, as [setPills] makes it, measured once per label and state. */
internal fun pillSizes(context: Context): (RoutePill) -> Size {
    val densityDpi = context.resources.displayMetrics.densityDpi
    val typeface by lazy { ResourcesCompat.getFont(context, R.font.barlow_semicondensed_bold) }
    val sizes = mutableMapOf<Pair<String, Boolean>, Size>()
    return { pill ->
        val cancelled = pill.state == LineState.CANCELLED
        sizes.getOrPut(pill.label to cancelled) {
            pillSize(densityDpi, pill.label, typeface, if (cancelled) CANCELLED_PILL_SCALE else 1f)
        }
    }
}

private const val CANCELLED_PILL_SCALE = 1.15f
