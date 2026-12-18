package de.quervia.app.data

import android.content.Context
import androidx.core.content.edit
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.label
import de.quervia.app.transit.label
import org.json.JSONArray
import org.json.JSONObject

internal const val MAX_RECENTS = 10
internal const val MAX_FAVORITES = 50

/** Favourites and recently chosen destinations; both exist only on this device, newest first. */
internal data class SavedDestinations(val favorites: List<Endpoint> = emptyList(), val recents: List<Endpoint> = emptyList()) {
    fun isFavorite(endpoint: Endpoint) = favorites.any { it.point == endpoint.point }

    fun withFavorite(endpoint: Endpoint) = copy(
        favorites = (
            listOf(endpoint) + favorites.filterNot {
                it.point == endpoint.point
            }
            ).take(MAX_FAVORITES)
    )

    fun withoutFavorite(endpoint: Endpoint) = copy(favorites = favorites.filterNot { it.point == endpoint.point })

    /** [endpoint] back in its place [index] among the favourites, as before it was removed. */
    fun withFavoriteAt(endpoint: Endpoint, index: Int): SavedDestinations {
        val others = favorites.filterNot { it.point == endpoint.point }
        val place = index.coerceIn(0, others.size)
        return copy(favorites = (others.take(place) + endpoint + others.drop(place)).take(MAX_FAVORITES))
    }

    fun withRecent(endpoint: Endpoint) =
        copy(recents = (listOf(endpoint) + recents.filterNot { it.point == endpoint.point }).take(MAX_RECENTS))

    fun withoutRecents() = copy(recents = emptyList())
}

internal interface DestinationStore {
    fun load(): SavedDestinations
    fun save(saved: SavedDestinations)
}

internal class MemoryDestinationStore(private var saved: SavedDestinations = SavedDestinations()) : DestinationStore {
    override fun load() = saved
    override fun save(saved: SavedDestinations) {
        this.saved = saved
    }
}

/**
 * App-private preferences file. The manifest disables backup and device transfer for all app data, so these places
 * never leave the device and are removed with the app.
 */
internal class PreferencesDestinationStore(context: Context) : DestinationStore {
    private val preferences = context.getSharedPreferences("destinations", Context.MODE_PRIVATE)

    override fun load() = SavedDestinations(read("favorites"), read("recents"))

    override fun save(saved: SavedDestinations) = preferences.edit {
        putString("favorites", write(saved.favorites))
        putString("recents", write(saved.recents))
    }

    private fun read(key: String): List<Endpoint> {
        val array = runCatching { JSONArray(preferences.getString(key, null) ?: return emptyList()) }.getOrElse { return emptyList() }
        return (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                Endpoint(
                    MapPoint(item.getDouble("lat"), item.getDouble("lon")),
                    if (item.isNull("label")) null else item.getString("label"),
                    item.optBoolean("station", false),
                    item.optString("hours").takeIf { it.isNotBlank() },
                    detail = item.optString("detail").takeIf { it.isNotBlank() }
                )
            }.getOrNull()
        }
    }

    private fun write(endpoints: List<Endpoint>) = JSONArray(
        endpoints.map {
            JSONObject().put("lat", it.point.latitude).put("lon", it.point.longitude).put("label", it.label ?: JSONObject.NULL)
                .apply {
                    if (it.station) put("station", true)
                    it.hours?.let { hours -> put("hours", hours) }
                    it.detail?.let { detail -> put("detail", detail) }
                }
        }
    ).toString()
}
