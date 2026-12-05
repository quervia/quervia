package de.quervia.app.map

import android.content.Context
import android.util.Log
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import org.maplibre.android.offline.OfflineGeometryRegionDefinition
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Point

/**
 * Boxes that together cover the route with [margin] metres on every side; neighbouring points are merged until a box
 * spans about [stretch] metres, so a long route stays a few dozen boxes.
 */
internal fun corridor(points: List<MapPoint>, margin: Double = 250.0, stretch: Double = 400.0): List<List<MapPoint>> {
    if (points.isEmpty()) return emptyList()
    val boxes = mutableListOf<List<MapPoint>>()
    var group = mutableListOf(points.first())
    fun close() {
        val lat = group.map { it.latitude }
        val lon = group.map { it.longitude }
        val dLat = margin / 110_574.0
        val dLon = margin / (111_320.0 * cos(Math.toRadians(lat.average())))
        val south = (lat.min() - dLat).coerceAtLeast(-85.0)
        val north = (lat.max() + dLat).coerceAtMost(85.0)
        val west = (lon.min() - dLon).coerceAtLeast(-180.0)
        val east = (lon.max() + dLon).coerceAtMost(180.0)
        boxes += listOf(MapPoint(south, west), MapPoint(south, east), MapPoint(north, east), MapPoint(north, west), MapPoint(south, west))
    }
    for (point in points.drop(1)) {
        group += point
        val first = group.first()
        val spread =
            hypot(
                (point.latitude - first.latitude) * 110_574.0,
                (point.longitude - first.longitude) * 111_320.0 * cos(Math.toRadians(first.latitude))
            )
        if (spread >= stretch) {
            close()
            group = mutableListOf(point)
        }
    }
    if (group.size > 1 || boxes.isEmpty()) close()
    return boxes
}

/**
 * Keeps the map along a started route on the device, so guidance goes on without network. The tiles come from the own
 * endpoint like any map tile; they are deleted when the navigation ends, so no trace of the route stays on the device.
 */
internal class OfflineRoute(context: Context) {
    private val context = context.applicationContext
    private var region: OfflineRegion? = null

    fun prepare(route: BicycleRoute, styleJson: String, endpoint: String) {
        clear()
        val manager = OfflineManager.getInstance(context)
        // The style is built in the app, not served; the download reads it from the map database instead of asking anyone.
        val styleUrl = "$endpoint/app-style.json"
        val year = 365L * 24 * 3600 * 1000
        manager.putResourceWithUrl(
            styleUrl,
            tilesOnly(styleJson).toByteArray(),
            System.currentTimeMillis(),
            System.currentTimeMillis() + year,
            "",
            false
        )
        val boxes = corridor(route.points).map { box -> listOf(box.map { Point.fromLngLat(it.longitude, it.latitude) }) }
        if (boxes.isEmpty()) return
        val definition = OfflineGeometryRegionDefinition(
            styleUrl,
            MultiPolygon.fromLngLats(boxes),
            MIN_ZOOM,
            MAX_ZOOM,
            context.resources.displayMetrics.density,
            false
        )
        manager.createOfflineRegion(
            definition,
            ByteArray(0),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    region = offlineRegion
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            if (status.requiredResourceCount > MAX_RESOURCES) {
                                Log.i(TAG, "Strecke zu groß für die Offline-Karte: ${status.requiredResourceCount} Ressourcen")
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                return
                            }
                            if (status.isComplete) {
                                Log.i(
                                    TAG,
                                    String.format(
                                        Locale.ROOT,
                                        "Offline-Karte bereit: %d Ressourcen, %d Kacheln, %.1f MB",
                                        status.completedResourceCount,
                                        status.completedTileCount,
                                        status.completedResourceSize / 1_048_576.0
                                    )
                                )
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            }
                        }
                        override fun onError(error: OfflineRegionError) {
                            Log.i(TAG, "Offline-Karte unvollständig: ${error.reason}")
                        }
                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }
                override fun onError(error: String) {
                    Log.i(TAG, "Offline-Karte nicht angelegt: $error")
                }
            }
        )
    }

    /** Glyphs ship with the app and the download cannot read them, so the region asks only for the tiles. */
    private fun tilesOnly(styleJson: String): String = runCatching {
        val style = org.json.JSONObject(styleJson)
        style.remove("glyphs")
        val layers = style.optJSONArray("layers") ?: org.json.JSONArray()
        style.put(
            "layers",
            org.json.JSONArray(
                (0 until layers.length()).map {
                    layers.getJSONObject(it)
                }.filter { it.optString("type") != "symbol" }
            )
        )
        style.toString()
    }.getOrDefault(styleJson)

    fun clear() {
        val old = region ?: return
        region = null
        old.setDownloadState(OfflineRegion.STATE_INACTIVE)
        old.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() {
                Log.i(TAG, "Offline-Karte gelöscht")
            }
            override fun onError(error: String) = Unit
        })
    }

    private companion object {
        const val TAG = "OfflineRoute"

        // The world tiles end at zoom 14; closer views are drawn from those tiles.
        const val MIN_ZOOM = 10.0
        const val MAX_ZOOM = 14.0
        const val MAX_RESOURCES = 3_000L
    }
}
