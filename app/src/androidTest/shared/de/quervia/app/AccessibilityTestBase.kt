package de.quervia.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule

/**
 * What the tests of the planning at large system fonts and with a screen reader share, on the device and on the JVM: a trip from
 * Bonn UN Campus to Köln Zoo, by bicycle or with one of two connections. Only the planning boundary is fixed.
 */
internal abstract class AccessibilityTestBase {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    protected val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private fun at(hour: Int, minute: Int): Instant = LocalDateTime.of(2026, 11, 18, hour, minute).atZone(PlanningZone).toInstant()
    private val campus = TransitStop("Bonn UN Campus", "1")
    private val hbf = TransitStop("Köln Hbf", "4")
    private val connections = listOf(
        TransitConnection(
            at(8, 2),
            at(9, 5),
            listOf(
                TransitLeg(
                    "RAIL", null, null, "RB 26", "Köln-Mülheim", campus, hbf,
                    at(
                        8,
                        10
                    ),
                    at(8, 40), 25_000.0, listOf(bonn.point, zoo.point)
                ),
                TransitLeg("TRAM", "18", null, null, "Thielenbruch", hbf, null, at(8, 49), at(9, 5), 3_000.0, listOf(zoo.point, bonn.point))
            )
        ),
        TransitConnection(
            at(8, 20),
            at(9, 21),
            listOf(
                TransitLeg("TRAM", "16", null, null, null, null, null, at(8, 20), at(9, 21), 27_000.0, listOf(bonn.point, zoo.point))
            )
        )
    )

    @Before fun answerPlanning() {
        application.clearSavedDestinations()
        application.testClock = { LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone) }
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = listOf(if (query.startsWith("Bonn")) bonn else zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            override suspend fun transitConnections(start: MapPoint, destination: MapPoint, time: ZonedDateTime, arriveBy: Boolean) =
                connections
        }
    }

    @After fun endPlanning() {
        application.testService = null
        application.testClock = null
    }

    protected fun unnamedControls(): List<String> = inOneTurn {
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { node ->
            val semantics = node.readConfig()
            val spoken = listOfNotNull(
                semantics.getOrNull(SemanticsProperties.Text)?.joinToString { it.text },
                semantics.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
                semantics.getOrNull(SemanticsProperties.EditableText)?.text,
                semantics.getOrNull(SemanticsActions.OnClick)?.label
            ) + node.readChildren().mapNotNull { child -> child.readConfig().getOrNull(SemanticsProperties.Text)?.joinToString { it.text } }
            spoken.all { it.isBlank() }
        }.map(SemanticsNode::toString)
    }

    /** How the one text under [tag] is laid out. */
    protected fun textLayout(tag: String) = mutableListOf<TextLayoutResult>().also {
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchNode()
            .readConfig()[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
    }.single()

    /** „von …“ under the destination: the accuracy goes whole and the start wraps before any line ends in „…“. */
    protected fun assertStartNotCut() {
        compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertIsDisplayed()
        val from = textLayout("routeFrom")
        val shown = from.layoutInput.text.text
        assertTrue("„$shown“ cut", (0 until from.lineCount).none(from::isLineEllipsized))
        assertTrue(
            "„$shown“ cuts its accuracy",
            "Radius" !in shown || Regex("Radius[ \u00A0][0-9,]+[ \u00A0]k?m$").containsMatchIn(shown)
        )
    }
}
