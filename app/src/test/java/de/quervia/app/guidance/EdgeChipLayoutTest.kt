package de.quervia.app.guidance

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import de.quervia.app.JvmApplication
import de.quervia.app.PHONE_ACROSS
import de.quervia.app.assertLayoutWhole
import de.quervia.app.data.MapPoint
import de.quervia.app.setFontScale
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.QuerviaTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where the chip at the map's edge stands in every frame, measured with the real fonts; the map itself does not run on the JVM. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_ACROSS)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class EdgeChipLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var chip by mutableStateOf<EdgeChipView?>(null)
    private lateinit var area: EdgeArea

    @Test fun atNormalFontTheChipStandsOnTheMapFromItsFirstFrame() = checkFirstFrame("1.0")

    @Test fun atOneAndAHalfTimesTheFontTheChipStandsOnTheMapFromItsFirstFrame() = checkFirstFrame("1.5")

    @Test fun atTwiceTheFontTheChipStandsOnTheMapFromItsFirstFrame() = checkFirstFrame("2.0")

    /** At twice the font size this chip is wider than the map: it is left out, and never shows for a moment before that. */
    @Test fun aChipWiderThanTheMapNeverShows() {
        setFontScale("2.0")
        showMap()
        offer("Müngersdorf Technologiepark")
        repeat(FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("frame $it", null, shown())
        }
    }

    @Test fun afterAChipTooWideAShorterOneShows() {
        setFontScale("2.0")
        showMap()
        offer("Müngersdorf Technologiepark")
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        offer("Zollstockgürtel")
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertTrue("no chip", shown() != null)
    }

    private fun checkFirstFrame(font: String) {
        setFontScale(font)
        showMap()
        offer("Zollstockgürtel")
        val frames = (0 until FRAMES).mapNotNull {
            compose.mainClock.advanceTimeByFrame()
            shown()
        }
        assertTrue("no chip", frames.isNotEmpty())
        val free = Rect(area.margin, area.top + area.margin, area.width - area.margin, area.height - area.bottom - area.margin)
        frames.forEachIndexed { i, at ->
            assertTrue(
                "frame $i: $at outside the free map $free",
                at.left >= free.left - 1 && at.top >= free.top - 1 && at.right <= free.right + 1 && at.bottom <= free.bottom + 1
            )
            assertEquals("frame $i moved", frames.last(), at)
        }
        assertLayoutWhole(compose.activity)
    }

    /** Offers a ride from [stop], and has Compose know of it before the next frame. */
    private fun offer(stop: String) = compose.runOnUiThread {
        chip = chipFrom(stop)
        Snapshot.sendApplyNotifications()
    }

    /** The map beside the column across, edge to edge as in the app, the stop below its lower edge; no frame runs by itself. */
    private fun showMap() {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            val bars = WindowInsets.systemBars
            val density = LocalDensity.current
            QuerviaTheme {
                BoxWithConstraints(Modifier.fillMaxSize().padding(start = COLUMN_WIDTH)) {
                    val width = constraints.maxWidth.toFloat()
                    val height = constraints.maxHeight.toFloat()
                    val margin = with(density) { 12.dp.toPx() }
                    area = EdgeArea(width, height, bars.getTop(density).toFloat(), bars.getBottom(density).toFloat(), margin)
                    chip?.let { PlacedChip(it, Offset(width * .4f, height * 1.4f), area, emptyList()) }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    /** The whole chip on the map as laid out, also past the map's edge; null while it does not stand on the map. */
    private fun shown(): Rect? {
        val node = compose.onAllNodesWithTag("offerChip").fetchSemanticsNodes().singleOrNull()?.takeIf { it.layoutInfo.isPlaced }
        val mapLeft = compose.onRoot().fetchSemanticsNode().size.width - area.width
        return node?.run { Rect(positionInRoot - Offset(mapLeft, 0f), size.toSize()) }
    }

    private fun chipFrom(stop: String): EdgeChipView {
        val at = MapPoint(50.9050, 6.9440)
        val leaves = Instant.parse("2026-11-18T07:13:00Z")
        val ride = TransitLeg(
            "TRAM", "16", null, null, "Niehl", TransitStop(stop, "1", "nv:a"), TransitStop("Ebertplatz", null, "nv:b"),
            leaves, leaves.plusSeconds(1_140), 6_000.0, listOf(at, MapPoint(50.9510, 6.9594))
        )
        return EdgeChipView(ride, at, "ab $stop", "5\u00A0Min. zu Fuß")
    }

    private companion object {
        /** More than the chip took to settle. */
        const val FRAMES = 5
    }
}
