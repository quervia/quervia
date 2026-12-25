package de.quervia.app.planner

import de.quervia.app.data.MAX_LATITUDE
import de.quervia.app.data.MAX_LONGITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.TravelMode
import java.net.URLDecoder

/**
 * What another app, or the driver's voice through the Assistant, asks Quervia to navigate to: a point, or a place to search
 * for. [Search.near] is the position the request names; the car ranks results near it, the phone as it ranks typed searches.
 */
internal sealed interface NavigationRequest {
    /** How to get there, where the request says so in a way Quervia has; null leaves the choice as it is. */
    val mode: TravelMode?

    data class Point(val endpoint: Endpoint, override val mode: TravelMode? = null) : NavigationRequest
    data class Search(val query: String, val near: MapPoint? = null, override val mode: TravelMode? = null) : NavigationRequest
}

/**
 * The actions of navigation requests: Android Auto's, and the one the Assistant sends on other devices
 * (developer.android.com/develop/devices/assistant/intents-assistant-nav-app; not an `Intent` constant).
 */
internal const val CAR_NAVIGATE = "androidx.car.app.action.NAVIGATE"
internal const val PHONE_NAVIGATE = "android.intent.action.NAVIGATE"

/** Google's URI scheme for a navigation request, which Android Auto and other apps send with any of the actions or with VIEW. */
internal const val GOOGLE_NAVIGATION = "google.navigation"

/**
 * Reads a navigation request (Android's geo URI, as the Assistant sends it): `geo:lat,lon`, `geo:0,0?q=lat,lon(Name)`,
 * `geo:0,0?q=Adresse` or `geo:lat,lon?q=Adresse`, the last searched near lat,lon (in the car); `address=` stands for `q=`.
 * Google's `google.navigation:q=…` reads like a geo URI without a position. `mode=` names the way there, see [MODES]. Further
 * parameters (`intent`, `avoid`, `entry`) change nothing. Anything else is not a destination.
 */
internal fun navigationRequest(uri: String?): NavigationRequest? {
    val body = when (uri?.substringBefore(':')?.lowercase()) {
        "geo" -> uri.substringAfter(':')
        GOOGLE_NAVIGATION -> "?" + uri.substringAfter(':').removePrefix("?")
        else -> return null
    }
    val position = point(body.substringBefore('?').substringBefore(';'))?.takeIf { it != MapPoint(0.0, 0.0) }
    val parameters = body.substringAfter('?', "").split('&')
    val query = parameters.firstOrNull { it.startsWith("q=") || it.startsWith("address=") }?.substringAfter('=')
        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }?.trim()?.takeIf { it.isNotEmpty() }
    val mode = MODES[parameters.firstOrNull { it.startsWith("mode=") }?.substringAfter('=')?.lowercase()]
    return when (query) {
        null -> position?.let { NavigationRequest.Point(Endpoint(it), mode) }
        else -> point(query.substringBefore('(').trim())?.let { NavigationRequest.Point(Endpoint(it, label(query)), mode) }
            ?: NavigationRequest.Search(query, position, mode)
    }
}

/**
 * Google's letters for the ways Quervia has. `google.navigation` knows d, b, w and l (developer.android.com/guide/components/
 * google-maps-intents), the Assistant's geo URI also r and x (…/assistant/intents-assistant-nav-app). Two-wheeler (l, a
 * motorcycle) and taxi (x) are none of them and count like a request without a mode.
 */
private val MODES =
    mapOf("w" to TravelMode.WALK, "b" to TravelMode.BICYCLE, "d" to TravelMode.CAR, "r" to TravelMode.TRANSIT)

/** The name in `lat,lon(Name)`. */
private fun label(query: String): String? = LABEL.find(query)?.groupValues?.get(1)?.trim()?.ifEmpty { null }

private val LABEL = Regex("""\((.*)\)\s*$""")

private fun point(text: String): MapPoint? {
    val parts = text.split(',').map { it.trim().toDoubleOrNull() }
    if (parts.size != 2) return null
    val lat = parts[0]?.takeIf { it in -MAX_LATITUDE..MAX_LATITUDE }
    val lon = parts[1]?.takeIf { it in -MAX_LONGITUDE..MAX_LONGITUDE }
    return if (lat != null && lon != null) MapPoint(lat, lon) else null
}
