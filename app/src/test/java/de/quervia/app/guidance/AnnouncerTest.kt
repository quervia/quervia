package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Incident
import de.quervia.app.data.Incidents
import de.quervia.app.data.Jam
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.CornerRide.route
import de.quervia.app.guidance.CornerRide.start
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnouncerTest {

    /** Rides north to the corner, then east, at [metersPerSecond]; returns what was said at each fix, nulls left out. */
    private fun ride(metersPerSecond: Double, every: Long = 1_000): List<Pair<Int, Announcement>> {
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
            along += metersPerSecond * every / 1_000
            time += every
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

    @Test fun aFasterRiderIsWarnedEarlierAlsoWithPositionsSlightlyMoreOftenThanOnceASecond() {
        for (speed in listOf(2.5, 5.0, 9.0)) {
            val usual = ride(speed)
            val often = ride(speed, every = 950)
            assertEquals("the same words at $speed m/s", usual.map { it.second }, often.map { it.second })
            usual.zip(often).forEach { (one, other) ->
                assertTrue("${one.second.text} at ${one.first} and ${other.first} m", abs(one.first - other.first) <= 2 * speed)
            }
        }
    }

    /** The speed after ten seconds at [metersPerSecond], with a position every [every] milliseconds. */
    private fun measured(pace: Pace, metersPerSecond: Double, every: Long): Double {
        var time = 0L
        val meter = SpeedMeter(pace, null) { time }
        while (time <= 10_000) {
            meter.measure(1_000 - metersPerSecond * time / 1_000)
            time += every
        }
        return meter.speed
    }

    @Test fun theSpeedIsMeasuredHoweverOftenPositionsCome() {
        for ((pace, speed) in listOf(Pace.BICYCLE to 8.0, Pace.CAR to 33.0, Pace.WALK to 2.0)) {
            for (every in listOf(100L, 500L, 950L, 999L, 1_000L)) {
                val from = pace.speeds.default
                val share = (measured(pace, speed, every) - from) / (speed - from)
                assertTrue("$pace every $every ms: $share of the way to the real speed", share in .75..1.0)
            }
        }
    }

    /** The service took 2.8 s, so the new route begins 28 m behind the rider, who is told the first words a moment before a position. */
    @Test fun theWayRiddenWhileTheNewRouteWasPlannedDoesNotCountAsSpeed() {
        for (pace in Pace.entries) {
            var time = 2_800L
            val speed = pace.speeds.default
            val meter = SpeedMeter(pace, speed) { time }
            meter.measure(1_000.0)
            for (second in 3..8) {
                time = second * 1_000L
                meter.measure(1_000 - second * speed)
                assertEquals("$pace after $second s", speed, meter.speed, .01)
            }
        }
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

    @Test fun aJamAheadIsSpokenOnceTwoKilometresBeforeItWithWhatItCosts() {
        var time = 0L
        val jammed = drive.copy(jams = listOf(Jam(5_000.0, 7_000.0, 330.0, "A 59", standing = true)))
        val navigator = Navigator(jammed)
        val announcer = Announcer(pace = Pace.CAR) { time }
        val said = mutableListOf<Pair<Int, String>>()
        var along = 0.0
        while (along <= 10_000) {
            navigator.update(LocationOutcome.Fix(MapPoint(50.7000 + along / 110_574.0, 7.1000), 5f, false))?.let { progress ->
                announcer.next(progress)?.let { said += along.toInt() to it.text }
            }
            along += 33.0
            time += 1000
        }
        val jam = said.filter { "Stau" in it.second }
        assertEquals(listOf("In 2 Kilometern Stau auf der A 59, etwa 6 Minuten länger."), jam.map { it.second })
        assertEquals(true, jam.single().first in 2_950..3_050)
        // The turns are still all said.
        assertEquals(6, said.size)
    }

    @Test fun aJamIsSpokenAlsoWhereNoTurnComesAndRightAfterAnotherOne() {
        // Straight on to the destination: no turn to prepare for, two jams one after the other.
        val straight = drive.copy(
            steps = listOf(RouteStep(Turn.DEPART, null, motorway, 10_000.0, ref = "A 59")),
            jams = listOf(Jam(4_000.0, 5_000.0, 120.0, "A 59", standing = true), Jam(5_000.0, 6_000.0, 60.0, "A 59", standing = false))
        )
        var time = 0L
        val navigator = Navigator(straight)
        val announcer = Announcer(pace = Pace.CAR) { time }
        val said = mutableListOf<String>()
        var along = 0.0
        while (along <= 10_000) {
            navigator.update(LocationOutcome.Fix(MapPoint(50.7000 + along / 110_574.0, 7.1000), 5f, false))?.let { progress ->
                announcer.next(progress)?.let { said += it.text }
            }
            along += 33.0
            time += 1000
        }
        assertEquals(
            listOf(
                "In 2 Kilometern Stau auf der A 59, etwa 2 Minuten länger.",
                // Said as the first one begins, one at a time.
                "In einem Kilometer stockender Verkehr auf der A 59, etwa eine Minute länger."
            ),
            said.filter { "länger" in it }
        )
    }

    @Test fun roadworksAndAClosureAheadAreSpokenOnceEachWithoutACost() {
        val straight = drive.copy(
            steps = listOf(RouteStep(Turn.DEPART, null, motorway, 10_000.0, ref = "A 59")),
            incidents = Incidents(
                listOf(
                    Incident(4_000.0, 4_500.0, "A 59", "resurfacingWork", "A59 Baustelle", closed = false),
                    Incident(7_000.0, 7_400.0, "A 59", "roadClosed", "A59 gesperrt", closed = true)
                ),
                emptyList()
            )
        )
        var time = 0L
        val navigator = Navigator(straight)
        val announcer = Announcer(pace = Pace.CAR) { time }
        val said = mutableListOf<String>()
        var along = 0.0
        while (along <= 10_000) {
            navigator.update(LocationOutcome.Fix(MapPoint(50.7000 + along / 110_574.0, 7.1000), 5f, false))?.let { progress ->
                announcer.next(progress)?.let { said += it.text }
            }
            along += 33.0
            time += 1000
        }
        assertEquals(
            listOf("In 2 Kilometern Baustelle auf der A 59.", "In 2 Kilometern Vollsperrung auf der A 59."),
            said.filter { "auf der A 59." in it }
        )
    }

    @Test fun slowTrafficIsSpokenAsSuch() {
        val navigator = Navigator(drive.copy(jams = listOf(Jam(5_000.0, 7_000.0, 60.0, null, standing = false))))
        val announcer = Announcer(pace = Pace.CAR) { 0L }
        announcer.next(navigator.update(LocationOutcome.Fix(MapPoint(50.7000, 7.1000), 5f, false))!!)
        val said = announcer.next(navigator.update(LocationOutcome.Fix(MapPoint(50.7000 + 3_500 / 110_574.0, 7.1000), 5f, false))!!)
        assertEquals("In 1,5 Kilometern stockender Verkehr, etwa eine Minute länger.", said?.text)
    }

    @Test fun aBicycleOnTheSameRoadGetsNoTwoKilometreWarning() {
        val said = driveAt(5.0, Pace.BICYCLE).map { it.second }
        assertEquals(
            listOf(
                "Navigation gestartet. " +
                    "In 8 Kilometern rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg.",
                "In 150 Metern rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg.",
                "Jetzt rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg.",
                "Ziel erreicht."
            ),
            said
        )
    }

    @Test fun signsAreShownWithTheirFirstDestinationAndExitsByNameOnALineOfTheirOwn() {
        // Shown: the first place only, the junction apart; spoken, two places and the junction.
        assertEquals("Rechts halten auf die A 3 Richtung Köln", keepRight.instruction())
        assertEquals("Kreuz Bonn/Siegburg", keepRight.junctionLabel())
        assertEquals("Rechts halten auf die A 3 Richtung Köln – Kreuz Bonn/Siegburg", keepRight.withJunction())
        val ramp = RouteStep(Turn.KEEP_RIGHT, null, fork, 0.0, towards = "Wörnitz; Weltringen", junction = "Wörnitz")
        assertEquals("Rechts halten Richtung Wörnitz", ramp.instruction())
        assertEquals("Ausfahrt Wörnitz", ramp.junctionLabel())
        assertEquals("links halten Richtung Wörnitz und Weltringen, Ausfahrt Wörnitz", spoken(ramp.copy(turn = Turn.KEEP_LEFT)))
        assertEquals("Links halten", RouteStep(Turn.KEEP_LEFT, null, fork, 0.0).instruction())
        // A named street wins over the road number; without either the step says only where to turn.
        assertEquals(
            "Rechts abbiegen auf Konrad-Adenauer-Ufer",
            RouteStep(Turn.RIGHT, "Konrad-Adenauer-Ufer", fork, 0.0, ref = "B 51").instruction()
        )
        assertEquals("Weiter auf die B 9", RouteStep(Turn.CONTINUE, null, fork, 0.0, ref = "B 9").instruction())
    }

    @Test fun durationUnitsFollowTheRoundedMinuteOnScreenAndInSpeech() {
        assertEquals("45 Minuten", spokenDuration(45))
        assertEquals("1 Stunde", spokenDuration(60))
        assertEquals("1 Stunde eine Minute", spokenDuration(61))
        assertEquals("1 Stunde 34 Minuten", spokenDuration(94))
        assertEquals("1\u00A0Std.", durationLabel(3_541.0))
        assertEquals("1\u00A0Std. 34\u00A0Min.", durationLabel(5_600.0))
        assertEquals("2 Stunden", spokenDuration(120))
        assertEquals("5\u00A0Std. 14\u00A0Min.", durationLabel(18_834.0))
        assertEquals("59 Min.", durationLabel(3_540.0))
        assertEquals("2\u00A0Std.", durationLabel(7_200.0))
    }

    @Test fun theArrivalIsTheShownStartPlusTheShownDuration() {
        // Planning at 10:00 (with seconds past it, as the clock runs) for a car of 24:12 and a bicycle of 1:44:20.
        val start = ZonedDateTime.of(2026, 12, 10, 10, 0, 40, 0, ZoneId.of("Europe/Berlin"))
        for (seconds in listOf(24 * 60 + 12.0, 104 * 60 + 20.0, 25 * 60.0, 59.4, 7_200.0, 7_500.0)) {
            val shown = durationLabel(seconds)
            val unitSpace = if ("Std." in shown) NBSP else ' '
            val pattern = Regex("""(?:(\d+)${unitSpace}Std\.)? ?(?:(\d+)${unitSpace}Min\.)?""")
            val minutes = pattern.matchEntire(shown)!!.groupValues.let { (_, h, m) ->
                (h.toIntOrNull() ?: 0) * 60 + (m.toIntOrNull() ?: 0)
            }
            val arrival = routeArrival(start, seconds)
            assertEquals("$shown from 10:00", start.withSecond(0).plusMinutes(minutes.toLong()), arrival)
        }
        assertEquals("25 Min.", durationLabel(24 * 60 + 12.0))
        assertEquals(LocalTime.of(10, 25), routeArrival(start, 24 * 60 + 12.0).toLocalTime())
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
