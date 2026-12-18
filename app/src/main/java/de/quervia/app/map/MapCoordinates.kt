package de.quervia.app.map

import de.quervia.app.data.FULL_CIRCLE_DEGREES
import de.quervia.app.data.MAX_LATITUDE
import de.quervia.app.data.MAX_LONGITUDE
import de.quervia.app.data.MapPoint
import kotlin.math.round
import org.maplibre.android.geometry.LatLng
import org.maplibre.geojson.Point

/** Wraps [longitude] into `[-180, 180]`, returning null if it is not finite. */
internal fun wrapLongitude(longitude: Double): Double? = when {
    !longitude.isFinite() -> null
    longitude in -MAX_LONGITUDE..MAX_LONGITUDE -> longitude
    else -> {
        val wrapped = ((longitude + MAX_LONGITUDE) % FULL_CIRCLE_DEGREES + FULL_CIRCLE_DEGREES) % FULL_CIRCLE_DEGREES - MAX_LONGITUDE
        if (wrapped == -MAX_LONGITUDE && longitude > 0.0) MAX_LONGITUDE else wrapped
    }
}

/**
 * Converts raw coordinates into a valid [MapPoint] by checking finiteness, clamping latitude to `[-90, 90]`,
 * and wrapping longitude to `[-180, 180]`.
 */
internal fun mapPointOf(latitude: Double, longitude: Double): MapPoint? = if (!latitude.isFinite()) {
    null
} else {
    wrapLongitude(longitude)?.let { MapPoint(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE), it) }
}

/** Converts a MapLibre [LatLng] into a valid [MapPoint], wrapping world-map longitudes across `±180°`. */
internal fun LatLng.toMapPoint(): MapPoint? = mapPointOf(latitude, longitude)

/** Converts a GeoJSON [Point] into a valid [MapPoint], clamping latitude and wrapping longitude. */
internal fun Point.toMapPoint(): MapPoint? = mapPointOf(latitude(), longitude())

internal fun MapPoint.latLng(): LatLng = LatLng(latitude, longitude)

// The same point in the world copy nearest the reference, so a shape stays continuous across the date line.
internal fun longitudeNear(longitude: Double, reference: Double) =
    longitude + FULL_CIRCLE_DEGREES * round((reference - longitude) / FULL_CIRCLE_DEGREES)

internal fun framePoints(route: List<MapPoint>, reach: List<LatLng>): List<LatLng> {
    val origin = reach.firstOrNull()?.longitude ?: route.firstOrNull()?.longitude ?: return emptyList()
    return route.map { LatLng(it.latitude, longitudeNear(it.longitude, origin)) } + reach
}
