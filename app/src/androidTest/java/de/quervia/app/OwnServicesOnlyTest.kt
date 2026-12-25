package de.quervia.app

import android.content.Context
import android.graphics.RectF
import android.net.ConnectivityManager
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.tile.TileOperation

/**
 * Wi-Fi and mobile data are switched off; only the own gateway stays reachable through adb reverse on 127.0.0.1.
 * Labelled map, search and bicycle route must still work, and every map request must go to that endpoint. How often the
 * map asks for a tile is checked against a server inside the test instead.
 */
@RunWith(AndroidJUnit4::class)
class OwnServicesOnlyTest {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

    /** Without this, tiles cached by an earlier run would be drawn without any request. */
    private fun clearMapCache() {
        val done = CountDownLatch(1)
        val error = AtomicReference<String>()
        instrumentation.runOnMainSync {
            OfflineManager.getInstance(application).resetDatabase(object : OfflineManager.FileSourceCallback {
                override fun onSuccess() = done.countDown()
                override fun onError(message: String) {
                    error.set(message)
                    done.countDown()
                }
            })
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertNull(error.get())
    }

    // The own endpoint answers over the network, which can take longer than the fixed answers elsewhere.
    private fun choose(field: String, query: String) = compose.searchAndPick(field, query, timeoutMillis = 20_000)

    @Test fun labelledMapSearchAndRouteUseOnlyTheOwnEndpoint() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        // With the network switched off only a stack reached through adb reverse is still there.
        assumeTrue(BuildConfig.DEFAULT_ENDPOINT == "http://127.0.0.1:18750")
        val hosts = Collections.synchronizedSet(mutableSetOf<String>())
        HttpRequestUtil.setOkHttpClient(
            OkHttpClient.Builder().addInterceptor { chain ->
                chain.request().url.let { hosts += "${it.host}:${it.port}" }
                chain.proceed(chain.request())
            }.build()
        )
        // MapLibre holds back every request while Android reports no network, even to the loopback endpoint. Set
        // before switching off, so a connectivity broadcast cannot put an already running MapLibre offline first.
        instrumentation.runOnMainSync {
            MapLibre.getInstance(application)
            MapLibre.setConnected(true)
        }
        shell("svc wifi disable")
        shell("svc data disable")
        val connectivity = application.getSystemService(ConnectivityManager::class.java)
        val scenario = try {
            val offlineBy = System.currentTimeMillis() + 15_000
            while (connectivity.activeNetwork != null && System.currentTimeMillis() < offlineBy) Thread.sleep(200)
            // A MapLibre left running by an earlier test in this process may have taken the switch-off broadcast after the override.
            // Toggling makes MapLibre see a change and release requests it is still holding back.
            instrumentation.runOnMainSync {
                MapLibre.setConnected(false)
                MapLibre.setConnected(true)
            }
            clearMapCache()
            ActivityScenario.launch(MainActivity::class.java)
        } catch (error: Throwable) {
            restore()
            throw error
        }
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            assertNull(connectivity.activeNetwork)
            val map = AtomicReference<MapLibreMap>()
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
            compose.waitUntil(5_000) { map.get() != null }
            // An area no other test looks at: earlier map instances in this process cannot have served it.
            instrumentation.runOnMainSync { map.get().moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(51.027, 7.564), 12.5)) }
            compose.waitUntil(20_000) {
                val labelled = AtomicBoolean(false)
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    labelled.set(
                        map.get().queryRenderedFeatures(
                            RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()),
                            "place-labels"
                        ).isNotEmpty()
                    )
                }
                // Labels alone could come from tiles an earlier map in this process still holds in memory.
                labelled.get() && hosts.isNotEmpty()
            }
            choose("destinationField", "Siegburg Bahnhof")
            choose("startField", "Bonn Hauptbahnhof")
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(setOf("127.0.0.1:18750"), hosts.toSet())
        } finally {
            scenario.close()
            restore()
        }
    }

    @Test fun syntheticSearchTextLeavesNoTraceInTheSystemLogOrAppFiles() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val marker = "omsynth" + java.util.UUID.randomUUID().toString().take(8)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("destinationField").performTextInput("Synthetisch $marker")
            compose.sendSearch("destinationField")
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("searchEmpty").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            scenario.close()
        }
        assertFalse("system log", String(shell("logcat -d")).contains(marker))
        val kept = File(application.applicationInfo.dataDir).walkTopDown().filter { it.isFile }
            .filter { String(it.readBytes(), Charsets.ISO_8859_1).contains(marker) }.toList()
        assertEquals(emptyList<File>(), kept)
    }

    /**
     * A tile server that names no lifetime (Cache-Control: no-store), as one with an older proxy file. MapLibre takes a tile up
     * again each time it comes back into view: a loaded one must not be asked for again, a refused one must.
     */
    @OnlyIn("hoch")
    @Test
    fun aTileServerThatNamesNoLifetimeIsAskedOncePerTileAndAgainOnlyAfterARefusal() {
        clearMapCache()
        val cathedral = LatLng(50.9413, 6.9583)
        val universityOfBonn = LatLng(50.7338, 7.1022)
        val refusals = listOf(503, 502, 429)
        val refusedPlace = LatLng(50.7747, 6.0839) // Aachen Cathedral
        val refused = tileAddress(refusedPlace)
        val settings = application.getSharedPreferences("configuration", Context.MODE_PRIVATE)
        val endpoint = settings.getString("endpoint", null)
        TileServer { address, earlier -> refusals.getOrNull(earlier).takeIf { address == refused } ?: 200 }.use { server ->
            settings.edit(commit = true) { putString("endpoint", server.endpoint) }
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
                val map = AtomicReference<MapLibreMap>()
                scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
                compose.waitUntil(5_000) { map.get() != null }
                lookAt(scenario, map.get(), cathedral)
                // The first move can cancel tiles of the opening view, which are then rightly asked for again.
                val opening = server.answers().keys
                repeat(2) {
                    lookAt(scenario, map.get(), universityOfBonn)
                    lookAt(scenario, map.get(), cathedral)
                }
                val loaded = server.answers() - opening
                assertTrue("tiles asked for: ${loaded.keys}", tileAddress(universityOfBonn) in loaded)
                assertEquals("asked for more than once", emptyMap<String, List<Int>>(), loaded.filterValues { it != listOf(200) })

                // Once more than it takes to get the tile: then it is kept like the others.
                repeat(refusals.size + 2) {
                    lookAt(scenario, map.get(), refusedPlace)
                    lookAt(scenario, map.get(), cathedral)
                }
                assertEquals(refusals + 200, server.answers()[refused])
            } finally {
                scenario.close()
                settings.edit(commit = true) { if (endpoint == null) remove("endpoint") else putString("endpoint", endpoint) }
            }
        }
    }

    private fun tileAddress(center: LatLng) = tileAt(center, TILE_VIEW_ZOOM).let { (x, y, z) -> "/tiles/$z/$x/$y" }

    /**
     * Moves the map to [center] and waits until it took up the tile there and has everything it asked for, or the tile was
     * refused: with a failed tile in view MapLibre does not become idle.
     */
    private fun lookAt(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, center: LatLng) {
        val tile = tileAt(center, TILE_VIEW_ZOOM)
        val takenUp = AtomicBoolean(false)
        val settled = CountDownLatch(1)
        val tileListener = MapView.OnTileActionListener { operation, x, y, z, _, _, _ ->
            if (Triple(x, y, z) == tile) {
                if (operation == TileOperation.RequestedFromNetwork) takenUp.set(true)
                if (operation == TileOperation.Error) settled.countDown()
            }
        }
        val idleListener = MapView.OnDidBecomeIdleListener { if (takenUp.get()) settled.countDown() }
        scenario.onActivity { activity ->
            findMapView(activity.window.decorView)!!.apply {
                addOnTileActionListener(tileListener)
                addOnDidBecomeIdleListener(idleListener)
            }
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(center, TILE_VIEW_ZOOM))
        }
        assertTrue("the map did not finish loading tile $tile", settled.await(30, TimeUnit.SECONDS))
        scenario.onActivity { activity ->
            findMapView(activity.window.decorView)!!.apply {
                removeOnTileActionListener(tileListener)
                removeOnDidBecomeIdleListener(idleListener)
            }
        }
    }

    private fun restore() {
        shell("svc wifi enable")
        shell("svc data enable")
        HttpRequestUtil.setOkHttpClient(null)
        instrumentation.runOnMainSync { MapLibre.setConnected(null) }
    }
}

private const val TILE_VIEW_ZOOM = 13.5

/** Answers every tile on the loopback address without a lifetime and with no content; [status] sees how often it was asked for before. */
private class TileServer(private val status: (path: String, earlier: Int) -> Int) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val answers = mutableMapOf<String, List<Int>>()
    val endpoint = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { client.use { runCatching { answer(it) } } }
            }
        }
    }

    private fun answer(client: Socket) {
        val lines = client.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
        val path = lines.first().split(' ')[1]
        val code = synchronized(answers) {
            val earlier = answers[path].orEmpty()
            status(path, earlier.size).also { answers[path] = earlier + it }
        }
        client.getOutputStream().write(
            "HTTP/1.1 $code -\r\nCache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
        )
    }

    /** The status codes each path was answered with, in order. */
    fun answers(): Map<String, List<Int>> = synchronized(answers) { answers.toMap() }

    override fun close() = socket.close()
}
