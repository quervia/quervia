package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnnouncerTest {
    private val start = MapPoint(50.9300, 6.9300)
    private val corner = MapPoint(50.9345, 6.9300)
    private val jog = MapPoint(50.9345, 6.93085)
    private val end = MapPoint(50.9345, 6.9343)
    private val route = BicycleRoute(
        listOf(start, corner, jog, end),
        800.0,
        200.0,
        listOf(
            RouteStep(Turn.DEPART, "Gottesweg", start, 500.0),
            RouteStep(Turn.RIGHT, "Venloer Straße", corner, 60.0),
            RouteStep(Turn.SLIGHT_LEFT, null, jog, 240.0)
        )
    )

    /** Rides north to the corner, then east, at [metersPerSecond]; returns what was said at each fix, nulls left out. */
    private fun ride(metersPerSecond: Double): List<Pair<Int, Announcement>> {
        var time = 0L
        val navigator = Navigator(route)
        val announcer = Announcer { time }
        val said = mutableListOf<Pair<Int, Announcement>>()
        var along = 0.0
        while (along <= 800) {
            val point = if (along <= 497.6) {
                MapPoint(50.9300 + along / 110_574.0, 6.9300)
            } else {
                MapPoint(50.9345, 6.9300 + (along - 497.6) / 70_170.0)
            }
            navigator.update(LocationOutcome.Fix(point, 5f, false))?.let { progress ->
                announcer.next(progress)?.let { said += along.toInt() to it }
            }
            along += metersPerSecond
            time += 1000
        }
        return said
    }

    @Test fun eachTurnIsAnnouncedAheadAndThenOnceMoreJustBefore() {
        val said = ride(5.0)
        assertEquals(
            listOf(
                0 to Announcement("Navigation gestartet. In 500 Metern rechts abbiegen auf Venloer Straße.", null),
                350 to Announcement("In 150 Metern rechts abbiegen auf Venloer Straße.", null),
                475 to Announcement("Jetzt rechts abbiegen auf Venloer Straße, dann leicht links.", Haptic.RIGHT),
                535 to Announcement("Jetzt leicht links.", Haptic.LEFT),
                775 to Announcement("Ziel erreicht.", Haptic.ARRIVE)
            ),
            said
        )
    }

    @Test fun aFasterRiderIsWarnedEarlier() {
        val early = ride(9.0).single { it.second.text.startsWith("In ") }
        assertEquals("In 250 Metern rechts abbiegen auf Venloer Straße.", early.second.text)
    }

    @Test fun nothingIsRepeatedWhileStandingStill() {
        val navigator = Navigator(route)
        val announcer = Announcer { 0L }
        val fix = LocationOutcome.Fix(MapPoint(50.9344, 6.9300), 5f, false)
        announcer.next(navigator.update(fix)!!)
        val first = announcer.next(navigator.update(fix)!!)
        assertEquals("Jetzt rechts abbiegen auf Venloer Straße, dann leicht links.", first?.text)
        assertNull(announcer.next(navigator.update(fix)!!))
    }

    private val motorway = MapPoint(50.7000, 7.1000)
    private val fork = MapPoint(50.7000 + 8_000 / 110_574.0, 7.1000)
    private val exit = MapPoint(50.7000 + 10_000 / 110_574.0, 7.1000)
    private val keepRight = RouteStep(
        Turn.KEEP_RIGHT,
        null,
        fork,
        2_000.0,
        ref = "A 560",
        towards = "Köln, Frankfurt am Main, Siegburg",
        towardsRef = "A 3",
        junction = "Kreuz Bonn/Siegburg"
    )
    private val drive =
        BicycleRoute(
            listOf(motorway, fork, exit),
            10_000.0,
            300.0,
            listOf(RouteStep(Turn.DEPART, null, motorway, 8_000.0, ref = "A 59"), keepRight)
        )

    private fun driveAt(metersPerSecond: Double, pace: Pace): List<Pair<Int, String>> {
        var time = 0L
        val navigator = Navigator(drive)
        val announcer = Announcer(pace = pace) { time }
        val said = mutableListOf<Pair<Int, String>>()
        var along = 0.0
        while (along <= 10_000) {
            navigator.update(LocationOutcome.Fix(MapPoint(50.7000 + along / 110_574.0, 7.1000), 5f, false))?.let { progress ->
                announcer.next(progress)?.let { said += along.toInt() to it.text }
            }
            along += metersPerSecond
            time += 1000
        }
        return said
    }

    @Test fun onTheMotorwayACarIsWarnedTwoKilometresAndHalfAMinuteAheadWithTheSign() {
        val said = driveAt(33.0, Pace.CAR)
        val sign = "rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg"
        assertEquals("Navigation gestartet. In 8 Kilometern $sign.", said[0].second)
        assertEquals("In 2 Kilometern $sign.", said[1].second)
        assertEquals("In einem Kilometer $sign.", said[2].second)
        assertEquals("Jetzt $sign.", said[3].second)
        // "Jetzt" leaves about six seconds at 120 km/h.
        assertEquals(true, 8_000 - said[3].first in 150..200)
        assertEquals("Ziel erreicht.", said.last().second)
        assertEquals(5, said.size)
    }

    @Test fun aBicycleOnTheSameRoadGetsNoTwoKilometreWarning() {
        val said = driveAt(5.0, Pace.BICYCLE).map { it.second }
        assertEquals(
            listOf(
                "Navigation gestartet. In 8 Kilometern rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg.",
                "In 150 Metern rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg.",
                "Jetzt rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg.",
                "Ziel erreicht."
            ),
            said
        )
    }

    @Test fun signsAreShownWithUpToThreeDestinationsAndExitsByName() {
        assertEquals("Rechts halten auf die A 3 Richtung Köln, Frankfurt am Main, Siegburg – Kreuz Bonn/Siegburg", keepRight.instruction())
        val ramp = RouteStep(Turn.KEEP_RIGHT, null, fork, 0.0, towards = "Wörnitz; Weltringen", junction = "Wörnitz")
        assertEquals("Rechts halten Richtung Wörnitz, Weltringen – Ausfahrt Wörnitz", ramp.instruction())
        assertEquals("links halten Richtung Wörnitz und Weltringen, Ausfahrt Wörnitz", spoken(ramp.copy(turn = Turn.KEEP_LEFT)))
        assertEquals("Links halten", RouteStep(Turn.KEEP_LEFT, null, fork, 0.0).instruction())
        // A named street wins over the road number; without either the step says only where to turn.
        assertEquals(
            "Rechts abbiegen auf Konrad-Adenauer-Ufer",
            RouteStep(Turn.RIGHT, "Konrad-Adenauer-Ufer", fork, 0.0, ref = "B 51").instruction()
        )
        assertEquals("Weiter auf die B 9", RouteStep(Turn.CONTINUE, null, fork, 0.0, ref = "B 9").instruction())
        assertEquals("5 Std. 14 Min.", durationLabel(18_834.0))
        assertEquals("59 Min.", durationLabel(3_540.0))
        assertEquals("2 Std.", durationLabel(7_200.0))
    }

    @Test fun distancesAndExitsAreSpokenAsWords() {
        assertEquals("80 Metern", spokenDistance(78.0))
        assertEquals("einem Kilometer", spokenDistance(1_020.0))
        assertEquals("2 Kilometern", spokenDistance(1_990.0))
        assertEquals("1,4 Kilometern", spokenDistance(1_420.0))
        assertEquals(
            "im Kreisverkehr die zweite Ausfahrt auf Aachener Straße",
            spoken(RouteStep(Turn.ROUNDABOUT, "Aachener Straße", start, 0.0, "2"))
        )
    }
}
