package de.quervia.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.width
import de.quervia.app.MODE_FIELDS
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CAR_ROUTE
import de.quervia.app.data.NO_WALK_ROUTE
import de.quervia.app.data.NO_WALK_SERVICE
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.data.WALK_TOO_FAR
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RouteAnswer
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import java.time.Instant
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The switch itself, upright and in the landscape column, on narrow phones and with large fonts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModeFieldsLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val from = MapPoint(50.9413, 6.9583)
    private val to = MapPoint(50.9364, 6.9469)

    private data class Look(val state: PlannerState, val width: Int, val scale: Float, val column: Boolean)

    private fun minutes(minutes: Int) = RouteAnswer(BicycleRoute(listOf(from, to), 1000.0, minutes * 60.0))
    private fun failed(message: String, recovery: Recovery) = RouteAnswer(error = PlanningProblem(message, recovery))
    private fun ride(minutes: Long) =
        Instant.parse("2026-12-01T13:00:00Z").let { TransitConnection(it, it.plusSeconds(minutes * 60), emptyList()) }

    private val planned = PlannerState(
        start = Endpoint(from),
        destination = Endpoint(to),
        mode = TravelMode.WALK,
        offersWalk = true,
        bicycle = minutes(48),
        car = minutes(27),
        walk = minutes(155),
        fieldConnection = ride(65)
    )
    private val refused = planned.copy(
        fieldConnection = null,
        transitError = planned.noConnectionProblem(),
        bicycle = failed("Die Route lässt sich gerade nicht berechnen.", Recovery.RETRY),
        car = failed(NO_CAR_ROUTE, Recovery.NONE),
        walk = failed(WALK_TOO_FAR, Recovery.CHANGE_MODE)
    )

    /** Each state with what its fields show, in their order. */
    private val states = listOf(
        planned to listOf("1:05 h", "48 Min.", "2:35 h", "27 Min."),
        // The widest durations there are: a walk stops at six hours, the others do not.
        planned.copy(
            bicycle = minutes(20 * 60 + 58),
            car = minutes(10 * 60 + 48),
            walk = minutes(59),
            fieldConnection = ride(20 * 60 + 8)
        ) to
            listOf("20:08 h", "20:58 h", "59 Min.", "10:48 h"),
        planned.copy(transitLoading = true, fieldConnection = null, walk = RouteAnswer(loading = true)) to
            listOf("…", "48 Min.", "…", "27 Min."),
        refused to listOf("keine Fahrt", "Fehler", "zu weit", "keine Route"),
        refused.copy(
            walk = failed(NO_WALK_ROUTE, Recovery.NONE),
            car = failed("Der Start liegt außerhalb.", Recovery.CHANGE_START),
            bicycle = failed("Das Ziel liegt außerhalb.", Recovery.CHANGE_DESTINATION)
        ) to listOf("keine Fahrt", "außerhalb", "keine Route", "außerhalb"),
        refused.copy(walk = failed(NO_WALK_SERVICE, Recovery.CHANGE_MODE)) to listOf("keine Fahrt", "Fehler", "entfällt", "keine Route"),
        planned.copy(start = null) to listOf("1:05 h", "48 Min.", "2:35 h", "27 Min."),
        PlannerState(destination = Endpoint(to), offersWalk = true) to List(4) { "Start fehlt" },
        PlannerState(start = Endpoint(from), offersWalk = true) to List(4) { "Ziel fehlt" }
    )

    private val look = mutableStateOf(Look(planned, 360, 1f, column = false))

    private fun show() = compose.setContent {
        val shown = look.value
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, shown.scale)) {
            QuerviaTheme(dark = false) {
                Box(Modifier.width(shown.width.dp)) { ModeSwitch(shown.state, select = {}, column = shown.column) }
            }
        }
    }

    private fun text(node: androidx.compose.ui.semantics.SemanticsNode): TextLayoutResult = mutableListOf<TextLayoutResult>().also {
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
    }.single()

    /** The fields of [state] side by side, as wide and as high as each other, each with its name over one whole line. */
    private fun assertTwoWholeLines(tags: List<String>, shown: List<String>) {
        val where = look.value.run { "$width dp, font $scale, column $column, $shown" }
        val fields = tags.map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
        fields.forEach {
            assertEquals(where, fields[0].width.value, it.width.value, 0.6f)
            assertEquals(where, fields[0].height.value, it.height.value, 0.6f)
            assertTrue("$where: ${it.height}", it.height >= 48.dp)
        }
        assertEquals("$where: the same air at both ends", fields.first().left.value, look.value.width - fields.last().right.value, 0.6f)
        tags.zip(shown).forEachIndexed { index, (tag, words) ->
            val children = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().children
            assertEquals(where, 2, children.size)
            val (name, duration) = children
            assertTrue(where, name.boundsInRoot.bottom <= duration.boundsInRoot.top + 1f)
            for (line in listOf(name, duration)) {
                val laid = text(line)
                assertEquals(where, 1, laid.lineCount)
                assertTrue(
                    "$where: „${laid.layoutInput.text}“ cut",
                    !laid.isLineEllipsized(0) &&
                        laid.getLineRight(0) - laid.getLineLeft(0) <= laid.size.width + 0.5f &&
                        laid.getLineEnd(0) == laid.layoutInput.text.length
                )
                assertTrue(
                    "$where: inside the field",
                    line.boundsInRoot.right <= fields[index].right.value * line.layoutInfo.density.density
                )
            }
            assertEquals(where, words, text(duration).layoutInput.text.text.replace('\u00A0', ' '))
            val size = text(duration).layoutInput.style.fontSize
            val grown = minOf(look.value.scale, 1.3f)
            // Durations keep their size, a reason may step down to the app's smallest type.
            if (words.last() == 'h' || words.endsWith("Min.")) assertEquals(where, 14.sp, size)
            assertTrue("$where: $size", size.value * grown >= 11.99f)
        }
    }

    @Test fun everyFieldKeepsTwoWholeLinesOnNarrowPhonesAndWithLargeFonts() {
        show()
        for (column in listOf(false, true)) {
            for (width in listOf(320, 360)) listOf(1f, 1.3f, 2f).forEach { scale -> assertEveryState(width, scale, column) }
        }
    }

    private fun assertEveryState(width: Int, scale: Float, column: Boolean) = states.forEach { (state, shown) ->
        look.value = Look(state, width, scale, column)
        compose.waitForIdle()
        assertTwoWholeLines(MODE_FIELDS, shown)
        // A service without walks: three fields over the whole bar.
        look.value = Look(state.copy(offersWalk = false, mode = TravelMode.BICYCLE), width, scale, column)
        compose.waitForIdle()
        compose.onNodeWithTag("modeWalk").assertDoesNotExist()
        assertTwoWholeLines(MODE_FIELDS - "modeWalk", shown.filterIndexed { index, _ -> MODE_FIELDS[index] != "modeWalk" })
    }

    @Test fun theSwitchStopsGrowingAtOnePointThree() {
        show()
        fun height(scale: Float): Float {
            look.value = Look(planned, 360, scale, column = false)
            compose.waitForIdle()
            return compose.onNodeWithTag("modeWalk").getUnclippedBoundsInRoot().height.value
        }
        assertTrue(height(1.3f) > height(1f))
        assertTrue(abs(height(2f) - height(1.3f)) < 0.5f)
    }

    /** What a screen reader says of a field: the name and the duration in whole words, whatever the short form shows. */
    private fun spoken(tag: String) =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()

    @Test fun talkBackHearsNameDurationAndSelection() {
        show()
        assertEquals(
            listOf("Bus und Bahn, 1 Stunde 5 Minuten", "Rad, 48 Minuten", "Zu Fuß, 2 Stunden 35 Minuten", "Auto, 27 Minuten"),
            MODE_FIELDS.map(::spoken)
        )
        compose.onNodeWithTag("modeWalk").assertIsSelected()
        for (tag in MODE_FIELDS) compose.onNodeWithTag(tag).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        for (tag in MODE_FIELDS - "modeWalk") compose.onNodeWithTag(tag).assertIsNotSelected()
        look.value = look.value.copy(state = refused.copy(bicycle = RouteAnswer(loading = true)))
        compose.waitForIdle()
        assertEquals(
            listOf("Bus und Bahn, keine Fahrt", "Rad, wird berechnet", "Zu Fuß, zu weit", "Auto, keine Route"),
            MODE_FIELDS.map(::spoken)
        )
    }
}
