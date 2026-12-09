package de.quervia.app.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.DisplayMetrics
import androidx.core.graphics.createBitmap
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil

/** The pin of the place the place view shows; with [PLACE_PIN_STOP] for a stop, which carries the stop's H in its head. */
internal const val PLACE_PIN = "place-pin"
internal const val PLACE_PIN_STOP = "place-pin-stop"

/** From the tip to the top of the head, without the edge. */
internal const val PIN_HEIGHT_DP = 35f
private const val PIN_HEAD_DP = 24f

/** The edge around the whole pin, in the map's surface colour. */
internal const val PIN_EDGE_DP = 1.5f
private const val PIN_DOT_DP = 8f
private const val PIN_STOP_DP = 18f

/** The pin's bitmap: the pin and its edge, so the tip lies [PIN_EDGE_DP] above its bottom. */
internal const val PIN_BOX_HEIGHT_DP = PIN_HEIGHT_DP + 2 * PIN_EDGE_DP

/** The centre of the pin's head above its tip. */
internal const val PIN_HEAD_ABOVE_TIP_DP = PIN_HEIGHT_DP - PIN_HEAD_DP / 2

/**
 * A pin in [ink], its tip on the place: a round head [PIN_HEAD_DP] across narrowing to the tip, a [PIN_EDGE_DP] edge in [edge]
 * around it all, and in the middle of the head [inside] (the stop's H), or else a dot in [edge].
 */
internal fun placePin(densityDpi: Int, ink: Int, edge: Int, inside: Bitmap? = null): Bitmap {
    val scale = densityDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()
    val width = PIN_HEAD_DP + 2 * PIN_EDGE_DP
    val bitmap = createBitmap(ceil(width * scale).toInt(), ceil(PIN_BOX_HEIGHT_DP * scale).toInt(), Bitmap.Config.ARGB_8888)
        .apply { density = densityDpi }
    val canvas = Canvas(bitmap)
    val r = PIN_HEAD_DP / 2 * scale
    // On the bitmap's middle, where the map anchors it.
    val cx = bitmap.width / 2f
    val cy = (PIN_EDGE_DP + PIN_HEAD_DP / 2) * scale
    val tip = (PIN_EDGE_DP + PIN_HEIGHT_DP) * scale
    val shape = pinShape(cx, cy, r, tip)
    canvas.drawPath(
        shape,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = edge
            style = Paint.Style.STROKE
            strokeWidth = 2 * PIN_EDGE_DP * scale
            strokeJoin = Paint.Join.ROUND
        }
    )
    canvas.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink })
    if (inside == null) {
        canvas.drawCircle(cx, cy, PIN_DOT_DP / 2 * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = edge })
    } else {
        val half = PIN_STOP_DP / 2 * scale
        canvas.drawBitmap(
            inside,
            null,
            RectF(cx - half, cy - half, cx + half, cy + half),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
    }
    return bitmap
}

/** The stop's H as it stands in the pin's head. */
internal fun pinStopSign(densityDpi: Int, dark: Boolean) = stopSymbol(densityDpi, PIN_STOP_DP, dark)

/** A circle of radius [r] around ([cx], [cy]) with the two lines tangent to it down to the tip at height [tip]. */
private fun pinShape(cx: Float, cy: Float, r: Float, tip: Float): Path {
    val down = tip - cy
    // Angle between straight down and the tangent point, seen from the centre; the canvas counts angles clockwise from east.
    val spread = Math.toDegrees(acos(r / down).toDouble()).toFloat()
    val downAngle = Math.toDegrees(atan2(down.toDouble(), 0.0)).toFloat()
    return Path().apply {
        moveTo(cx, tip)
        arcTo(RectF(cx - r, cy - r, cx + r, cy + r), downAngle + spread, FULL_TURN - 2 * spread)
        close()
    }
}

private const val FULL_TURN = 360f
