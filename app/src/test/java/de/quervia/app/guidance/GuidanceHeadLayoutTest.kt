package de.quervia.app.guidance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.asColor
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.QuerviaTheme
import de.quervia.app.ui.paletteFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The head and the footer of the guidance at twice the font, upright and across, laid out with the app's fonts: the pill and the
 * sign stand on the first line of their words, a stop's name never breaks after its slash, a break keeps its sign, and the time
 * left never leaves its unit alone on a line.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class GuidanceHeadLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val dom = EbertplatzTransfer.stopB.copy(name = "Köln Dom/Hbf")
    private val toDom = tram12.copy(line = "18", to = dom)
    private val intercity = tram12.copy(mode = "LONG_DISTANCE", line = "IC 35")

    /** On the 18, two stops before „Köln Dom/Hbf“. */
    private fun riding() = navigation(TransitStage.Ride(1, toDom, 2, at(17, 22)), connectionVia(toDom), at(17, 10))

    private fun connectionVia(ride: TransitLeg) =
        connection.copy(legs = connection.legs.take(1) + ride + connection.legs[2].copy(from = dom) + connection.legs.drop(3))

    private fun navigation(stage: TransitStage, trip: TransitConnection, now: java.time.Instant, replan: TransitReplan? = null) =
        Navigation(
            BicycleRoute(listOf(a, b), 2_000.0, 600.0),
            "Slabystr.",
            connection = trip,
            transit = TransitProgress(stage, null, at(17, 49), null, emptyList(), now),
            replan = replan
        )

    /** The [gone] ride (the 12) cancelled while waiting for it, or out of reach, the 16 offered from the same stop. */
    private fun broken(gone: TransitLeg = tram12, cancelled: Boolean = true): Navigation {
        val instead = tram12.copy(line = "16", headsign = "Niehl", departure = at(17, 20), arrival = at(17, 39), trip = "nv:t5")
        val later = TransitConnection(at(17, 12), at(18, 0), listOf(instead) + connection.legs.drop(2))
        return navigation(
            TransitStage.Wait(1, instead, at(17, 20)),
            later,
            at(17, 10),
            TransitReplan(
                reason = "Tram 12 fällt aus.",
                switched = true,
                options = listOf(later),
                replaced = Replaced(gone, cancelled = cancelled, why = null, arrival = at(17, 49), trips = setOf("nv:t1"))
            )
        )
    }

    private fun show(navigation: Navigation, wide: Boolean, fontScale: Float = 2.0f) {
        val layout = GuidanceLayout()
        val actions = GuidanceActions({}, {}, {}, {}, {}, NavigationSession())
        compose.setContent {
            val view = guidanceView(navigation, muted = false, notificationsOff = false, now = at(17, 10))
            val screen = GuidanceScreen(navigation, view, at(17, 10), wide = wide, layout, actions)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                QuerviaTheme(dark = false) {
                    if (wide) {
                        Box(Modifier.width(COLUMN_WIDTH).height(COLUMN_HEIGHT)) {
                            BoxWithConstraints { GuidanceColumn(screen, constraints.maxHeight) }
                        }
                    } else {
                        Column(Modifier.width(UPRIGHT_WIDTH)) {
                            StepHead(screen, larger = false)
                            FootBar(screen)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun nodes(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()

    private fun node(tag: String) = nodes(tag).single()

    private fun textOf(node: SemanticsNode): TextLayoutResult {
        val layout = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
        return layout.single()
    }

    private fun lines(text: TextLayoutResult) = (0 until text.lineCount).map {
        text.layoutInput.text.text.substring(text.getLineStart(it), text.getLineEnd(it)).trim()
    }

    /** The middle of the first line of [tag]'s words, from the top of the screen. */
    private fun firstLineCentre(tag: String): Float {
        val words = node(tag)
        val text = textOf(words)
        return words.positionInRoot.y + (text.getLineTop(0) + text.getLineBottom(0)) / 2
    }

    /** Every node within the head that TalkBack reads as [spoken]. */
    private fun inHead(spoken: String): List<SemanticsNode> {
        val head = node("maneuver").boundsInRoot
        return compose.onAllNodes(
            androidx.compose.ui.test.SemanticsMatcher("says $spoken") {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { said -> said.startsWith(spoken) } == true
            },
            useUnmergedTree = true
        ).fetchSemanticsNodes().filter { it.boundsInRoot.width > 0 && head.contains(it.boundsInRoot.center) }
    }

    private fun assertOnFirstLine(what: String, beside: SemanticsNode, words: String) {
        val centre = beside.boundsInRoot.center.y
        val line = firstLineCentre(words)
        assertEquals("$what: centre $centre, first line of $words at $line", line, centre, 1.5f)
    }

    private fun assertRidingHead(wide: Boolean) {
        show(riding(), wide)
        val where = if (wide) "across" else "upright"
        val shown = lines(textOf(node("maneuverText")))
        assertTrue("$where: the line does not wrap here, so it proves nothing: $shown", shown.size > 1)
        assertOnFirstLine("$where: the pill", inHead(lineOf(toDom)).single(), "maneuverText")
        shown.forEach { assertFalse("$where: „$it“ breaks the name after its slash: $shown", it.endsWith("/")) }
        assertTrue("$where: „Dom/Hbf“ broken: $shown", shown.any { "Dom/⁠Hbf" in it || "Dom/Hbf" in it })
        val left = lines(textOf(node("navigationRemaining")))
        left.forEach { assertFalse("$where: a unit alone on a line of $left", it in UNITS) }
        assertTrue("$where: $left", left.any { "Min." in it && it.any(Char::isDigit) })
    }

    @Config(qualifiers = UPRIGHT)
    @Test
    fun uprightThePillStandsOnTheFirstLineAndTheNameStaysWhole() = assertRidingHead(wide = false)

    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    @Test
    fun acrossThePillStandsOnTheFirstLineAndTheNameStaysWhole() = assertRidingHead(wide = true)

    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    @Test
    fun acrossABreakKeepsItsSignBesideItsFirstLine() {
        show(broken(), wide = true)
        val sign = inHead("Warnung").single()
        assertOnFirstLine("the sign", sign, "maneuverDistance")
        assertOnFirstLine("the pill", inHead(lineOf(tram12)).single(), "maneuverDistance")
    }

    @Config(qualifiers = UPRIGHT)
    @Test
    fun uprightABreakKeepsItsSignBesideItsFirstLine() {
        show(broken(), wide = false)
        assertOnFirstLine("the sign", inHead("Warnung").single(), "maneuverDistance")
    }

    /**
     * "⚠ IC 35 schaffst du nicht": at the usual font the words step down until they stand on one line beside sign and pill,
     * never "nicht" alone below; at twice the font they may wrap, but nothing is cut.
     */
    @Config(qualifiers = UPRIGHT)
    @Test
    fun uprightABreaksWordsStandOnOneLineAtTheUsualFont() {
        show(broken(intercity, cancelled = false), wide = false, fontScale = 1.0f)
        val words = textOf(node("maneuverDistance"))
        assertEquals(listOf("schaffst du nicht"), lines(words))
        assertTrue("no smaller than 24 sp: ${words.layoutInput.style.fontSize}", words.layoutInput.style.fontSize.value >= 24f)
    }

    /**
     * At font scale 1.3 "schaffst du nicht" does not fit beside sign and pill: it moves whole to the line below them, never
     * "schaffst du" beside them and "nicht" alone below.
     */
    @Config(qualifiers = UPRIGHT)
    @Test
    fun uprightABreaksPhraseMovesWholeBelowSignAndPill() {
        show(broken(intercity, cancelled = false), wide = false, fontScale = 1.3f)
        val words = node("maneuverDistance")
        assertEquals(listOf("schaffst du nicht"), lines(textOf(words)))
        val sign = inHead("Warnung").single().boundsInRoot
        val pill = inHead(lineOf(intercity)).single().boundsInRoot
        assertTrue("below the sign: ${words.boundsInRoot} / $sign", words.boundsInRoot.top >= sign.bottom - 1f)
        assertTrue("below the pill: ${words.boundsInRoot} / $pill", words.boundsInRoot.top >= pill.bottom - 1f)
    }

    @Config(qualifiers = UPRIGHT)
    @Test
    fun uprightABreaksWordsWrapWholeAtTwiceTheFont() {
        show(broken(intercity, cancelled = false), wide = false)
        val large = textOf(node("maneuverDistance"))
        assertEquals("schaffst du nicht", lines(large).joinToString(" "))
        assertFalse("cut", large.hasVisualOverflow)
    }

    @Test fun waitingAtTheStopTheHeadIsInkAndOnlyTheRideColoursIt() {
        val waiting = guidanceView(
            navigation(TransitStage.Wait(1, tram12, at(17, 3)), connection, at(17, 1)),
            muted = false,
            notificationsOff = false,
            now = at(17, 1)
        ).head
        val ridingHead = guidanceView(riding(), muted = false, notificationsOff = false, now = at(17, 10)).head
        for (dark in listOf(false, true)) {
            val palette = paletteFor(dark)
            assertEquals("dark $dark: waiting", palette.banner, headTint(waiting, palette).background)
            val line = toDom.lineColors().asHead(dark).background.asColor()
            assertEquals("dark $dark: riding", line, headTint(ridingHead, palette).background)
            assertNotEquals(palette.banner, line)
        }
    }

    private companion object {
        val COLUMN_HEIGHT = 363.dp
        val UPRIGHT_WIDTH = 411.dp
        val UNITS = setOf("Min.", "Std.", "km", "m", "Halte")
        const val UPRIGHT = "w411dp-h914dp-port-420dpi"
    }
}
