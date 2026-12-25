package de.quervia.app.map

import java.net.HttpURLConnection
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * What MapLibre loads through, for every map of the process and the offline route: its own default client, plus
 * [TileLifetime]. The first request builds it, off the main thread.
 */
internal fun mapRequests(endpoint: () -> String): Call.Factory {
    val client by lazy {
        OkHttpClient.Builder()
            // The one setting of MapLibre's default client (HttpRequestImpl); OkHttp alone would load 5 tiles at a time.
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = REQUESTS_PER_HOST })
            .addInterceptor(TileLifetime(endpoint))
            .build()
    }
    return Call.Factory { client.newCall(it) }
}

/**
 * Lets the map keep a tile of the own [endpoint] for a day when the server names no lifetime: MapLibre loads a tile without
 * one again each time it comes into view.
 */
internal class TileLifetime(private val endpoint: () -> String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val named = response.cacheControl.maxAgeSeconds >= 0 || response.header("Expires") != null
        if (response.code != HttpURLConnection.HTTP_OK || named || !isOwnTile(response.request.url)) return response
        return response.newBuilder().header("Cache-Control", KEPT_FOR_A_DAY).build()
    }

    private fun isOwnTile(url: HttpUrl): Boolean {
        val tiles = "${endpoint().trimEnd('/')}/tiles/".toHttpUrlOrNull()?.toString() ?: return false
        return url.toString().let { it.startsWith(tiles) && TILE.matches(it.removePrefix(tiles)) }
    }

    private companion object {
        val TILE = Regex("\\d+/\\d+/\\d+")

        // As backend/Caddyfile answers. No must-revalidate: MapLibre would not show an expired tile offline.
        const val KEPT_FOR_A_DAY = "private, max-age=86400"
    }
}

private const val REQUESTS_PER_HOST = 20
