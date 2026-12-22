package de.quervia.app.planner

import android.app.Application
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import de.quervia.app.ui.QuerviaTheme
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The list while the bicycle is still asked for, with real touches: which row a tap opens and what stays where it stood. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
internal class ConnectionListTest : PlannerTestBase() {
    @get:Rule val compose = createComposeRule()
    private val restoration by lazy { StateRestorationTester(compose) }

    private val gate = CompletableDeferred<Unit>()
    private val later = TransitConnection(at(8, 40), at(9, 30), listOf(leg("TRAM", null, null, at(8, 40)..at(9, 30), line = "18")))
    private val earlier = TransitConnection(at(7, 30), at(8, 15), listOf(leg("TRAM", null, null, at(7, 30)..at(8, 15), line = "12")))
    private val model = PlannerViewModel(
        object : FakeService() {
            var asked = 0
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> = if (asked++ == 0) listOf(direct, noName, later) else listOf(earlier)
            override suspend fun bikeAndRideConnections(
                start: MapPoint,
                destination: MapPoint,
                time: ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                gate.await()
                return listOf(quickBikeAndRide)
            }
        }
    ) { morning }
    private lateinit var list: DepartureAnchor
    private val rows get() = compose.onAllNodesWithTag("connection")

    private fun settle() = compose.runOnIdle { dispatcher.scheduler.advanceUntilIdle() }.also { compose.waitForIdle() }

    /** The list as the planning shows it: the trip takes its place. In the column beside the map with [oneLine]. */
    private fun show(height: Dp = 320.dp, oneLine: Boolean = false) {
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        dispatcher.scheduler.advanceUntilIdle()
        restoration.setContent {
            val state by model.state.collectAsState()
            list = rememberDepartureAnchor()
            QuerviaTheme {
                if (state.expanded == null) ConnectionList(state, model, {}, {}, {}, list, oneLine, Modifier.height(height))
            }
        }
        settle()
        rows.assertCountEquals(3)
    }

    private fun bikeArrives() {
        gate.complete(Unit)
        settle()
    }

    private fun scrollBy(pixels: Float) {
        compose.onNodeWithTag("connectionList").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, pixels) }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.top() = getUnclippedBoundsInRoot().top.value

    @Test fun `a tap opens the row under the finger although the bicycle arrives before it lifts`() {
        show(height = 700.dp)
        rows[0].performTouchInput { down(center) }
        bikeArrives()
        // A finger never rests quite still, and a press whose row is no longer under it ends with the first movement.
        rows[0].performTouchInput {
            moveBy(Offset(1f, 0f))
            up()
        }
        settle()
        assertEquals(direct, model.state.value.openConnection)
        compose.runOnIdle { model.toggleConnection(0) }
        compose.waitForIdle()
        rows.assertCountEquals(4)
        rows[0].assertTextContains("08:05 – 08:35", substring = true).assertIsDisplayed()
    }

    @Test fun `at the top the bicycle that leaves first comes into view`() {
        show()
        val first = rows[0].top()
        bikeArrives()
        rows.assertCountEquals(4)
        rows[0].assertTextContains("08:05 – 08:35", substring = true)
        assertEquals(first, rows[0].top(), 1f)
    }

    @Test fun `a scrolled list keeps its rows in place when the bicycle arrives`() {
        show()
        scrollBy(20f)
        val first = rows[0].top()
        bikeArrives()
        rows.assertCountEquals(4)
        assertEquals(first, rows[1].top(), 1f)
    }

    @Test fun `back from a trip the rows stand where they were although the bicycle arrived meanwhile`() {
        show()
        scrollBy(100f)
        val last = rows[2].top()
        rows[2].performClick()
        settle()
        assertEquals(later, model.state.value.openConnection)
        rows.assertCountEquals(0)
        bikeArrives()
        compose.runOnIdle { model.toggleConnection(2) }
        compose.waitForIdle()
        rows.assertCountEquals(4)
        assertEquals(last, rows[3].top(), 1f)
    }

    @Test fun `the column that scrolled its time line away by itself still shows the bicycle that leaves first`() {
        showTooLowForTheTimeLine()
        val first = rows[0].top()
        bikeArrives()
        rows.assertCountEquals(4)
        rows[0].assertTextContains("08:05 – 08:35", substring = true)
        assertEquals(first, rows[0].top(), 1f)
    }

    @Test fun `also after a rotation during the search`() {
        showTooLowForTheTimeLine()
        restoration.emulateSavedInstanceStateRestore()
        val first = rows[0].top()
        bikeArrives()
        rows.assertCountEquals(4)
        assertEquals(first, rows[0].top(), 1f)
    }

    private fun showTooLowForTheTimeLine() {
        // Room for one whole row (102 dp), but not below the time line (71 dp).
        show(height = 150.dp, oneLine = true)
        assertTrue("the list shifted by itself", list.scroll.value > 0)
    }

    @Test fun `earlier connections are in view although the list was scrolled a little`() {
        show()
        scrollBy(5f)
        val first = rows[0].top()
        compose.runOnIdle { model.loadMore(PageDirection.EARLIER) }
        settle()
        rows.assertCountEquals(4)
        rows[0].assertTextContains("07:30 – 08:15", substring = true)
        assertEquals(first, rows[0].top(), 1f)
    }
}
