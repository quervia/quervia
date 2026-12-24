package de.quervia.app.guidance

import android.app.Application
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.map.FollowReach
import de.quervia.app.ui.SEP
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The steps of a walk in words, and where the walker is along them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WalkStepsTest {
    private val at = MapPoint(49.4115, 8.7150)

    private fun step(turn: Turn, street: String? = null, way: Way? = null) = RouteStep(turn, street, at, 20.0, way = way)

    @Test fun stairsAreNamedOnTheScreenAndInTheVoiceWhateverElseTheStepSays() {
        val stairs = listOf(
            step(Turn.CONTINUE, way = Way.STAIRS),
            step(Turn.RIGHT, way = Way.STAIRS),
            step(Turn.DEPART, way = Way.STAIRS),
            step(Turn.CONTINUE, "Hans-Joachim-Thias-Weg", Way.STAIRS),
            step(Turn.LEFT, "Wickülertreppe", Way.STAIRS)
        )
        assertEquals(
            listOf(
                "Weiter auf die Treppe",
                "Rechts abbiegen auf die Treppe",
                "Los auf die Treppe",
                "Weiter über die Treppe auf Hans-Joachim-Thias-Weg",
                "Links abbiegen auf die Wickülertreppe"
            ),
            stairs.map { it.instruction(onFoot = true) }
        )
        assertEquals("weiter auf die Treppe", spoken(stairs[0]))
        assertEquals("weiter über die Treppe auf Hans-Joachim-Thias-Weg", spoken(stairs[3]))
    }

    @Test fun twoFlightsAfterOneAnotherReadAsOne() {
        val flights = listOf(step(Turn.CONTINUE, way = Way.STAIRS), step(Turn.LEFT, way = Way.STAIRS)).withSameWays()
        assertEquals("Links abbiegen, weiter auf der Treppe", flights[1].instruction())
    }

    @Test fun aStartWithoutAStreetReadsLosgehenOnFootOnly() {
        assertEquals("Losgehen", step(Turn.DEPART).instruction(onFoot = true))
        assertEquals("Losfahren", step(Turn.DEPART).instruction())
        assertEquals("Los auf Domplatte", step(Turn.DEPART, "Domplatte").instruction(onFoot = true))
    }

    @Test fun onlyStairsMakeGoingStraightOnAManoeuvre() {
        assertTrue(step(Turn.CONTINUE).goesOn)
        assertFalse(step(Turn.CONTINUE, way = Way.STAIRS).goesOn)
        assertFalse(step(Turn.RIGHT).goesOn)
    }

    @Test fun theGatewaysStairsAreReadWithAndWithoutAStreet() {
        val stairs = RecordedWalk.WUPPERTAL.route.steps.filter { it.way == Way.STAIRS }
        assertEquals(
            listOf(null, null, "Kieseltreppe", "Hans-Joachim-Thias-Weg", "Wickülertreppe", "Wickülertreppe"),
            stairs.map { it.street }
        )
    }

    private val berlin = RecordedWalk.BERLIN.route
    private val line = WalkLine(berlin)

    private fun progress(navigator: Navigator, along: Double) = navigator.update(LocationOutcome.Fix(line.at(along), 5f, false))!!

    @Test fun aTurnStaysAheadUntilTheWalkerIsThere() {
        val walking = Navigator(berlin, Pace.WALK)
        assertEquals("three metres before the first turn", berlin.steps[1], progress(walking, 30.0).next)
        assertEquals(berlin.steps[2], progress(walking, 35.0).next)
        assertEquals("a rider prepares for the next one", berlin.steps[2], progress(Navigator(berlin, Pace.BICYCLE), 30.0).next)
    }

    @Test fun stairsAtTheStartAreTheFirstThingInTheHeadUntilTheWalkerIsOnThem() {
        val up = MapPoint(at.latitude + 20 / 111_195.0, at.longitude)
        val route = BicycleRoute(
            listOf(at, up, MapPoint(up.latitude, at.longitude + .001)),
            93.0,
            78.0,
            listOf(RouteStep(Turn.DEPART, null, at, 20.0, way = Way.STAIRS), RouteStep(Turn.RIGHT, "Hauptstraße", up, 73.0))
        )
        val navigator = Navigator(route, Pace.WALK)
        fun head(along: Double): GuidanceTop {
            val progress = navigator.update(LocationOutcome.Fix(WalkLine(route).at(along), 5f, false))
            return guidanceView(Navigation(route, progress = progress, pace = Pace.WALK), false, false, Instant.EPOCH).head
        }
        assertEquals(GuidanceTop.Step("Start", Turn.DEPART, "Los auf die Treppe", null), head(3.0))
        assertEquals(GuidanceTop.Step("10 m", Turn.RIGHT, "Rechts abbiegen auf Hauptstraße", null), head(11.0))
    }

    @Test fun theDestinationIsReachedCloserToItThanByBicycle() {
        val straight = BicycleRoute(listOf(at, MapPoint(at.latitude + 100 / 111_195.0, at.longitude)), 100.0, 83.0)
        fun arrived(along: Double, pace: Pace) =
            Navigator(straight, pace).update(LocationOutcome.Fix(WalkLine(straight).at(along), 5f, false))!!.arrived
        assertFalse(arrived(80.0, Pace.WALK))
        assertTrue(arrived(80.0, Pace.BICYCLE))
        assertTrue(arrived(90.0, Pace.WALK))
    }

    @Test fun onFootManoeuvresFollowDirectlyWithinHalfTheDistance() {
        val steps = listOf(step(Turn.RIGHT) to 20.0, step(Turn.LEFT) to 60.0, step(Turn.RIGHT) to 130.0)
        assertEquals(
            listOf("in 20 m", "direkt danach", "in 150 m"),
            thenSteps(steps, destination = null, rightAfter = Pace.WALK.reached.rightAfter).map { it.after }
        )
    }

    @Test fun theFooterSaysHowLongAndHowFarAndTheMapStaysAtStreetLevel() {
        val walking = Navigation(BicycleRoute(berlin.points, 1_956.0, 1_637.0), "Siegessäule", pace = Pace.WALK)
        assertEquals("noch 28${NBSP}Min.${SEP}2,0 km", remaining(walking, Instant.EPOCH)?.full)
        assertNull(FollowReach.of(walking))
    }
}
