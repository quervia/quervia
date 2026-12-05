package de.quervia.app

import android.graphics.RectF
import android.net.ConnectivityManager
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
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

/**
 * Wi-Fi and mobile data are switched off; only the own gateway stays reachable through adb reverse on 127.0.0.1.
 * Labelled map, search and bicycle route must still work, and every map request must go to that endpoint.
 */
@RunWith(AndroidJUnit4::class)
class OwnServicesOnlyTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun withoutLocation() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = NoLocation
    }

    @After fun locationBack() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = null
    }

    private val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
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

    private fun choose(field: String, query: String) {
        compose.onNodeWithTag(field).performTextInput(query)
        compose.onNodeWithTag(field).performImeAction()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("searchResult")[0].performClick()
        // A destination hit opens the place view first.
    }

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
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("searchEmpty").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            scenario.close()
        }
        assertFalse("system log", String(shell("logcat -d")).contains(marker))
        val kept = File(application.applicationInfo.dataDir).walkTopDown().filter { it.isFile }
            .filter { String(it.readBytes(), Charsets.ISO_8859_1).contains(marker) }.toList()
        assertEquals(emptyList<File>(), kept)
    }

    private fun restore() {
        shell("svc wifi enable")
        shell("svc data enable")
        HttpRequestUtil.setOkHttpClient(null)
        instrumentation.runOnMainSync { MapLibre.setConnected(null) }
    }

    private fun findMapView(view: View): MapView? {
        if (view is MapView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findMapView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
