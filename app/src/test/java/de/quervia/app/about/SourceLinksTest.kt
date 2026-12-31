package de.quervia.app.about

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.Incidents
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RouteAnswer
import de.quervia.app.planner.SheetFooter
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TravelMode
import de.quervia.app.ui.QuerviaTheme
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SourceLinksTest {
    @get:Rule val compose = createComposeRule()

    @Test fun eachLinkOfASourceOpensItsPage() {
        val status = DataStatus(false, "r", null, null, null, null, carArea = "Deutschland")
        val opened = mutableListOf<String>()
        val browser = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides browser) { QuerviaTheme(dark = false) { AboutScreen(status) {} } }
        }
        // A screen reader hears the state with each button, as three of them read the same on screen.
        val spoken = listOf(
            "Angebot in der Mobilithek, Bayern",
            "GeoNutzV, Bayern",
            "Angebot in der Mobilithek, Sachsen",
            "CC BY 4.0, Sachsen",
            "Angebot in der Mobilithek, Mecklenburg-Vorpommern",
            "GeoNutzV, Mecklenburg-Vorpommern"
        )
        spoken.forEach { compose.onNodeWithContentDescription(it).performScrollTo().performClick() }
        assertEquals(dataSources(status).flatMap(DataSource::links).map(SourceLink::url), opened)
    }

    @Test fun theNotesBelowACarRouteNameTheStatesSources() {
        val route = BicycleRoute(emptyList(), 1000.0, 60.0, incidents = Incidents(emptyList(), emptyList()))
        val state = PlannerState(mode = TravelMode.CAR, car = RouteAnswer(route))
        val now = ZonedDateTime.of(2026, 12, 1, 14, 0, 0, 0, PlanningZone)
        compose.setContent { QuerviaTheme(dark = false) { SheetFooter(state, now, settings = {}, about = {}) } }
        val named = listOf(
            "Bayern, Sachsen und Mecklenburg-Vorpommern, Daten verändert",
            "Bayerische Straßenbauverwaltung, Zentralstelle für Verkehrsmanagement (GeoNutzV)",
            "Landesamt für Straßenbau und Verkehr des Freistaates Sachsen (CC BY 4.0)",
            "Landesamt für Straßenbau und Verkehr Mecklenburg-Vorpommern (GeoNutzV)",
            "Angebote und Lizenzen: „Über Quervia“"
        )
        named.forEach { compose.onNodeWithTag("transitAttribution").assertTextContains(it, substring = true) }
    }
}
