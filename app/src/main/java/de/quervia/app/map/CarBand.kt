package de.quervia.app.map

import android.graphics.PointF
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.RouteLook
import kotlin.math.ceil
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.lineWidth

/**
 * How far the tilted map shrinks a width at [point], against the middle the camera looks at, where a width in dp is drawn as
 * given: 1 on the flat map, less towards the horizon. Measured on the screen across the view, which tilting does not foreshorten.
 */
internal fun shrinkAt(map: MapLibreMap, point: MapPoint): Float {
    val camera = map.cameraPosition
    val target = camera.target?.takeIf { camera.tilt != 0.0 } ?: return 1f
    val projection = map.projection
    fun across(at: PointF): Double = projection.fromScreenLocation(PointF(at.x - SPAN_PX, at.y))
        .distanceTo(projection.fromScreenLocation(PointF(at.x + SPAN_PX, at.y)))
    val there = across(projection.toScreenLocation(LatLng(point.latitude, point.longitude)))
    return if (there > 0.0) (across(projection.toScreenLocation(target)) / there).toFloat() else 1f
}

private const val SPAN_PX = 50f

/**
 * How much wider the car's band is drawn so that at the mark on the next manoeuvre, shrunk there to [shrink] of its width, it stays
 * [CAR_BAND_LEAST_DP] wide; in steps of [WIDEN_STEP], so that it does not breathe with every move of the camera. A manoeuvre the
 * user moved far out of view widens it at most [MOST_WIDENING] times.
 */
internal fun carWidening(shrink: Float): Float {
    val needed = CAR_BAND_LEAST_DP / (CAR_BAND_DP * shrink)
    // Counted in whole steps, so a need of exactly a step is not rounded up one more by the float's error.
    val steps = ceil(needed / WIDEN_STEP - STEP_SLACK)
    return if (needed <= 1f) 1f else minOf(steps * WIDEN_STEP, MOST_WIDENING)
}

/**
 * The car's band on the style shown: [follow] learns the next manoeuvre of each new route, [widen] draws the band as wide as the
 * camera needs there. A move of the camera reads only the turn kept here and sets the layers only where the width changes.
 */
internal class CarBand {
    private var turn: MapPoint? = null
    private var style: Style? = null
    private var widening = 1f

    /** The next manoeuvre of [route] where it is driven by car, else none. */
    fun follow(route: MapRoute) {
        turn = route.turn?.takeIf { route.legs.any { it.look == RouteLook.CAR } }
    }

    fun widen(style: Style, map: MapLibreMap) {
        val wanted = turn?.let { carWidening(shrinkAt(map, it)) } ?: 1f
        if (style === this.style && wanted == widening) return
        widenCarBand(style, wanted)
        this.style = style
        widening = wanted
    }
}

/**
 * Draws the car's band, ahead and behind, [widening] times its width, halo and core alike, so its edges stay ink and its middle
 * light; 1 draws it as planned.
 */
internal fun widenCarBand(style: Style, widening: Float) {
    fun widened(widths: Map<RouteLook, Float>) =
        widths + listOf(RouteLook.CAR, RouteLook.DRIVEN).associateWith { widths.getValue(it) * widening }
    style.getLayerAs<LineLayer>(ROUTE_CASING)?.setProperties(lineWidth(widthBy(widened(CASING))))
    style.getLayerAs<LineLayer>(ROUTE_LINE)?.setProperties(lineWidth(widthBy(widened(LINE))))
    style.getLayerAs<LineLayer>(CAR_CORE)?.setProperties(lineWidth(CAR_CORE_DP * widening))
}

/** The least width of the car's band at the next manoeuvre's mark, in dp. */
internal const val CAR_BAND_LEAST_DP = 6f

private const val WIDEN_STEP = .1f
private const val MOST_WIDENING = 2f
private const val STEP_SLACK = 1e-4f
