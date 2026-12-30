package de.quervia.app

import android.os.SystemClock
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.guidance.Announcement
import de.quervia.app.guidance.Guidance
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.TransitStage
import de.quervia.app.guidance.Turn
import de.quervia.app.planner.PlannerViewModel
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Collections
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Before

/**
 * What the tests of the transit guidance share, on the device and on the JVM: a trip from home on foot, with the tram 12 to
 * Ebertplatz and on foot again, the live data and searches a test sets, and the steps that lead the rider along it.
 */
internal abstract class TransitGuidanceTestBase : GuidanceMeasures() {
    protected val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    protected fun at(hour: Int, minute: Int): ZonedDateTime = LocalDateTime.of(2026, 11, 18, hour, minute).atZone(PlanningZone)

    @Volatile protected var now = at(7, 58)
    protected val home = MapPoint(50.9060, 6.9440)
    protected val stopPoint = MapPoint(50.9050, 6.9440)
    protected val end = MapPoint(50.9510, 6.9594)

    // On the tram's straight line from the stop to the end: the passed stops at 30 % and 60 % of it, and where the tram
    // is at 08:05 and 08:17 when it runs the minute late the live data says; at 08:21 260 m and 175 m before the end.
    protected val gottesweg = MapPoint(50.9188, 6.94862)
    protected val friesenplatz = MapPoint(50.9326, 6.95324)
    protected val at0805 = MapPoint(50.9096, 6.94554)

    protected val at0821 = MapPoint(50.9487, 6.95863)

    protected val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", home)
    protected val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", end)
    protected val board = TransitStop("Zollstockgürtel", "1", "nv:a")
    protected val alight = TransitStop("Ebertplatz", null, "nv:b")
    protected fun connection(): TransitConnection {
        fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
        return TransitConnection(
            i(7, 58),
            i(8, 23),
            listOf(
                TransitLeg(
                    "WALK", null, null, null, null, null, board, i(7, 58), i(8, 3), 111.0, listOf(home, stopPoint),
                    steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", home, 111.0))
                ),
                TransitLeg(
                    "TRAM", "12", null, null, "Merkenich", board, alight, i(8, 3), i(8, 22), 6_000.0, listOf(stopPoint, end),
                    stops = listOf(PassedStop("Gottesweg", gottesweg, i(8, 6)), PassedStop("Friesenplatz", friesenplatz, i(8, 15))),
                    trip = "nv:t1", serviceDate = "2026-11-18"
                ),
                TransitLeg("WALK", null, null, null, null, alight, null, i(8, 22), i(8, 23), 40.0, listOf(end, MapPoint(50.9513, 6.9597)))
            )
        )
    }

    /** The tram 16 ten minutes later, from the same stop. */
    protected fun later(): TransitConnection {
        fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
        val planned = connection()
        return TransitConnection(
            i(7, 58),
            i(8, 33),
            listOf(
                planned.legs[0].copy(arrival = i(8, 13)),
                planned.legs[1].copy(line = "16", headsign = "Niehl", departure = i(8, 13), arrival = i(8, 32), trip = "nv:t9"),
                planned.legs[2].copy(departure = i(8, 32), arrival = i(8, 33))
            )
        )
    }

    /** From Ebertplatz, where the tram 12 arrives: the tram 16 at 08:26 a stop further, then on foot. */
    protected fun fromEbertplatz(): TransitConnection {
        fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
        val zooStop = MapPoint(50.9530, 6.9620)
        return TransitConnection(
            i(8, 26),
            i(8, 33),
            listOf(
                TransitLeg(
                    "TRAM", "16", null, null, "Niehl", alight, TransitStop("Zoo/Flora", null, "nv:z"), i(8, 26), i(8, 31), 800.0,
                    listOf(end, zooStop), trip = "nv:t9", serviceDate = "2026-11-18"
                ),
                TransitLeg(
                    "WALK", null, null, null, null, TransitStop("Zoo/Flora", null, "nv:z"), null, i(8, 31), i(8, 33), 120.0,
                    listOf(zooStop, MapPoint(50.9513, 6.9597))
                )
            )
        )
    }
    private val planning = PlanningTrace()
    protected val fixes = Channel<LocationOutcome>(Channel.UNLIMITED)
    protected val said = Collections.synchronizedList(mutableListOf<Announcement>())

    /** Trips the live data says are cancelled, from the moment one is guided: the planning lets nobody be guided on a cancelled one. */
    @Volatile protected var cancelled = emptySet<String>()

    /** Seconds the live data says a trip runs late; a minute where not given. */
    @Volatile protected var delays = emptyMap<String, Long>()

    /** Seconds the live data says a trip arrives late, where it departs as [delays] says. */
    @Volatile protected var arrivalDelays = emptyMap<String, Long>()

    /** "Begleiten" was tapped. */
    @Volatile private var guiding = false

    /** The clock ages are measured on runs ahead by this much. */
    @Volatile private var laterMs = 0L
    protected val asked = Collections.synchronizedList(mutableListOf<List<TripRef>>())

    /** Each search for connections: the first is the planning, later ones come from the guidance. */
    protected val searches = Collections.synchronizedList(mutableListOf<MapPoint>())

    @Volatile protected var replacement: TransitConnection? = null

    /** The map's style; the plain one unless a test draws the base map. */
    @Volatile protected var style = PLAIN_MAP_STYLE

    /** The connection the planning finds and the guidance follows. */
    @Volatile protected var planned: () -> TransitConnection = { connection() }

    /** Further connections a search from the guidance finds after [replacement], behind "Andere". */
    @Volatile protected var alternatives: List<TransitConnection> = emptyList()

    @After fun endGuidance() {
        style = PLAIN_MAP_STYLE
        application.navigation.stop()
        application.testService = null
        application.testLocation = null
        application.testGuidance = null
        application.testClock = null
        application.testElapsed = null
    }

    @Before fun answerPlanning() {
        application.testClock = { now }
        application.testElapsed = { SystemClock.elapsedRealtime() + laterMs }
        application.testGuidance = object : Guidance {
            override fun announce(announcement: Announcement, speak: Boolean) {
                said += announcement
            }
        }
        application.testService = object : PlanningService {
            override val mapStyle get() = style
            override suspend fun search(query: String) = listOf(if (query.startsWith("Bonn")) bonn else zoo)
                .also { planning.record("search answered") }
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 6_000.0, 1_200.0)
                    .also { planning.record("bicycle answered fromHome=${start == home} toZoo=${destination == end}") }
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                searches += start
                return listOfNotNull(planned(), replacement.takeIf { searches.size > 1 }) +
                    alternatives.takeIf { searches.size > 1 }.orEmpty()
            }
            override suspend fun tripStatus(trips: List<TripRef>): List<TripStatus> {
                asked += trips
                return trips.map {
                    TripStatus(
                        guiding && it.trip in cancelled,
                        delays[it.trip] ?: 60L,
                        arrivalDelays[it.trip] ?: delays[it.trip] ?: 60L
                    )
                }
            }
        }
        application.testLocation = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = LocationOutcome.Fix(home, 10f, false).also { planning.record("fix answered") }
            override fun fixes(): Flow<LocationOutcome> = this@TransitGuidanceTestBase.fixes.receiveAsFlow()
        }
    }

    protected fun waitForText(tag: String, text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag(tag) and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    /** Plans from the own position to Köln Zoo up to the bicycle route's duration, and says how far the planning got if it stays away. */
    protected fun planToTheZoo(scenario: ActivityScenario<MainActivity>) {
        planning.begin()
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        planning.record("map ready")
        compose.searchAndPick("destinationField", "Köln Zoo")
        // The app answers the tap before it returns, so a taken tap has its fix and route above this line.
        planning.record("result tap returned")
        // Location is granted, so the start comes from the own position by itself.
        runCatching {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
        }.onFailure { failure ->
            val report = runCatching { planning.report(scenario, compose, end) }.getOrElse { "Planning state unavailable: $it" }
            throw AssertionError("$failure\n$report", failure)
        }
    }

    /** Taps "Begleiten" a minute after the trip was opened, so the guidance asks for its rides at once. */
    protected fun tapGuide() {
        guiding = true
        laterMs += LiveRides.ASK_EVERY_MS
        compose.onNodeWithTag("guideConnection").performClick()
    }

    protected fun startGuidance(
        planned: () -> Unit = {
        }
    ): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java).also { scenario ->
        // What an earlier guidance of the same test was told is over.
        guiding = false
        laterMs += LiveRides.MAX_AGE_MS
        planToTheZoo(scenario)
        compose.onNodeWithTag("modeTransit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("connection").performScrollTo().performClick()
        planned()
        // "Begleiten" stays at the bottom edge of the chosen trip, outside its scrolling band.
        tapGuide()
        // Until the guidance screen shows, the planner may still be listening for the position dot.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isNotEmpty() }
    }

    /** The tram 12 to Ebertplatz, 2 minutes on foot, then the tram 16 at 08:28 to Zoo/Flora: 6 minutes, 4 of them to spare. */
    protected fun withTransfer(): TransitConnection {
        fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
        val first = connection()
        val sixteen = fromEbertplatz()
        val walk = TransitLeg("WALK", null, null, null, null, alight, alight, i(8, 22), i(8, 24), 100.0, listOf(end, end))
        return TransitConnection(
            i(7, 58),
            i(8, 33),
            first.legs.take(2) + walk + sixteen.legs[0].copy(departure = i(8, 28), arrival = i(8, 31)) + sixteen.legs[1]
        )
    }

    /**
     * The trip with the transfer at Ebertplatz, whose 12 arrives a quarter of an hour late: the transfer to the 16 is lost, and the
     * search offers to stay in the 12 to Zoo/Flora and take the 18 from there.
     */
    protected fun goingOnToZoo() {
        fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
        val zooStop = TransitStop("Zoo/Flora", null, "nv:z")
        val zooPoint = ZOO_POINT
        planned = { withTransfer() }
        delays = mapOf("nv:t1" to 60L)
        arrivalDelays = mapOf("nv:t1" to 900L)
        replacement = TransitConnection(
            i(8, 37),
            i(8, 55),
            listOf(
                // The same trip, as the planner gives it with what it knows live: 15 minutes late.
                TransitLeg(
                    "TRAM", "12", null, null, "Merkenich", alight, zooStop, i(8, 37), i(8, 40), 800.0, listOf(end, zooPoint),
                    departureDelay = 900L, arrivalDelay = 900L, trip = "nv:t1", serviceDate = "2026-11-18"
                ),
                TransitLeg(
                    "TRAM", "18", null, null, "Thielenbruch", zooStop, TransitStop("Slabystr.", null, "nv:s"), i(8, 44), i(8, 50),
                    1_500.0, listOf(zooPoint, MapPoint(50.9600, 6.9850)), trip = "nv:t18", serviceDate = "2026-11-18"
                ),
                TransitLeg(
                    "WALK", null, null, null, null, TransitStop("Slabystr.", null, "nv:s"), null, i(8, 50), i(8, 55), 300.0,
                    listOf(MapPoint(50.9600, 6.9850), MapPoint(50.9513, 6.9597))
                )
            )
        )
    }

    /** Runs [check] and puts the system's font scale back as it stood before. */
    protected fun restoringFontScale(check: () -> Unit) {
        val fontScale = systemFontScale()
        try {
            check()
        } finally {
            setFontScale(fontScale)
        }
    }

    /**
     * Sets the system font to each of [scales] in turn while [scenario] guides, where it is not the font already set, and runs
     * [check] at each once the recreated activity shows its map at that font.
     */
    protected fun atEachFont(scenario: ActivityScenario<MainActivity>, scales: List<String>, check: (String) -> Unit) {
        scales.forEach { scale ->
            fun atScale() = abs(fontScaleOf(scenario) - scale.toFloat()) < .01f
            if (!atScale()) {
                setFontScale(scale)
                compose.waitUntil(10_000, ::atScale)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitForIdle()
            }
            check(scale)
        }
    }

    /**
     * Sets the system font to [scale] before a launch, where it is not set already, and waits until the system's configuration
     * rests, also after a change made before: an activity launched while a change still spreads is recreated right after its
     * start and can lose its window.
     */
    protected fun fontBeforeLaunch(scale: String) {
        if (abs(systemFontScale().toFloat() - scale.toFloat()) >= .01f) {
            setFontScale(scale)
        }
        awaitSettledConfiguration()
    }

    /**
     * At the stop the head names the 12 with its direction; across above font scale 1.3 an open offer leaves the head one line,
     * which then holds the 12's pill beside the minutes.
     */
    protected fun waitForTheTram12AtTheStop() {
        val direction = hasTestTag("maneuverText") and hasText("Richtung Merkenich", substring = true)
        compose.waitUntil(5_000) {
            application.navigation.state.value?.transit?.stage is TransitStage.Wait &&
                (headLineGaveWayToTheOffer() || compose.onAllNodes(direction).fetchSemanticsNodes().isNotEmpty())
        }
        if (headLineGaveWayToTheOffer()) {
            compose.onNodeWithTag("maneuverDistance").assertTextContains("in\u00A0", substring = true).assertIsDisplayed()
            lineNumberIn("maneuver", "12").assertIsDisplayed()
        }
    }

    protected fun waitForTheOffer() {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    /** Across above font scale 1.3, where an offer stands and does not fit otherwise, the head keeps only its first line. */
    protected fun headLineGaveWayToTheOffer() = aboveLargeFontAcross() &&
        compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isNotEmpty() &&
        compose.onAllNodesWithTag("maneuverText").fetchSemanticsNodes().isEmpty()

    /** A break across, by what goes wrong. */
    protected enum class Break { DELAY, LOST, CANCELLED }

    protected fun awaitMessage(kind: Break) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(messageTag(kind)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    /** Runs [check] at each of the system's font [scales] in turn, and puts the font scale back after. */
    protected fun atFontScales(vararg scales: String, check: (String) -> Unit) = restoringFontScale {
        scales.forEach {
            setFontScale(it)
            awaitSettledConfiguration()
            check(it)
        }
    }

    /** Starts the guidance, runs [check] on it and ends it upright. */
    protected fun guided(check: (ActivityScenario<MainActivity>) -> Unit) {
        val scenario = startGuidance()
        try {
            check(scenario)
        } finally {
            application.navigation.stop()
            scenario.closeUpright()
        }
    }

    protected fun messageTag(kind: Break) = if (kind == Break.DELAY) "transitDelay" else "replanOffer"

    /** Walks into the [kind] of break until its message shows: a delay, a tram missed at the stop, a cancelled one. */
    protected fun bringAbout(kind: Break) {
        when (kind) {
            Break.DELAY, Break.CANCELLED -> fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            Break.LOST -> {
                fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
                waitForText("maneuverText", "Richtung Merkenich")
                now = at(8, 10)
                fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
                waitForText("maneuverDistance", "schaffst du nicht")
            }
        }
        awaitMessage(kind)
    }

    protected fun stage(): TransitStage? = application.navigation.state.value?.transit?.stage
}

/** Where the offered ride leaves in the fixture of an offer after a lost transfer. */
internal val ZOO_POINT = MapPoint(50.9530, 6.9620)

/** Only inspect the activity and semantics after the wait fails. Each font case launches its own planner. */
private class PlanningTrace {
    private val events = Collections.synchronizedList(mutableListOf<String>())
    private var start = 0L

    fun begin() {
        events.clear()
        start = SystemClock.elapsedRealtime()
    }

    fun record(event: String) {
        events += "+${SystemClock.elapsedRealtime() - start}ms $event"
    }

    fun report(scenario: ActivityScenario<MainActivity>, compose: ComposeTestRule, destination: MapPoint): String {
        record("routeDuration wait failed")
        var state = "Activity not reached"
        runCatching {
            scenario.onActivity { activity ->
                state = runCatching {
                    val plan = ViewModelProvider(activity)[PlannerViewModel::class.java].state.value
                    val toZoo = plan.destination?.let { it.point == destination }
                    "focus=${activity.hasWindowFocus()} view=${plan.view} searchOpen=${plan.searchOpen} " +
                        "hits=${plan.search?.places?.size} toZoo=$toZoo navigating=${plan.navigation != null} " +
                        "granted=${plan.locationGranted} locating=${plan.locating} " +
                        "locationNotice=${plan.locationNotice != null} hasStart=${plan.start != null} mode=${plan.mode} " +
                        "loading=${plan.bicycle.loading} route=${plan.bicycle.route != null} error=${plan.bicycle.error != null}"
                }.getOrElse { "Planner unavailable: $it" }
            }
        }.onFailure { state = "Activity unavailable: $it" }
        val tags = runCatching {
            val relevant = setOf(
                "searchResult", "startField", "destinationField", "routeTitle", "routeDuration", "modeTransit",
                "selectionHint", "locationNotice", "routeLoading", "routeError"
            )
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.TestTag)).fetchSemanticsNodes()
                .mapNotNull { it.readConfig().getOrNull(SemanticsProperties.TestTag) }.intersect(relevant).toString()
        }.getOrElse { "unavailable: $it" }
        return "Planning $events\n$state tags=$tags"
    }
}

/**
 * Map style for test services: background only, so no tile server is needed. The app's own glyphs are in it, as in the real
 * style: without them MapLibre sets no text at all, and the route's stop names would never be drawn.
 */
internal const val PLAIN_MAP_STYLE =
    """{"version":8,"glyphs":"asset://glyphs/{fontstack}/{range}.pbf","sources":{},""" +
        """"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
