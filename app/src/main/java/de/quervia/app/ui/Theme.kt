package de.quervia.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import de.quervia.app.R

/**
 * The colours of the network-diagram look: map grey, white surfaces and ink. There is no brand accent; [accent] is the ink
 * that controls are drawn in. Colour is left to what runs (line colours), the stop sign and states ([live], [warn], [transfer]).
 */
@Immutable
internal data class Palette(
    val dark: Boolean,
    val ground: Color,
    val surface: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val onAccent: Color,
    val line: Color,
    /** The outline of a surface that floats over the map; layers are told apart by tone and this edge, not by shadows. */
    val edge: Color,
    /**
     * The edge of a control: fields of the mode switch and the saved destinations, buttons with an edge, input fields. At least
     * 3:1 against [surface], unlike [edge] and [line], which only structure surfaces and lists and stay quiet.
     */
    val control: Color,
    val track: Color,
    /** Only the dot that marks live data in the list; never text: a state is said by sign and word. */
    val liveDot: Color,
    val warn: Color,
    val warnSurface: Color,
    val transfer: Color,
    val transferSurface: Color,
    val walk: Color,
    val banner: Color,
    /** The outline and strike of a line's pill on a dark head ([banner] or a line colour), where [control] would vanish. */
    val onBannerOutline: Color,
    /** The warning sign of a break in the head, on the banner; nowhere else. */
    val alarmOnBanner: Color,
    /** On the map, what the rider has travelled and rides that are done or cancelled. */
    val ridden: Color
) {
    // A fixed colour on a control with an edge overrides Material's disabled colours, so one that cannot be pressed picks its own.
    /** The edge of a control with an edge: faint while it cannot be pressed. */
    fun edgeOf(enabled: Boolean): Color = if (enabled) control else line

    /** The label of a control with an edge: in the edge's grey while it cannot be pressed. */
    fun labelOf(enabled: Boolean): Color = if (enabled) text else control
}

private val Light = Palette(
    dark = false, ground = Color(0xffefefeb), surface = Color.White, text = Color(0xff111418), muted = Color(0xff5a6068),
    accent = Color(
        0xff111418
    ),
    onAccent = Color.White, line = Color(0xffe0e1dd), edge = Color(0xffc3c6c1), control = Color(0xff81868d), track = Color(0xffeeefeb),
    liveDot = Color(0xff0a6b35), warn = Color(0xffb42318), warnSurface = Color(0xfffbeceb),
    transfer = Color(0xff8a4b00), transferSurface = Color(0xfffff1dc), walk = Color(0xff8e9399), banner = Color(0xff111418),
    onBannerOutline = Color(0xff8b929a),
    alarmOnBanner = Color(0xffff8a7a),
    ridden = Color(0xff9a9fa5)
)

private val Dark = Palette(
    dark = true, ground = Color(0xff101316), surface = Color(0xff20252b), text = Color(0xfff1f2f3), muted = Color(0xffa3a9b0),
    accent = Color(
        0xfff1f2f3
    ),
    onAccent = Color(
        0xff101316
    ),
    line = Color(0xff363c44), edge = Color(0xff4a515b), control = Color(0xff6f7680), track = Color(0xff171b1f),
    liveDot = Color(0xff6fd49a), warn = Color(0xffff8a7a), warnSurface = Color(0xff3a2220),
    transfer = Color(0xfff5b25a), transferSurface = Color(0xff33281a), walk = Color(0xff7d848c), banner = Color(0xff2c323a),
    onBannerOutline = Color(0xff8b929a),
    alarmOnBanner = Color(0xffff8a7a),
    ridden = Color(0xff6f7680)
)

private val LocalPalette = staticCompositionLocalOf { Light }

/** The palette the app uses in the light or dark design; tests compare drawn colours against it. */
internal fun paletteFor(dark: Boolean) = if (dark) Dark else Light

/** [content] drawn with [palette] in place of the design's own, as for what lies behind the rider. */
@Composable
internal fun WithPalette(palette: Palette, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPalette provides palette, content = content)
}

internal object Quervia {
    val colors: Palette
        @Composable @ReadOnlyComposable
        get() = LocalPalette.current

    /** The type steps of DESIGN.md; the same in the light and the dark design. */
    val type: TypeSteps get() = TypeSteps
}

/** Barlow (SIL Open Font License, see assets/fonts) ships with the app, so no font is fetched from anyone. */
private val Barlow = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal),
    Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_bold, FontWeight.Bold)
)

/** The narrow bold cut for line numbers, as on the signs of a network diagram. */
internal val LineNumbers = FontFamily(Font(R.font.barlow_semicondensed_bold, FontWeight.Bold))

// Times stand below each other in lists, so figures are tabular everywhere.
private fun TextStyle.quervia() = copy(fontFamily = Barlow, fontFeatureSettings = "tnum", letterSpacing = 0.sp)

private val Type = Typography().run {
    copy(
        displayLarge = displayLarge.quervia(), displayMedium = displayMedium.quervia(), displaySmall = displaySmall.quervia(),
        headlineLarge = headlineLarge.quervia(), headlineMedium = headlineMedium.quervia(), headlineSmall = headlineSmall.quervia(),
        titleLarge = titleLarge.quervia(), titleMedium = titleMedium.quervia(), titleSmall = titleSmall.quervia(),
        // The base style of every Text: with a size given at the call the line height follows that size instead of staying at 24 sp.
        bodyLarge = bodyLarge.quervia().copy(lineHeight = TextUnit.Unspecified),
        bodyMedium = bodyMedium.quervia(), bodySmall = bodySmall.quervia(),
        labelLarge = labelLarge.quervia(), labelMedium = labelMedium.quervia(), labelSmall = labelSmall.quervia()
    )
}

/**
 * The type steps of DESIGN.md (Typography) as named styles: Barlow, tabular figures, no letter spacing, the line height
 * following the size. A part takes its size from here, never as a number of its own. The weight stays with the part where a step
 * comes in several weights (Body is 400 to 600), so a step has none of its own unless DESIGN.md gives it one (Line number).
 * Display is Material's display role; bars, the panel and the mode switch read Material's other roles, which [Type] sets to
 * Barlow as well. The only size set in place is the attribution on the map (10 sp), the exception DESIGN.md names.
 */
internal object TypeSteps {
    /** The one figure that counts now: duration of a route, distance to the turn, "in 4 Min." (36 sp). */
    val display: TextStyle get() = Type.displaySmall

    /** Display in the column across, where it fits in a line (45 sp). */
    val displayWide: TextStyle get() = Type.displayMedium

    /** Arrival in the foot of the guidance (28 sp, lines set close as DESIGN.md gives it). */
    val headline = step(28.sp).copy(lineHeight = 30.sp)

    /** The times in the head of the chosen trip (24 sp). */
    val headlineSmall = step(24.sp)

    /** The name of a place on its panel (22 sp, lines a little closer than the font's own). */
    val placeName = step(22.sp).copy(lineHeight = 26.sp)

    /** Departure and arrival of a connection, the line below the head of the guidance, "Verlauf" (18 sp). */
    val time = step(18.sp)

    /** Labels of the large buttons, "Früher" and "Später", a stop in the line band (16 sp). */
    val title = step(16.sp)

    /** Rows of the guidance, names in the search, the ride in the head of a trip (15 sp). */
    val body = step(15.sp)

    /** The working size for dense things: duration in a row, punctuality, chips, details (14 sp). */
    val bodySmall = step(14.sp)

    /** Notes and warnings below a row, captions of lists (13 sp). */
    val note = step(13.sp)

    /** Sources, timetable state, the smallest notes (12 sp). */
    val label = step(12.sp)

    /** A line's number on its colour: the narrow bold cut of the signs (13 sp). */
    val lineNumber = step(13.sp).copy(fontFamily = LineNumbers, fontWeight = FontWeight.Bold)

    // The base of every Text with only the size set, as a size given at the call did before; no weight, so a control keeps its own.
    private fun step(size: TextUnit) = Type.bodyLarge.copy(fontSize = size, fontWeight = null)
}

/**
 * A step on text inside a Material control (a button's label, a dialog's text): the control keeps its own line height and weight,
 * the step brings family and size.
 */
@Composable
@ReadOnlyComposable
internal fun TextStyle.inControl(): TextStyle = LocalTextStyle.current.merge(this)

@Composable
internal fun QuerviaTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = paletteFor(dark)
    // Every role a Material control reads is set from the palette, so no dialog, chip or picker falls back to Material's violet.
    val scheme = if (dark) {
        darkColorScheme(
            primary = p.accent, onPrimary = p.onAccent,
            primaryContainer = Color(
                0xff363c44
            ),
            onPrimaryContainer = p.text, inversePrimary = Color(0xff111418),
            secondary = p.muted, onSecondary = p.ground, secondaryContainer = Color(0xff363c44), onSecondaryContainer = p.text,
            tertiary = p.accent, onTertiary = p.onAccent, tertiaryContainer = Color(0xff363c44), onTertiaryContainer = p.text,
            background = p.ground, onBackground = p.text, surface = p.surface, onSurface = p.text, surfaceVariant = p.track,
            onSurfaceVariant = p.muted,
            surfaceTint = p.surface, inverseSurface = p.text, inverseOnSurface = p.ground,
            error = p.warn, onError = p.ground, errorContainer = p.warnSurface, onErrorContainer = p.warn,
            outline = p.control, outlineVariant = p.line, scrim = Color.Black,
            surfaceBright = Color(
                0xff2c323a
            ),
            surfaceDim = p.ground, surfaceContainerLowest = Color(0xff0c0f11), surfaceContainerLow = p.track,
            surfaceContainer = p.surface, surfaceContainerHigh = Color(0xff262b32), surfaceContainerHighest = Color(0xff2c323a)
        )
    } else {
        lightColorScheme(
            primary = p.accent, onPrimary = p.onAccent,
            primaryContainer = Color(
                0xffe0e1dd
            ),
            onPrimaryContainer = p.text, inversePrimary = Color(0xfff1f2f3),
            secondary = p.muted, onSecondary = p.surface, secondaryContainer = Color(0xffe0e1dd), onSecondaryContainer = p.text,
            tertiary = p.accent, onTertiary = p.onAccent, tertiaryContainer = Color(0xffe0e1dd), onTertiaryContainer = p.text,
            background = p.ground, onBackground = p.text, surface = p.surface, onSurface = p.text, surfaceVariant = p.track,
            onSurfaceVariant = p.muted,
            surfaceTint = p.surface, inverseSurface = p.text, inverseOnSurface = p.surface,
            error = p.warn, onError = Color.White, errorContainer = p.warnSurface, onErrorContainer = p.warn,
            outline = p.control, outlineVariant = p.line, scrim = Color.Black,
            surfaceBright = p.surface, surfaceDim = p.ground, surfaceContainerLowest = p.surface, surfaceContainerLow = Color(0xfffafaf8),
            surfaceContainer = Color(0xfff6f6f3), surfaceContainerHigh = Color(0xfff6f6f3), surfaceContainerHighest = p.track
        )
    }
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = Type, content = content)
    }
}
