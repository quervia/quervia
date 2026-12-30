package de.quervia.app.guidance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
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
import org.junit.Assert.assertFalse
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
    private fun broken(cancelled: Boolean, walking: Boolean = false, more: List<TransitConnection> = emptyList()): Navigation {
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
                options = listOf(later) + more,
                replaced = Replaced(tram12, cancelled = cancelled, why = why, arrival = at(17, 49), trips = setOf("nv:t1"))
            )
        )
    }

    private var shownNavigation by mutableStateOf<Navigation?>(null)

    /** The guidance goes on in the same column, which keeps what it settled on. */
    private fun goOnTo(navigation: Navigation) {
        shownNavigation = navigation
        compose.waitForIdle()
    }

    private fun showAcross(
        navigation: Navigation,
        fontScale: Float,
        timelineOpen: Boolean = false,
        layout: GuidanceLayout = GuidanceLayout(timelineOpen = timelineOpen)
    ) {
        shownNavigation = navigation
        val actions = GuidanceActions({}, {}, {}, {}, {}, NavigationSession())
        compose.setContent {
            val current = shownNavigation ?: return@setContent
            val view = guidanceView(current, muted = false, notificationsOff = false, now = at(17, 10))
            val screen = GuidanceScreen(current, view, at(17, 10), wide = true, layout, actions)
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

    private fun lines(tag: String) = textOf(tag).lineCount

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

    /**
     * Across with "Andere" open, each further connection keeps its own 48 dp button: the message scrolls within itself to reach
     * every one, while head and foot stay where they are.
     */
    private fun assertOthersReachable(fontScale: Float) {
        val more = listOf(17 to 25, 17 to 35).mapIndexed { i, (h, m) ->
            val ride = tram12.copy(line = "1$i", departure = at(h, m), arrival = at(h, m + 20), trip = "nv:o$i")
            TransitConnection(at(h, m), at(18, 5 + 5 * i), listOf(ride) + connection.legs.drop(2))
        }
        val navigation = broken(cancelled = true, more = more)
        val layout = GuidanceLayout()
        showAcross(navigation, fontScale, layout = layout)
        val offer = (
            guidanceView(
                navigation,
                muted = false,
                notificationsOff = false,
                now = at(17, 10)
            ).message as GuidanceMessage.Offer
            ).offer
        compose.runOnIdle { layout.toggleOthers(offer) }
        compose.waitForIdle()
        val what = "others open, $fontScale"
        val takes = compose.onAllNodesWithTag("adoptConnection", useUnmergedTree = true)
        takes.assertCountEquals(offer.others.size)
        val head = node("maneuver").boundsInRoot.bottom
        val foot = node("guidanceFoot").boundsInRoot.top
        val column = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        assertTrue(
            "$what: the foot ${node("guidanceFoot").boundsInRoot} leaves the column $column",
            node("guidanceFoot").boundsInRoot.bottom <= column + 1
        )
        (0 until offer.others.size).forEach { i ->
            takes[i].performScrollTo()
            val shown = takes[i].fetchSemanticsNode().boundsInRoot
            assertTrue("$what: take $i $shown not between head $head and foot $foot", shown.top >= head - 1 && shown.bottom <= foot + 1)
            assertTrue("$what: take $i lower than 48 dp", shown.height >= with(compose.density) { 48.dp.toPx() } - 1)
        }
    }

    @Test fun theOthersAreEachReachableAtTheUsualFont() = assertOthersReachable(1.0f)

    @Test fun theOthersAreEachReachableAt13() = assertOthersReachable(1.3f)

    @Test fun outOfReachStandsWholeAtTheUsualFont() = assertBreakWhole(cancelled = false, 1.0f)

    @Test fun cancelledStandsWholeAtTheUsualFont() = assertBreakWhole(cancelled = true, 1.0f)

    @Test fun cancelledOnTheWayToTheStopStandsWholeAtTheUsualFont() = assertBreakWhole(cancelled = true, 1.0f, walking = true)

    @Test fun cancelledOnTheWayToTheStopStandsWholeAt13() = assertBreakWhole(cancelled = true, 1.3f, walking = true)

    @Test fun outOfReachStandsWholeAt13() = assertBreakWhole(cancelled = false, 1.3f)

    @Test fun cancelledStandsWholeAt13() = assertBreakWhole(cancelled = true, 1.3f)

    @Test fun outOfReachStandsWholeAtTwiceTheFont() = assertBreakWhole(cancelled = false, 2.0f)

    @Test fun cancelledStandsWholeAtTwiceTheFont() = assertBreakWhole(cancelled = true, 2.0f)

    /**
     * "Schritte" across takes the whole column at [fontScale], the foot included; its title with the close button stands fixed,
     * "Du bist hier" lies whole in the upper third of what scrolls with the steps after it below, and "Andere Verbindungen" is
     * the first thing in what scrolls, reached at its top.
     */
    private fun assertStepsTakeTheColumn(fontScale: Float) {
        val navigation = Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = connection,
            transit = TransitProgress(TransitStage.Ride(1, tram12, 3, at(17, 22)), null, at(17, 49), null, emptyList(), at(17, 10))
        )
        showAcross(navigation, fontScale, timelineOpen = true)
        val column = with(compose.density) { COLUMN_HEIGHT.toPx() }
        val sheet = node("timelineSheet").boundsInRoot
        assertEquals("$fontScale: the sheet $sheet is the column's height", column, sheet.height, 1f)
        assertTrue("$fontScale: the foot stands beside the sheet", !shown("guidanceFoot"))
        val course = node("timeline").boundsInRoot
        val close = node("closeTimeline").boundsInRoot
        assertTrue("$fontScale: the close button $close scrolls with the course $course", close.bottom <= course.top + 1)
        compose.onNode(hasTestTag("closeTimeline") and !hasAnyAncestor(hasTestTag("timeline"))).assertIsDisplayed()
        val marker = node("hereMarker")
        val top = marker.positionInRoot.y
        // Lower only where even the course's end would leave it lower: then the steps after it fill the column all the same.
        val range = node("timeline").config[SemanticsProperties.VerticalScrollAxisRange]
        val atEnd = top - (range.maxValue() - range.value()) > course.top + course.height / 3
        assertTrue(
            "$fontScale: „Du bist hier“ at $top+${marker.size.height} not whole in the upper third of $course " +
                "(${range.value()}/${range.maxValue()})",
            top >= course.top - 1 && (atEnd || top <= course.top + course.height / 3) && top + marker.size.height <= course.bottom + 1
        )
        compose.onNode(hasTestTag("replanTransit") and hasAnyAncestor(hasTestTag("timeline"))).performScrollTo()
        val replan = node("replanTransit").boundsInRoot
        assertTrue("$fontScale: „Andere Verbindungen“ $replan not whole at the top of $course", replan.top >= course.top - 1)
    }

    @Test fun acrossTheStepsTakeTheColumn() = assertStepsTakeTheColumn(1.0f)

    @Test fun acrossTheStepsTakeTheColumnAt13() = assertStepsTakeTheColumn(1.3f)

    @Test fun acrossTheStepsTakeTheColumnAtTwiceTheFont() = assertStepsTakeTheColumn(2.0f)

    private fun delayed(walking: Boolean = true): Navigation {
        val legs = connection.legs
        fun times(i: Int, dep: Long, arr: Long) = LegTimes(legs[i].departure.plusSeconds(dep), dep, legs[i].arrival.plusSeconds(arr), arr)
        val times = listOf(times(0, 0, 0), times(1, 600, 600), times(2, 600, 600), times(3, 120, 720), times(4, 720, 720))
        val stage = if (walking) TransitStage.Walk(0, null, tram12, at(17, 13)) else TransitStage.Wait(1, tram12, at(17, 13))
        return Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = connection,
            transit = TransitProgress(stage, null, at(17, 51), null, times, at(17, 0))
        )
    }

    private fun stranded() = Navigation(
        BicycleRoute(listOf(a, b), 2_000.0, 600.0),
        "Slabystr.",
        connection = connection,
        transit = TransitProgress(
            TransitStage.Walk(0, null, tram12, at(17, 3)),
            null,
            at(17, 49),
            TransitProblem("Stadtbahn 12 fällt aus.", certain = true, leg = 1, cancelled = true),
            emptyList(),
            at(16, 58)
        ),
        replan = TransitReplan(failure = "Keine andere Verbindung gefunden.")
    )

    private fun plain(stage: TransitStage, now: java.time.Instant, times: List<LegTimes> = emptyList(), problem: TransitProblem? = null) =
        Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = connection,
            transit = TransitProgress(stage, null, at(17, 49), problem, times, now)
        )

    private fun scrollRange(tag: String) = node(tag).config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue() ?: 0f

    private fun headScrolls(): Boolean {
        var parent = node("maneuver").parent
        while (parent != null) {
            if ((parent.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue() ?: 0f) > 0f) return true
            parent = parent.parent
        }
        return false
    }

    private fun textOf(tag: String): TextLayoutResult {
        val layout = mutableListOf<TextLayoutResult>()
        node(tag).config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
        return layout.single()
    }

    /**
     * A message (a delay, or no other connection found) stands whole below the head without scrolling, and the head keeps at least
     * its first line of words in view, never scrolled out of it. Up to font scale 1.3 the head does not scroll and the band stays.
     */
    private fun assertMessageWhole(navigation: Navigation, fontScale: Float, what: String) {
        showAcross(navigation, fontScale)
        val where = "$what, $fontScale (${sizes()})"
        assertEquals("$where: the message scrolls", 0f, scrollRange("guidanceMessage"))
        assertTrue("$where: the message is empty", node("guidanceMessage").size.height > 0)
        val message = node("guidanceMessage").boundsInRoot
        assertTrue("$where: the head scrolled", node("maneuver").boundsInRoot.top >= -1)
        assertTrue("$where: the head's first line cut", node("maneuverDistance").boundsInRoot.bottom <= message.top + 1)
        assertTrue("$where: the message runs into the foot", message.bottom <= node("guidanceFoot").boundsInRoot.top + 1)
        if (fontScale <= LARGE_FONT) assertTrue("$where: the head scrolls", !headScrolls())
        // Above 1.3 the band may go while the message stands.
        if (fontScale <= LARGE_FONT) assertTrue("$where: no band", shown("guidanceBand"))
        val arrival = textOf("navigationArrival")
        val needs = arrival.multiParagraph.intrinsics.maxIntrinsicWidth
        assertTrue(
            "$where: the arrival cut, $needs of ${arrival.size.width}",
            needs <= arrival.size.width + 1 && !arrival.didOverflowHeight
        )
    }

    @Test fun aDelayStandsWholeAtTheUsualFont() = assertMessageWhole(delayed(), 1.0f, "delay")

    @Test fun aDelayStandsWholeAt13() = assertMessageWhole(delayed(), 1.3f, "delay")

    @Test fun aDelayStandsWholeAtTwiceTheFont() = assertMessageWhole(delayed(), 2.0f, "delay")

    @Test fun noOtherConnectionStandsWholeAt13() = assertMessageWhole(stranded(), 1.3f, "stranded")

    @Test fun noOtherConnectionStandsWholeAtTwiceTheFont() = assertMessageWhole(stranded(), 2.0f, "stranded")

    /**
     * At twice the font, without a message, the head keeps its first line of words in view, unscrolled, and the [first] row starts
     * right below what the head shows: [whole] where it fits, it stands whole and the rows do not scroll.
     */
    private fun assertHeadAndFirstRow(navigation: Navigation, first: String?, whole: Boolean, what: String) {
        showAcross(navigation, 2.0f)
        val where = "$what (${sizes()}, ${listOfNotNull(first).filter(::shown).joinToString { "$it ${node(it).boundsInRoot}" }})"
        assertTrue("$where: the head scrolled", node("maneuver").boundsInRoot.top >= -1)
        val foot = node("guidanceFoot").boundsInRoot.top
        val lead = node("maneuverDistance").boundsInRoot.bottom
        assertTrue("$where: the head's first line cut", lead <= foot + 1)
        if (first == null) return
        val row = node(first).boundsInRoot
        assertTrue("$where: $first over the head's first line", row.top >= lead - 1)
        assertTrue("$where: $first out of view", row.top < foot)
        if (whole) {
            assertTrue("$where: $first cut", row.bottom <= foot + 1)
            assertEquals("$where: the rows scroll", 0f, scrollRange("guidanceRows"))
        }
    }

    @Test fun walkingTheDepartureStandsWholeAtTwiceTheFont() =
        assertHeadAndFirstRow(plain(TransitStage.Walk(0, null, tram12, at(17, 3)), at(16, 59)), "thenManeuver", whole = true, "walk")

    @Test fun getOffSoonTheTransferStaysInViewAtTwiceTheFont() = assertHeadAndFirstRow(
        plain(TransitStage.Ride(1, tram12, 1, at(17, 22), exitSoon = true), at(17, 21)),
        "transferNext",
        whole = false,
        "exit"
    )

    /**
     * Getting off soon with eleven minutes on foot to "Köln Süd Bf": at twice the font the stop's name keeps the row's width, the
     * minutes and metres below it, and stands whole in view below the head's first line.
     */
    @Test fun getOffSoonTheWalksStopStandsWholeAtTwiceTheFont() {
        val south = EbertplatzTransfer.stopC.copy(name = "Köln Süd Bf")
        val legs = connection.legs
        val walk = legs[2].copy(to = south, arrival = legs[2].departure.plusSeconds(660), meters = 750.0)
        val far = connection.copy(legs = legs.take(2) + walk + legs[3].copy(from = south) + legs.drop(4))
        showAcross(
            Navigation(
                BicycleRoute(listOf(a, b), 2_000.0, 600.0),
                "Slabystr.",
                connection = far,
                transit = TransitProgress(
                    TransitStage.Ride(1, tram12, 1, at(17, 22), exitSoon = true),
                    null,
                    at(17, 49),
                    null,
                    emptyList(),
                    at(17, 21)
                )
            ),
            2.0f
        )
        val name = node("transferWalkTo")
        val text = textOf("transferWalkTo")
        val where = "${sizes()}, name ${name.boundsInRoot}, ${text.lineCount} lines"
        val stop = text.layoutInput.text.indexOf("Köln Süd Bf")
        assertEquals("$where: the name broken inside „Köln Süd Bf“", text.getLineForOffset(stop), text.getLineForOffset(stop + 10))
        assertTrue("$where: the name over the head's first line", name.boundsInRoot.top >= node("maneuverDistance").boundsInRoot.bottom - 1)
        assertTrue("$where: the name cut by the foot", name.boundsInRoot.bottom <= node("guidanceFoot").boundsInRoot.top + 1)
        val minutes = node("transferWalk").boundsInRoot
        assertTrue("$where: the walk $minutes not below the name", minutes.top >= name.boundsInRoot.bottom - 1)
    }

    @Test fun aWalkTooShortForMetresSaysOnlyItsMinutesBeforeGettingOff() {
        val legs = connection.legs
        val short = connection.copy(legs = legs.take(2) + legs[2].copy(meters = 3.0) + legs.drop(3))
        val stage = TransitStage.Ride(1, tram12, 1, at(17, 22), exitSoon = true)
        showAcross(plain(stage, at(17, 21)).copy(connection = short), 1f)
        assertEquals("1 Min.", textOf("transferWalk").layoutInput.text.text)
    }

    @Test fun beforeTheFirstPositionTheStepsSayNoDistanceOfZero() {
        val route = BicycleRoute(
            listOf(a, b),
            103.957,
            90.0,
            listOf(
                RouteStep(Turn.DEPART, "Gottesweg", a, 3.957),
                RouteStep(Turn.RIGHT, "Venloer Straße", a, 100.0),
                RouteStep(Turn.ARRIVE, null, b, 0.0)
            )
        )
        showAcross(Navigation(route, "Slabystr."), 1f, timelineOpen = true)
        compose.onNodeWithText("100 m").assertIsDisplayed()
        compose.onAllNodesWithText("0 m").assertCountEquals(0)
    }

    @Test fun ridingTheHeadKeepsItsFirstLineAtTwiceTheFont() =
        assertHeadAndFirstRow(plain(TransitStage.Ride(1, tram12, 3, at(17, 22)), at(17, 10)), null, whole = false, "ride")

    /** Walking to the stop, the tram a minute late: the departure row says so on a second line and is taller for it. */
    private fun walkingToALateTram() = plain(TransitStage.Walk(0, null, tram12, at(17, 4)), at(16, 59), tramAMinuteLate)

    private val tramAMinuteLate = connection.legs.zip(listOf(0L, 60L, 60L, 0L, 0L)) { leg, late ->
        LegTimes(leg.departure.plusSeconds(late), late, leg.arrival.plusSeconds(late), late)
    }

    private fun waiting(times: List<LegTimes> = emptyList(), problem: TransitProblem? = null) =
        plain(TransitStage.Wait(1, tram12, at(17, 4)), at(16, 59), times, problem)

    private fun assertWhole(tag: String, until: Float) {
        val node = node(tag)
        val top = node.positionInRoot.y
        assertTrue("$tag $top+${node.size.height} not whole above $until (${sizes()})", top >= -1 && top + node.size.height <= until + 1)
    }

    /** At the stop the head names line, direction and platform whole above the departure, which keeps to one line. */
    @Test fun waitingForALateTramTheHeadNamesItWholeAtTwiceTheFont() {
        showAcross(waiting(tramAMinuteLate), 2.0f)
        assertWhole("maneuverText", node("thenManeuver").boundsInRoot.top)
        assertWhole("thenManeuver", node("guidanceFoot").boundsInRoot.top)
        assertTrue("the head scrolls (${sizes()})", !headScrolls())
        assertTrue("no band", shown("guidanceBand"))
    }

    /** With the delay's message the band goes before the line that names the ride, its direction and its platform. */
    @Test fun withADelayTheHeadStillNamesTheRideAtTwiceTheFont() {
        showAcross(waitingWithADelay(), 2.0f)
        assertTheRideIsNamedAboveTheDelay()
    }

    /** What the head gave up on the walk comes back at the stop, though the same kind of message stands on. */
    // A lower screen than the class's: on the usual one the short delay row and the foot's one line leave the walk's head whole.
    @Config(qualifiers = "w914dp-h330dp-land-420dpi")
    @Test
    fun atTheStopTheHeadNamesTheRideAgainAfterAWalkThatLeftItOneLine() {
        showAcross(delayed(), 2.0f)
        assertTrue("the second line still fits on the walk: nothing to check here (${sizes()})", !shown("maneuverText"))
        goOnTo(waitingWithADelay())
        assertTheRideIsNamedAboveTheDelay()
    }

    /** Turn by turn the second line is the turn itself: the band goes before it. */
    @Test fun walkingTurnByTurnWithADelayTheTurnStaysWholeAtTwiceTheFont() {
        val turn = NavigationProgress(a, 0.0, 0.0, RouteStep(Turn.RIGHT, "Hugo-Passage", b, 120.0), 120.0, null, null, 300.0, 240.0, false)
        showAcross(plain(TransitStage.Walk(0, turn, tram12, at(17, 4)), at(16, 59), allTwelveMinutesLate).copy(progress = turn), 2.0f)
        assertTrue("no delay (${sizes()})", shown("transitDelay"))
        assertTrue("not the turn (${textOf("maneuverText").layoutInput.text})", "Hugo-Passage" in textOf("maneuverText").layoutInput.text)
        assertWhole("maneuverText", node("guidanceMessage").boundsInRoot.top)
    }

    /** The timetable's time goes only where "5 Min. später" beside the departure says the same, not on a ride that is gone. */
    @Test fun theLateDepartureLeavesOutTheTimetablesTimeOnlyWhileTheRideRuns() {
        // Five minutes late throughout: the transfer at Ebertplatz is not at stake, so no notice with its own "statt".
        val fiveMinutesLate = connection.legs.map { LegTimes(it.departure.plusSeconds(300), 300, it.arrival.plusSeconds(300), 300) }
        var progress by mutableStateOf(waiting(fiveMinutesLate).transit!!)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2.0f)) {
                QuerviaTheme(dark = false) { TransitStageRow(connection, progress, at(16, 59), StageRoom(vertical = true)) }
            }
        }
        compose.onAllNodes(hasText("statt", substring = true), useUnmergedTree = true).assertCountEquals(0)
        progress = progress.copy(problem = TransitProblem("Stadtbahn 12 fällt aus.", certain = true, leg = 1, cancelled = true))
        compose.onAllNodes(hasText("statt", substring = true), useUnmergedTree = true).assertCountEquals(1)
    }

    // Late enough at the destination for "Andere Verbindungen" to stand in a row of its own.
    private val allTwelveMinutesLate =
        connection.legs.map { LegTimes(it.departure.plusSeconds(720), 720, it.arrival.plusSeconds(720), 720) }

    // The 18 twelve minutes late, the 12 on time: late at the destination, with no transfer touched and so no notice.
    private val lastRideTwelveMinutesLate = connection.legs.mapIndexed { i, leg ->
        val late = if (i >= 3) 720L else 0L
        LegTimes(leg.departure.plusSeconds(late), late, leg.arrival.plusSeconds(late), late)
    }

    private fun waitingWithADelay() = waiting(lastRideTwelveMinutesLate)

    private fun assertTheRideIsNamedAboveTheDelay() {
        assertTrue("no delay (${sizes()})", shown("transitDelay"))
        assertWhole("maneuverText", node("guidanceMessage").boundsInRoot.top)
        assertEquals("the message scrolls (${sizes()})", 0f, scrollRange("guidanceMessage"))
    }

    private val foreseen = TransitProblem("Anschluss 18 nicht erreichbar.", certain = false, leg = 3)

    // A lower screen than the class's: on the usual one the foot's phrase, now one line, leaves the head its second line.
    @Config(qualifiers = "w914dp-h340dp-land-420dpi")
    @Test
    fun aForeseenProblemLeavesThePillInTheHeadAtTwiceTheFont() {
        showAcross(waiting(problem = foreseen), 2.0f)
        assertTrue("the second line still fits: nothing to check here (${sizes()})", !shown("maneuverText"))
        val pill = compose.onAllNodes(hasTestTag("lineBadge") and hasAnyAncestor(hasTestTag("maneuver")), useUnmergedTree = true)
            .fetchSemanticsNodes().single()
        val bottom = pill.positionInRoot.y + pill.size.height
        assertTrue(
            "the pill down to $bottom not whole in the head",
            pill.size.height > 0 && bottom <= node("maneuver").boundsInRoot.bottom + 1
        )
    }

    @Test fun aForeseenProblemsWordsStayWholeAtTwiceTheFont() {
        showAcross(waiting(problem = foreseen), 2.0f)
        val problem = textOf("transitProblem")
        val text = problem.layoutInput.text
        (1 until problem.lineCount).map(problem::getLineStart).forEach {
            assertTrue("„$text“ broken inside a word at $it", text[it - 1] == ' ')
        }
        assertWhole("replanConnection", node("guidanceFoot").boundsInRoot.top)
    }

    @Test fun walkingToALateTramTheDepartureStandsWholeAtTwiceTheFont() =
        assertHeadAndFirstRow(walkingToALateTram(), "thenManeuver", whole = true, "walk, late")

    /**
     * Walking to the tram 12, five minutes late itself and ten minutes late at Ebertplatz, where the 18 leaves eight minutes
     * late: the transfer holds. The 18 arrives [lateAtTheEnd] seconds late; eight minutes bring the delay's message, and the
     * notice stands in it.
     */
    private fun walkingWithAHeldTransfer(lateAtTheEnd: Long = 480): Navigation {
        val legs = connection.legs
        fun times(i: Int, dep: Long, arr: Long) = LegTimes(legs[i].departure.plusSeconds(dep), dep, legs[i].arrival.plusSeconds(arr), arr)
        val end = lateAtTheEnd
        val times = listOf(times(0, 0, 0), times(1, 300, 600), times(2, 600, 600), times(3, 480, end), times(4, end, end))
        return Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = connection,
            transit = TransitProgress(TransitStage.Walk(0, null, tram12, at(17, 8)), null, at(17, 57), null, times, at(16, 59))
        )
    }

    /**
     * A held transfer's notice stands whole above the foot, below the departure, which stands whole as well, also with the
     * delay's message below them. From font scale 1.3 on, and with the delay's message, the notice keeps its first sentence; the
     * times stand in the departure row and the foot.
     */
    private fun assertHeldTransferNotice(fontScale: Float, lateAtTheEnd: Long = 480) {
        showAcross(walkingWithAHeldTransfer(lateAtTheEnd), fontScale)
        val where = "$fontScale (${sizes()})"
        val notice = compose.onAllNodesWithTag("transferHolds").fetchSemanticsNodes().single()
        val words = notice.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ")
        val message = shown("guidanceMessage")
        assertTrue("$where: notice „$words“", words.contains("Anschluss 18 bleibt erreichbar."))
        val whole = fontScale < LARGE_FONT && !message
        assertEquals("$where: notice „$words“", whole, words.contains("18 fährt selbst später: 17:42 statt 17:34."))
        val foot = node("guidanceFoot").boundsInRoot.top
        assertTrue("$where: the notice ${notice.boundsInRoot} below the foot $foot", notice.boundsInRoot.bottom <= foot + 1)
        if (message) assertEquals("$where: the message scrolls", 0f, scrollRange("guidanceMessage"))
        if (fontScale < LARGE_FONT) {
            val row = node("thenManeuver").boundsInRoot
            assertTrue("$where: the departure $row not whole above the notice", row.top >= 0f && row.bottom <= notice.boundsInRoot.top + 1)
        }
    }

    @Test fun withADelayTheDepartureStaysAboveTheNoticesFirstSentenceAtTheUsualFont() = assertHeldTransferNotice(1.0f)

    @Test fun aHeldTransfersNoticeKeepsItsFirstSentenceAt13() = assertHeldTransferNotice(1.3f)

    @Test fun aHeldTransfersNoticeKeepsItsFirstSentenceAtTwiceTheFont() = assertHeldTransferNotice(2.0f)

    @Test fun aHeldTransfersNoticeBelowTheDepartureStandsWholeAtTheUsualFont() = assertHeldTransferNotice(1.0f, lateAtTheEnd = 60)

    @Test fun aHeldTransfersNoticeBelowTheDepartureKeepsItsFirstSentenceAt13() = assertHeldTransferNotice(1.3f, lateAtTheEnd = 60)

    /** The line under the arrival keeps at least 16 dp from "Beenden", so the two never read as one line. */
    private fun assertFootGap(navigation: Navigation, fontScale: Float) {
        showAcross(navigation, fontScale)
        val line = node("navigationRemaining").boundsInRoot
        val control = node("stopNavigation").boundsInRoot
        val gap = with(compose.density) { 16.dp.toPx() }
        assertTrue(
            "$fontScale: the line $line ends ${control.left - line.right} px before „Beenden“ $control",
            line.right + gap <= control.left + 1
        )
    }

    @Test fun theFootKeepsItsDistanceWithAnOfferAt13() = assertFootGap(broken(cancelled = true), 1.3f)

    @Test fun theFootKeepsItsDistanceWithAnOfferAtTwiceTheFont() = assertFootGap(broken(cancelled = true), 2.0f)

    @Test fun theFootKeepsItsDistanceWithADelay() = assertFootGap(delayed(), 1.0f)

    /**
     * Twelve minutes late at the end, with the delay's message and a held transfer's notice in the column: the strip never says
     * how much later, the footer does. Its second line „… statt …“ stands whole, or the first row ends with the clock time.
     */
    @Test fun aDelaysStripSaysNoMinutesLaterAcross() {
        showAcross(walkingWithAHeldTransfer(lateAtTheEnd = 720), 1.0f)
        val strip = compose.onAllNodesWithTag("thenManeuver").fetchSemanticsNodes().single()
        val words = strip.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ")
        assertFalse("the strip „$words“ says how much later (${sizes()})", words.contains("später"))
        val countdown = textOf("departureCountdown").layoutInput.text.text
        assertTrue(
            "neither „statt“ below nor the clock beside the countdown: „$words“",
            words.contains("17:08 statt 17:03") || countdown.endsWith("17:08")
        )
        val foot = compose.onAllNodesWithTag("navigationRemaining", useUnmergedTree = true).fetchSemanticsNodes().single()
        val said = foot.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
        assertTrue("the footer „$said“ says how much later", said.contains("später"))
    }

    private val onTime = connection.legs.map { leg ->
        val delay = 0L.takeIf { !leg.onStreet }
        LegTimes(leg.departure, delay, leg.arrival, delay, leg.stops.map { it.arrival })
    }

    /**
     * Across at the usual font, walking to the stop and waiting there, "Danach" fills the room under the stage row with as many
     * whole rows as fit: each shown row whole in the rows' area, and where a step is left out, less room below the last one than
     * a row needs. Before, three rows that did not all fit left the room empty.
     */
    private fun assertLaterRowsFillTheRoom(stage: TransitStage) {
        val navigation = Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = connection,
            transit = TransitProgress(stage, null, at(17, 49), null, onTime, at(16, 58), boarding = onTime[1])
        )
        showAcross(navigation, 1.0f)
        val what = stage::class.simpleName
        val total = stage.laterFrom(connection)?.let { laterSteps(connection, emptyList(), it).size } ?: 0
        // A row left out is measured, not placed.
        val rows = compose.onAllNodesWithTag("laterStep", useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.layoutInfo.isPlaced }.map { it.boundsInRoot }.sortedBy { it.top }
        val area = node("guidanceRows").boundsInRoot
        assertTrue("$what: no row of „Danach“ beside ${sizes()}", rows.isNotEmpty())
        rows.forEach { assertTrue("$what: row $it not whole in $area", it.top >= area.top - 1 && it.bottom <= area.bottom + 1) }
        if (rows.size < total) {
            val tallest = rows.maxOf { it.height }
            assertTrue(
                "$what: ${rows.size} of $total rows, ${area.bottom - rows.last().bottom} px left under them",
                area.bottom - rows.last().bottom < tallest + with(compose.density) { 2.dp.toPx() }
            )
        }
    }

    @Test fun walkingAcrossLaterRowsFillTheRoomRowByRow() = assertLaterRowsFillTheRoom(TransitStage.Walk(0, null, tram12, at(17, 3)))

    @Test fun waitingAcrossLaterRowsFillTheRoomRowByRow() = assertLaterRowsFillTheRoom(TransitStage.Wait(1, tram12, at(17, 3)))

    private companion object {
        /** 411 dp less 24 dp of status bar and 24 dp of navigation bar. */
        val COLUMN_HEIGHT = 363.dp
    }
}
