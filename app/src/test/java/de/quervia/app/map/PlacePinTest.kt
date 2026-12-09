package de.quervia.app.map

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.toColorInt
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlacePinTest {
    private val dpi = 420
    private val scale = dpi / 160f
    private val ink = "#111418".toColorInt()
    private val surface = Color.WHITE

    /** Where the head's centre lies in the bitmap, in pixels. */
    private fun head(pin: Bitmap) = pin.width / 2f to (PIN_EDGE_DP + PIN_HEIGHT_DP - PIN_HEAD_ABOVE_TIP_DP) * scale

    /** The middle of the pixels of [color] within [reach] dp of the head's centre. */
    private fun middleOf(pin: Bitmap, color: Int, reach: Float): Pair<Float, Float> {
        val (cx, cy) = head(pin)
        var sx = 0.0
        var sy = 0.0
        var n = 0
        for (y in 0 until pin.height) {
            for (x in 0 until pin.width) {
                val near = abs(x + .5f - cx) <= reach * scale && abs(y + .5f - cy) <= reach * scale
                if (near && close(pin.getPixel(x, y), color)) {
                    sx += x + .5
                    sy += y + .5
                    n++
                }
            }
        }
        assertTrue("keine Pixel der Farbe im Kopf", n > 0)
        return (sx / n).toFloat() to (sy / n).toFloat()
    }

    private fun close(a: Int, b: Int) = Color.alpha(a) == 255 &&
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b)) < 30

    @Test fun thePinStandsOnItsTipAndIsAsLargeAsDrawn() {
        val pin = placePin(dpi, ink, surface)
        assertEquals(((24f + 2 * PIN_EDGE_DP) * scale).toInt(), pin.width)
        assertEquals((PIN_BOX_HEIGHT_DP * scale).toInt(), pin.height)
        // The tip: ink in the middle column just above the edge, nothing beside it at that height.
        val tipRow = ((PIN_EDGE_DP + PIN_HEIGHT_DP) * scale).toInt() - 2
        assertTrue(Color.alpha(pin.getPixel(pin.width / 2, tipRow)) > 0)
        assertEquals(0, Color.alpha(pin.getPixel(2, tipRow)))
    }

    @Test fun thePlaceDotSitsInTheMiddleOfTheHead() {
        val pin = placePin(dpi, ink, surface)
        val (x, y) = middleOf(pin, surface, reach = 6f)
        val (cx, cy) = head(pin)
        assertEquals(cx, x, .5f)
        assertEquals(cy, y, .5f)
    }

    @Test fun theStopsHSitsInTheMiddleOfTheHead() {
        val pin = placePin(dpi, ink, surface, pinStopSign(dpi, dark = false))
        val (x, y) = middleOf(pin, STOP_DISC.toColorInt(), reach = 10f)
        val (cx, cy) = head(pin)
        assertEquals(cx, x, .5f)
        assertEquals(cy, y, .5f)
    }
}
