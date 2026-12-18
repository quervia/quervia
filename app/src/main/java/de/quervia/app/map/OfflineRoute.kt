package de.quervia.app.map

import android.content.Context
import android.util.Log
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MAX_LONGITUDE
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import java.time.Duration
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject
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
        val dLat = margin / METERS_PER_DEGREE_LATITUDE
        val dLon = margin / metersPerDegreeLongitude(lat.average())
        val south = (lat.min() - dLat).coerceAtLeast(-MERCATOR_MAX_LATITUDE)
        val north = (lat.max() + dLat).coerceAtMost(MERCATOR_MAX_LATITUDE)
        val west = (lon.min() - dLon).coerceAtLeast(-MAX_LONGITUDE)
        val east = (lon.max() + dLon).coerceAtMost(MAX_LONGITUDE)
        boxes += listOf(MapPoint(south, west), MapPoint(south, east), MapPoint(north, east), MapPoint(north, west), MapPoint(south, west))
    }
    for (point in points.drop(1)) {
        group += point
        val first = group.first()
        val spread =
            hypot(
                (point.latitude - first.latitude) * METERS_PER_DEGREE_LATITUDE,
                (point.longitude - first.longitude) * METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR * cos(Math.toRadians(first.latitude))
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
 * The one region that is kept for the route. MapLibre reports status on the main thread, possibly after a newer
 * region replaced this one; native calls on a region whose file source is going away throw an [Error] that would end
 * the process, so only the current region is touched, a stop happens once, and a failure is only logged.
 */
internal class CurrentRegion<R : Any>(
    private val deactivate: (R) -> Unit,
    private val delete: (R) -> Unit,
    private val log: (String) -> Unit
) {
    private var current: R? = null
    private var active = false
    private var generation = 0L

    /** Starts a new async creation request and returns its generation; any held region is discarded. */
    fun begin(): Long {
        val (next, old, wasActive) = synchronized(this) {
            generation++
            val previous = current
            val previousActive = active
            current = null
            active = false
            Triple(generation, previous, previousActive)
        }
        teardown(old, wasActive)
        return next
    }

    /**
     * Makes [region] the current one if [request] still matches the latest generation; otherwise stops and deletes
     * [region] immediately so a late callback after [discard] or a newer [begin] leaves no tiles behind.
     */
    fun set(region: R, request: Long = currentGeneration()): Boolean {
        val (accepted, old, wasActive) = synchronized(this) {
            if (request != generation) {
                Triple(false, null, false)
            } else {
                val previous = current
                val previousActive = active
                current = region
                active = true
                Triple(true, previous, previousActive)
            }
        }
        if (!accepted) {
            teardown(region, wasActive = true)
            return false
        }
        teardown(old, wasActive)
        return true
    }

    /** Stops the download of [region] unless it was replaced or already stopped. */
    fun stop(region: R) {
        val shouldStop = synchronized(this) {
            if (current !== region || !active) {
                false
            } else {
                active = false
                true
            }
        }
        if (shouldStop) quietly("angehalten") { deactivate(region) }
    }

    /** Invalidates any in-flight creation request and forgets the current region, stopping and deleting it. */
    fun discard() {
        val (old, wasActive) = synchronized(this) {
            generation++
            val previous = current
            val previousActive = active
            current = null
            active = false
            previous to previousActive
        }
        teardown(old, wasActive)
    }

    private fun currentGeneration(): Long = synchronized(this) { generation }

    private fun teardown(region: R?, wasActive: Boolean) {
        if (region == null) return
        if (wasActive) quietly("angehalten") { deactivate(region) }
        quietly("gelöscht") { delete(region) }
    }

    @Suppress("TooGenericExceptionCaught") // native MapLibre signals a torn-down file source with java.lang.Error
    private fun quietly(what: String, call: () -> Unit) {
        try {
            call()
        } catch (_: Throwable) {
            log("Offline-Karte nicht $what")
        }
    }
}

/** Web Mercator tiles end here. */
private const val MERCATOR_MAX_LATITUDE = 85.0

/**
 * Keeps the map along a started route on the device, so guidance goes on without network. The tiles come from the own
 * endpoint like any map tile; they are deleted when the navigation ends, so no trace of the route stays on the device.
 */
internal class OfflineRoute(context: Context) {
    private val context = context.applicationContext
    private val region = CurrentRegion<OfflineRegion>(
        deactivate = { it.setDownloadState(OfflineRegion.STATE_INACTIVE) },
        delete = { old ->
            old.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() {
                    Log.i(TAG, "Offline-Karte gelöscht")
                }
                override fun onError(error: String) = Unit
            })
        },
        log = { Log.i(TAG, it) }
    )

    fun prepare(route: BicycleRoute, styleJson: String, endpoint: String) {
        val request = region.begin()
        val manager = OfflineManager.getInstance(context)
        // The style is built in the app, not served; the download reads it from the map database instead of asking anyone.
        val styleUrl = "$endpoint/app-style.json"
        val year = Duration.ofDays(STYLE_KEEP_DAYS).toMillis()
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
                    if (!region.set(offlineRegion, request)) return
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            if (status.requiredResourceCount > MAX_RESOURCES) {
                                Log.i(TAG, "Strecke zu groß für die Offline-Karte: ${status.requiredResourceCount} Ressourcen")
                                region.stop(offlineRegion)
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
                                        status.completedResourceSize / BYTES_PER_MEGABYTE
                                    )
                                )
                                region.stop(offlineRegion)
                            }
                        }
                        override fun onError(error: OfflineRegionError) {
                            Log.i(TAG, "Offline-Karte unvollständig")
                        }
                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            region.stop(offlineRegion)
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }
                override fun onError(error: String) {
                    Log.i(TAG, "Offline-Karte nicht angelegt")
                }
            }
        )
    }

    /** Glyphs ship with the app and the download cannot read them, so the region asks only for the tiles. */
    private fun tilesOnly(styleJson: String): String = runCatching {
        val style = JSONObject(styleJson)
        style.remove("glyphs")
        val layers = style.optJSONArray("layers") ?: JSONArray()
        style.put(
            "layers",
            JSONArray(
                (0 until layers.length()).map {
                    layers.getJSONObject(it)
                }.filter { it.optString("type") != "symbol" }
            )
        )
        style.toString()
    }.getOrDefault(styleJson)

    fun clear() = region.discard()

    private companion object {
        const val TAG = "OfflineRoute"

        // The world tiles end at zoom 14; closer views are drawn from those tiles.
        const val MIN_ZOOM = 10.0
        const val MAX_ZOOM = 14.0
        const val MAX_RESOURCES = 3_000L
        const val STYLE_KEEP_DAYS = 365L
        const val BYTES_PER_MEGABYTE = 1_048_576.0
    }
}
