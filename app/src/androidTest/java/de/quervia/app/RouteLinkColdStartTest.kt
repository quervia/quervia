package de.quervia.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Started cold by a route link, the fields were filled but the result sheet stayed below the screen for good.
 * Deliberately without a compose test rule: it runs effects on its own clock, where the sheet never got stuck.
 * The screen is read like `uiautomator dump` does, which shows only what is on screen.
 */
@RunWith(AndroidJUnit4::class)
class RouteLinkColdStartTest {
    private val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
    private val hbfToDom = "https://quervia.de/route#from=50.9429%2C6.9589&fromName=K%C3%B6ln+Hbf&fromStation=1&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=transit"

    private fun clearStore() = application.getSharedPreferences("destinations", Context.MODE_PRIVATE).edit().clear().commit()

    @Before fun setUp() {
        clearStore()
        application.testLocation = NoLocation
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = emptyList<Place>()
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 3_000.0, 700.0)

            // A found connection: a failure expands the sheet, which brought it back on screen and hid the bug.
            override suspend fun transitConnections(
                start: Endpoint,
                destination: Endpoint,
                time: ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                val departure = time.toInstant()
                return listOf(
                    TransitConnection(
                        departure,
                        departure.plusSeconds(600),
                        listOf(
                            TransitLeg(
                                "WALK", null, null, null, null, null, null, departure, departure.plusSeconds(600), 300.0,
                                listOf(start.point, destination.point)
                            )
                        )
                    )
                )
            }
        }
    }

    @After fun tearDown() {
        application.testService = null
        application.testLocation = null
        clearStore()
    }

    private fun visible(node: AccessibilityNodeInfo?, label: String, selected: Boolean): Boolean {
        if (node == null) return false
        if (node.isVisibleToUser &&
            (node.contentDescription?.toString() == label || node.text?.toString() == label) &&
            (!selected || node.isSelected || node.parent?.isSelected == true)
        ) {
            return true
        }
        return (0 until node.childCount).any { visible(node.getChild(it), label, selected) }
    }

    private fun onScreen(label: String, timeoutMillis: Long = 10_000, selected: Boolean = false): Boolean {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val end = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < end) {
            if (visible(automation.rootInActiveWindow, label, selected)) return true
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        return false
    }

    @Test fun aColdLinkShowsTheResultSheetOnScreen() {
        val link = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(hbfToDom)
        ).addCategory(Intent.CATEGORY_BROWSABLE).setClass(application, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(link).use {
            // The header names start and destination, and the connections sit in a list under the map strip.
            assertTrue("Start from the link in the header", onScreen("von Köln Hbf"))
            assertTrue("Connection on screen", onScreen("10 Min. · zu Fuß"))
            assertTrue("Transit chosen in the switch", onScreen("Bus und Bahn", selected = true))
        }
    }
}
