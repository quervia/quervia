package de.quervia.app.guidance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.data.BicycleRoute
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.transit.TransitConnection
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.QuerviaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The guidance column across on a phone held sideways (411 dp high, less status and navigation bar), laid out with the app's
 * fonts: a break with an offer keeps head, offer, both buttons, band and foot in view at once, and the offer never scrolls.
 * Measured on the JVM, so a column that does not fit shows in seconds, not only on the emulator.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w914dp-h411dp-land-420dpi")
class GuidanceColumnTest {
    @get:Rule val compose = createComposeRule()

    /**
     * The tram 12 gone, [cancelled] or out of reach, and the 16 offered in its place from the same stop: waiting there, or still
     * [walking] to it, where the offer also says how long the walk takes.
     */
    private fun broken(cancelled: Boolean, walking: Boolean = false): Navigation {
        val instead = tram12.copy(line = "16", headsign = "Niehl", departure = at(17, 20), arrival = at(17, 39), trip = "nv:t5")
        val walk = connection.legs[0].copy(departure = at(17, 12), arrival = at(17, 17))
        val later = TransitConnection(at(17, 12), at(18, 0), listOfNotNull(walk.takeIf { walking }, instead) + connection.legs.drop(2))
        val stage = if (walking) TransitStage.Walk(0, null, instead, at(17, 20)) else TransitStage.Wait(1, instead, at(17, 20))
        val why = "Die 12 ist ohne dich abgefahren.".takeIf { !cancelled }
        return Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = later,
            transit = TransitProgress(stage, null, at(17, 49), null, emptyList(), at(17, 10)),
            replan = TransitReplan(
                reason = "Tram 12 fällt aus.",
                switched = true,
                options = listOf(later),
                replaced = Replaced(tram12, cancelled = cancelled, why = why, arrival = at(17, 49), trips = setOf("nv:t1"))
            )
        )
    }

    private fun showAcross(navigation: Navigation, fontScale: Float, timelineOpen: Boolean = false) {
        val view = guidanceView(navigation, muted = false, notificationsOff = false, now = at(17, 10))
        val screen = GuidanceScreen(
            navigation,
            view,
            at(17, 10),
            wide = true,
            GuidanceLayout(timelineOpen = timelineOpen),
            GuidanceActions({}, {}, {}, {}, {}, NavigationSession())
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                QuerviaTheme(dark = false) {
                    Box(Modifier.width(COLUMN_WIDTH).height(COLUMN_HEIGHT)) {
                        BoxWithConstraints { GuidanceColumn(screen, constraints.maxHeight) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun node(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().single()

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun sizes() =
        listOf("maneuver", "maneuverDistance", "guidanceMessage", "offerDeparture", "offerWhere", "guidanceFoot", "takeOffer")
            .filter(::shown)
            .joinToString { "$it ${node(it).boundsInRoot.top.toInt()}+${node(it).size.height}" }

    private fun lines(tag: String): Int {
        val layout = mutableListOf<TextLayoutResult>()
        node(tag).config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
        return layout.single().lineCount
    }

    private fun assertBreakWhole(cancelled: Boolean, fontScale: Float, walking: Boolean = false) {
        showAcross(broken(cancelled, walking), fontScale)
        val what = "${if (cancelled) "fällt aus" else "schaffst du nicht"}, $fontScale"
        val scroll = node("guidanceMessage").config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue() ?: 0f
        assertEquals("$what: the offer scrolls (${sizes()})", 0f, scroll)
        val head = node("maneuver").boundsInRoot.bottom
        // Fixed, not scrolled out of view in part: no ancestor of the head scrolls by anything.
        var parent = node("maneuver").parent
        while (parent != null) {
            val range = parent.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue() ?: 0f
            assertEquals("$what: the head scrolls (${sizes()})", 0f, range)
            parent = parent.parent
        }
        val foot = node("guidanceFoot").boundsInRoot.top
        listOf("offerDeparture", "offerWhere").forEach {
            val shown = node(it).boundsInRoot
            assertTrue("$what: $it $shown not between head $head and foot $foot", shown.top >= head - 1 && shown.bottom <= foot + 1)
        }
        val column = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        val band = listOf("guidanceBand").filter { fontScale <= LARGE_FONT || shown(it) }
        (listOf("takeOffer", "otherOffers", "navigationArrival", "stopNavigation") + band).forEach {
            assertTrue("$what: $it below the column's end $column", node(it).boundsInRoot.bottom <= column + 1)
        }
        // Wrapped beside the pill, the head's large words would cost the offer a line.
        assertEquals("$what: the head's large words wrap", 1, lines("maneuverDistance"))
    }

    @Test fun outOfReachStandsWholeAtTheUsualFont() = assertBreakWhole(cancelled = false, 1.0f)

    @Test fun cancelledStandsWholeAtTheUsualFont() = assertBreakWhole(cancelled = true, 1.0f)

    @Test fun cancelledOnTheWayToTheStopStandsWholeAtTheUsualFont() = assertBreakWhole(cancelled = true, 1.0f, walking = true)

    @Test fun cancelledOnTheWayToTheStopStandsWholeAt13() = assertBreakWhole(cancelled = true, 1.3f, walking = true)

    @Test fun outOfReachStandsWholeAt13() = assertBreakWhole(cancelled = false, 1.3f)

    @Test fun cancelledStandsWholeAt13() = assertBreakWhole(cancelled = true, 1.3f)

    @Test fun outOfReachStandsWholeAtTwiceTheFont() = assertBreakWhole(cancelled = false, 2.0f)

    @Test fun cancelledStandsWholeAtTwiceTheFont() = assertBreakWhole(cancelled = true, 2.0f)

    /** The steps open on the tram across at twice the font size with "Du bist hier" whole in the course below their fixed top. */
    @Test fun theStepsOpenWithWhereTheRiderIsWholeAtTwiceTheFont() {
        val navigation = Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = connection,
            transit = TransitProgress(TransitStage.Ride(1, tram12, 3, at(17, 22)), null, at(17, 49), null, emptyList(), at(17, 10))
        )
        showAcross(navigation, 2.0f, timelineOpen = true)
        val course = node("timeline").boundsInRoot
        val marker = node("hereMarker")
        val top = marker.positionInRoot.y
        assertTrue(
            "„Du bist hier“ $top+${marker.size.height} not whole in the course $course",
            top >= course.top - 1 && top + marker.size.height <= course.bottom + 1
        )
        val close = node("closeTimeline").boundsInRoot
        assertTrue("the close button $close not whole above the course $course", close.top >= 0f && close.bottom <= course.top + 1)
        assertEquals("the close button cut", close.height, node("closeTimeline").size.height.toFloat(), 1f)
    }

    private companion object {
        /** 411 dp less 24 dp of status bar and 24 dp of navigation bar. */
        val COLUMN_HEIGHT = 363.dp
    }
}
