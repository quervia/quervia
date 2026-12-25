package de.quervia.app.map

import kotlin.math.abs
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap

/**
 * Moves the following camera to [wanted] within [millis], unless the map already shows it but for the straying of a position at
 * rest. Compared with what is shown and not with the last position, so small moves add up until the map follows.
 */
internal fun MapLibreMap.followTo(wanted: CameraPosition, millis: Int) {
    if (worthMoving(cameraPosition, wanted)) animateCamera(CameraUpdateFactory.newCameraPosition(wanted), millis)
}

/** Whether the following camera has to move from [shown] to [wanted]; every move draws the whole map for about a second. */
internal fun worthMoving(shown: CameraPosition, wanted: CameraPosition): Boolean {
    val from = shown.target?.toMapPoint()
    val to = wanted.target?.toMapPoint()
    val elsewhere = from == null || to == null || metersBetween(from, to) >= LEAST_MOVE_METERS
    return elsewhere ||
        degreesOffNorth(wanted.bearing - shown.bearing) >= LEAST_TURN_DEGREES ||
        abs(wanted.zoom - shown.zoom) >= LEAST_ZOOM_MOVE ||
        abs(wanted.tilt - shown.tilt) >= LEAST_TILT_DEGREES ||
        paddingDiffers(shown.padding, wanted.padding)
}

private fun paddingDiffers(shown: DoubleArray?, wanted: DoubleArray?): Boolean {
    fun side(padding: DoubleArray?, i: Int) = padding?.getOrNull(i) ?: 0.0
    return (0 until SIDES_OF_A_MAP).any { abs(side(shown, it) - side(wanted, it)) >= 1.0 }
}

/**
 * Phones standing within a trip, e.g. at a red light, mostly report the same place again and else stray by some decimetres a second:
 * with one metre the map rests in nine of ten seconds, and a walker (1.2 m/s) still moves it with every position.
 */
internal const val LEAST_MOVE_METERS = 1.0

/** Less turns nothing on the map by more than about half a finger's width, and the next metre brings it along. */
internal const val LEAST_TURN_DEGREES = 5.0

/** About one and a half per cent, a few dp at the edge of the map: a frame that holds rider and stop breathes that much at rest. */
internal const val LEAST_ZOOM_MOVE = .02

private const val LEAST_TILT_DEGREES = .5
private const val SIDES_OF_A_MAP = 4
