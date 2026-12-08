package de.quervia.app.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.DisplayMetrics
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withRotation
import de.quervia.app.transit.PillLook

/** The map's images are drawn at the screen's density, so one dp of a symbol is one dp on the map. */
private fun scaleOf(densityDpi: Int) = densityDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()

private fun bitmap(densityDpi: Int, widthDp: Float, heightDp: Float): Bitmap {
    val scale = scaleOf(densityDpi)
    return createBitmap((widthDp * scale).toInt().coerceAtLeast(1), (heightDp * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        .apply { density = densityDpi }
}

/**
 * One dot of a walk and the gap to the next as a line pattern: a round dot of [WALK_DOT_DP] across, [WALK_STEP_DP] from centre to
 * centre, so walking is dotted without a dash array.
 */
internal fun walkDot(densityDpi: Int, color: Int): Bitmap = bitmap(densityDpi, WALK_STEP_DP, WALK_DOT_DP).also {
    val scale = scaleOf(densityDpi)
    val r = WALK_DOT_DP * scale / 2
    Canvas(it).drawCircle(r, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
}

/**
 * The vehicle while the rider is on board: a disc of 12 dp radius in the line's [fill] with a 2.5 dp ring in [halo] and a
 * chevron in the line's [content] colour pointing north; the map turns it to the direction of travel.
 */
internal fun vehicleMark(densityDpi: Int, fill: Int, content: Int, halo: Int): Bitmap {
    val size = 2 * (VEHICLE_RADIUS_DP + VEHICLE_HALO_DP)
    return bitmap(densityDpi, size, size).also {
        val scale = scaleOf(densityDpi)
        val canvas = Canvas(it)
        val c = size * scale / 2
        canvas.drawCircle(c, c, c, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = halo })
        canvas.drawCircle(c, c, VEHICLE_RADIUS_DP * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        canvas.translate(c, c)
        canvas.scale(scale, scale)
        val chevron = PathParser().parsePathString(CHEVRON_PATH).toPath().asAndroidPath()
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = content })
    }
}

/** How a pill is put on the map: the [halo] ring around it and the [typeface] of line numbers. */
internal data class PillInk(val halo: Int, val typeface: Typeface?)

/**
 * A line's pill on the map as the list draws it ([look]), [scale] times its size, with a ring of the [ink]'s halo around it so
 * it stays apart from the line it stands on.
 */
internal fun pillMark(densityDpi: Int, label: String, look: PillLook, ink: PillInk, scale: Float = 1f): Bitmap {
    val dp = scaleOf(densityDpi) * scale
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ink.typeface
        textSize = PILL_TEXT_DP * dp
        textAlign = Paint.Align.CENTER
    }
    val ring = PILL_HALO_DP * dp
    val width = maxOf(PILL_MIN_WIDTH_DP * dp, text.measureText(label) + 2 * PILL_PADDING_DP * dp)
    // A slash runs past both ends of the pill: the image is wide enough to hold it.
    val extra = if (look.slash != null) PILL_SLASH_OVER_DP * dp else 0f
    val bitmap = createBitmap((width + 2 * ring + 2 * extra).toInt(), (PILL_HEIGHT_DP * dp + 2 * ring).toInt(), Bitmap.Config.ARGB_8888)
        .apply { density = densityDpi }
    val canvas = Canvas(bitmap)
    val box = RectF(ring + extra, ring, ring + extra + width, ring + PILL_HEIGHT_DP * dp)
    canvas.drawPillShape(box, ring, look, ink.halo, dp)
    look.slash?.let { canvas.drawSlash(box, it.toArgb(), dp) }
    val baseline = box.centerY() - (text.descent() + text.ascent()) / 2
    look.halo?.let { color ->
        val stroke = Paint(text).apply {
            this.color = color.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = PILL_NUMBER_HALO_DP * dp
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawText(label, box.centerX(), baseline, stroke)
    }
    canvas.drawText(label, box.centerX(), baseline, text.apply { color = look.number.toArgb() })
    return bitmap
}

private fun Canvas.drawPillShape(box: RectF, ring: Float, look: PillLook, halo: Int, dp: Float) {
    val radius = box.height() / 2
    drawRoundRect(
        RectF(box.left - ring, box.top - ring, box.right + ring, box.bottom + ring),
        radius + ring,
        radius + ring,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = halo }
    )
    look.fill?.let { drawRoundRect(box, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = it.toArgb() }) }
    val outline = look.outline ?: return
    val stroke = look.outlineWidth.value * dp
    val inner = RectF(box.left + stroke / 2, box.top + stroke / 2, box.right - stroke / 2, box.bottom - stroke / 2)
    drawRoundRect(
        inner,
        radius - stroke / 2,
        radius - stroke / 2,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = outline.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = stroke
            if (look.dashed) pathEffect = DashPathEffect(floatArrayOf(PILL_DASH_DP * dp, PILL_GAP_DP * dp), 0f)
        }
    )
}

/** The slash of a cancelled pill, anticlockwise and past both ends of the pill, behind the number. */
private fun Canvas.drawSlash(box: RectF, color: Int, dp: Float) {
    withRotation(-PILL_SLASH_DEGREES, box.centerX(), box.centerY()) {
        val half = PILL_SLASH_DP * dp / 2
        drawLine(
            box.centerX() - half,
            box.centerY(),
            box.centerX() + half,
            box.centerY(),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                strokeWidth = PILL_SLASH_WIDTH_DP * dp
                strokeCap = Paint.Cap.ROUND
            }
        )
    }
}

/** The vehicle's chevron in dp around the disc's centre, pointing north. */
private const val CHEVRON_PATH = "M0 -8 L4.8 5.2 L0 2 L-4.8 5.2 Z"
private const val PILL_DASH_DP = 4f
private const val PILL_GAP_DP = 3f
private const val PILL_SLASH_WIDTH_DP = 2f
internal const val WALK_DOT_DP = 4.4f
private const val WALK_STEP_DP = 8.5f
private const val VEHICLE_RADIUS_DP = 12f
private const val VEHICLE_HALO_DP = 2.5f
private const val PILL_TEXT_DP = 13f
private const val PILL_HEIGHT_DP = 20f
private const val PILL_MIN_WIDTH_DP = 30f
private const val PILL_PADDING_DP = 6f
private const val PILL_HALO_DP = 2f
private const val PILL_SLASH_DP = 46f
private const val PILL_SLASH_OVER_DP = 8f
private const val PILL_SLASH_DEGREES = 24f
private const val PILL_NUMBER_HALO_DP = 3f
