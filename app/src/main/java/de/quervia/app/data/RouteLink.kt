package de.quervia.app.data

import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.TravelMode
import java.net.URI
import java.net.URLDecoder
import kotlin.math.abs

/** A route sent from the website. Without a start the phone starts at its own position, once that is allowed. */
internal data class SharedRoute(val start: Endpoint?, val destination: Endpoint, val mode: TravelMode)

/**
 * Links `https://quervia.de/route#from=…&to=…&mode=…`, in the format of the website's web/src/share.ts. The route is in
 * the part after `#`, which no browser sends to a server. The website's "In der App öffnen" passes the same part as the
 * extra [EXTRA], because an intent link uses its own `#` part.
 */
internal object RouteLink {
    const val HOST = "quervia.de"
    const val PATH = "/route"
    const val EXTRA = "route"
    private const val MAX_NAME = 200
    private val COORDINATES = Regex("""^(-?\d{1,2}(?:\.\d{1,7})?),(-?\d{1,3}(?:\.\d{1,7})?)$""")

    /**
     * The route of an opened [link], or null when it is no route link or names no valid destination; a broken start only drops
     * the start.
     */
    fun parse(link: String?, extra: String? = null): SharedRoute? {
        link ?: return null
        val address = runCatching { URI(link.substringBefore('#')) }.getOrNull() ?: return null
        // Scheme and host in any case, as a scanned code may carry them; no port, user, query or other path.
        if (!address.scheme.equals("https", ignoreCase = true) ||
            !address.host.equals(HOST, ignoreCase = true) ||
            address.port != -1 ||
            address.rawUserInfo != null ||
            address.rawQuery != null ||
            address.rawPath != PATH
        ) {
            return null
        }
        val fragment = link.substringAfter('#', "").ifEmpty { extra.orEmpty() }
        val parts = parameters(fragment)
        val destination = point(parts, "to") ?: return null
        val mode = when (parts["mode"]) {
            "transit" -> TravelMode.TRANSIT
            "car" -> TravelMode.CAR
            "walk" -> TravelMode.WALK
            else -> TravelMode.BICYCLE
        }
        return SharedRoute(point(parts, "from"), destination, mode)
    }

    /** As the browser's URLSearchParams: `+` is a space, the first of a repeated name counts, an undecodable part is left out. */
    private fun parameters(fragment: String): Map<String, String> {
        val parts = LinkedHashMap<String, String>()
        for (part in fragment.removePrefix("#").split('&')) {
            if (part.isEmpty()) continue
            val name = decode(part.substringBefore('=')) ?: continue
            val value = decode(part.substringAfter('=', "")) ?: continue
            parts.putIfAbsent(name, value)
        }
        return parts
    }

    private fun decode(text: String) = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrNull()

    private fun point(parts: Map<String, String>, prefix: String): Endpoint? {
        val match = COORDINATES.matchEntire(parts[prefix] ?: return null) ?: return null
        val latitude = match.groupValues[1].toDouble()
        val longitude = match.groupValues[2].toDouble()
        if (abs(latitude) > MAX_LATITUDE || abs(longitude) > MAX_LONGITUDE) return null
        val name = parts["${prefix}Name"].orEmpty().trim().take(MAX_NAME).ifEmpty { null }
        return Endpoint(MapPoint(latitude, longitude), name, parts["${prefix}Station"] == "1")
    }
}
