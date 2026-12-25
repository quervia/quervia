package de.quervia.app.map

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The headers MapLibre is handed, through the client the app gives it and a real HTTP server. */
class TileLifetimeTest {
    @get:Rule val server = MockWebServer()

    @get:Rule val other = MockWebServer()

    private var endpoint = ""
    private val requests = mapRequests { endpoint }

    private fun MockWebServer.base(path: String = "") = url(path).toString().trimEnd('/')

    private fun load(url: HttpUrl): Response = requests.newCall(Request.Builder().url(url).build()).execute().also { it.close() }

    private fun answer(vararg headers: Pair<String, String>, code: Int = 200, path: String = TILE): Response {
        endpoint = server.base()
        server.enqueue(MockResponse().setResponseCode(code).apply { headers.forEach { (name, value) -> addHeader(name, value) } })
        return load(server.url(path))
    }

    @Test fun aTileWithoutALifetimeIsKeptForADayAndStillShownOfflineAfterwards() {
        // Exactly this value: must-revalidate would keep MapLibre from showing the expired tile offline.
        val day = listOf("private, max-age=86400")
        assertEquals(day, answer().headers("Cache-Control"))
        assertEquals(day, answer("Cache-Control" to "no-store").headers("Cache-Control"))
        assertEquals(day, answer("Cache-Control" to "no-store, must-revalidate").headers("Cache-Control"))
        assertEquals(day, answer("Cache-Control" to "no-cache", "Cache-Control" to "no-store").headers("Cache-Control"))
    }

    @Test fun aLifetimeTheServerNamesStays() {
        for (named in listOf("public, max-age=60", "max-age=0, must-revalidate", "no-store, max-age=0", "private, max-age=604800")) {
            assertEquals(listOf(named), answer("Cache-Control" to named).headers("Cache-Control"))
        }
        val expires = "Fri, 25 Dec 2026 12:00:00 GMT"
        val answer = answer("Expires" to expires)
        assertEquals(expires, answer.header("Expires"))
        assertNull(answer.header("Cache-Control"))
    }

    @Test fun onlySuccessfulTilesAreKept() {
        for (code in listOf(204, 206, 304, 400, 404, 429, 500, 502, 503)) {
            assertEquals("$code", listOf("no-store"), answer("Cache-Control" to "no-store", code = code).headers("Cache-Control"))
            assertNull("$code", answer(code = code).header("Cache-Control"))
        }
    }

    @Test fun otherAnswersOfTheEndpointAreLeftAlone() {
        val paths = listOf("/", "/status", "/tiles/", "/tiles/style.json", "/tiles/14/8512", "/fonts/14/8512/5490", "/x/tiles/14/8512/5490")
        for (path in paths) assertNull(path, answer(path = path).header("Cache-Control"))
    }

    @Test fun tilesOfOtherHostsAreLeftAlone() {
        endpoint = server.base()
        other.enqueue(MockResponse())
        assertNull(load(other.url(TILE)).header("Cache-Control"))
        // Also when the own endpoint sends the map there.
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url(TILE)))
        other.enqueue(MockResponse())
        assertNull(load(server.url(TILE)).header("Cache-Control"))
    }

    @Test fun theRuleFollowsTheConfiguredEndpointAndItsPath() {
        val kept = "private, max-age=86400"
        repeat(5) { server.enqueue(MockResponse()) }
        repeat(2) { other.enqueue(MockResponse()) }
        endpoint = server.base()
        assertEquals(kept, load(server.url(TILE)).header("Cache-Control"))
        endpoint = other.base()
        assertEquals(kept, load(other.url(TILE)).header("Cache-Control"))
        assertNull(load(server.url(TILE)).header("Cache-Control"))
        endpoint = server.base("/maps/quervia")
        assertEquals(kept, load(server.url("/maps/quervia$TILE")).header("Cache-Control"))
        assertNull(load(server.url(TILE)).header("Cache-Control"))
        endpoint = server.base("/maps/quervia") + "/"
        assertEquals(kept, load(server.url("/maps/quervia$TILE")).header("Cache-Control"))
    }

    /** MapLibre's default client is this one with 20 requests per host; anything else would load the map differently. */
    @Test fun theClientOtherwiseWorksAsMapLibresOwn() {
        val client = (requests.newCall(Request.Builder().url(server.url(TILE)).build()) as okhttp3.internal.connection.RealCall).client
        val plain = OkHttpClient()
        assertEquals(20, client.dispatcher.maxRequestsPerHost)
        assertEquals(plain.dispatcher.maxRequests, client.dispatcher.maxRequests)
        assertEquals(
            listOf(plain.connectTimeoutMillis, plain.readTimeoutMillis, plain.writeTimeoutMillis, plain.callTimeoutMillis),
            listOf(client.connectTimeoutMillis, client.readTimeoutMillis, client.writeTimeoutMillis, client.callTimeoutMillis)
        )
    }

    private companion object {
        const val TILE = "/tiles/14/8512/5490"
    }
}
