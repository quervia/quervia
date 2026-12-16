package de.quervia.app.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrain
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The joint between the parts of a row of facts („Köln Neumarkt · Gleis 2 · 10:27“). Texts are composed with it and shown with
 * [JoinedText], which drops it where the line wraps.
 */
internal const val SEP = " ·\u00A0"

/** Every way a dot joint is written: with plain or no-break spaces around it. */
private val JOINT = Regex("""[ \u00A0]·[ \u00A0]""")

private val SPACE = Regex(" ")

/** A part with at most this many words is not broken inside while it fits a line of its own. */
private const val WHOLE_WORDS = 3

/** A slash between two words, as in „Köln Dom/Hbf“: no line may break after it. */
private val SLASH = Regex("""/(?=\S)""")

/** Holds the slash to the word after it, where a line would otherwise break (U+2060 WORD JOINER, drawn as nothing). */
private const val WORD_JOINER = "\u2060"

/** [text] with no line break allowed after a slash inside a name: „Köln Dom/Hbf“ wraps before „Köln“ or „Dom/Hbf“, never inside. */
internal fun keepSlashed(text: AnnotatedString): AnnotatedString {
    val parts = splitAt(text, SLASH)
    if (parts.size < 2) return text
    return parts.fold(AnnotatedString("")) { joined, (slash, part) ->
        if (slash.isEmpty()) joined + part else joined + slash + AnnotatedString(WORD_JOINER) + part
    }
}

/** The space before a short last word of a name or a part („Herler Str.“, „Bonn Hbf“): before the text's end or a joint. */
private val SHORT_TAIL = Regex(""" (?=[^\s·]{1,4}(?:$|[ \u00A0]·))""")

/**
 * [text] with no line break before a last word of up to four characters: „Richtung Köln Buchheim Herler Str.“ wraps before
 * „Herler“, never leaving „Str.“ alone on a line. Every part of a row of facts ends so, the dot after it not counted.
 */
internal fun keepTail(text: String): String = text.replace(SHORT_TAIL, NBSP_TEXT)

/** [keepTail] with the styles of [text] kept: each space it holds becomes one no-break space in its place. */
internal fun keepTail(text: AnnotatedString): AnnotatedString =
    keepTail(text.text).takeIf { it != text.text }?.let { AnnotatedString(it, text.spanStyles, text.paragraphStyles) } ?: text

private const val NBSP_TEXT = "\u00A0"

/**
 * [text] with a line break in place of each joint where the line must wrap, so that no line begins or ends with „·“: parts are
 * set greedily, a part of up to three words („dein Ziel“, „2 Min. Fußweg“) stays on one line, a longer part, or a short one that
 * does not fit a line, may wrap between its words. A line is what [fits] accepts; a word that does not fit alone stands on lines
 * of its own.
 */
internal fun breakJoined(text: AnnotatedString, fits: (AnnotatedString) -> Boolean): AnnotatedString {
    val parts = splitAt(text, JOINT).filter { it.second.text.isNotBlank() }
    if (parts.size < 2 || fits(text)) return text
    // Each piece with the glue that joins it to the one before, as the text had it (styles included): the joint between parts,
    // a space between the words of a long part. A short part is split into its words only where it does not fit a line of its own.
    val pieces = ArrayDeque(
        parts.flatMapIndexed { index, (joint, part) ->
            val words = splitAt(part, SPACE)
            val glue = if (index == 0) AnnotatedString("") else joint
            if (words.size <= WHOLE_WORDS) listOf(glue to part) else listOf(glue to words.first().second) + words.drop(1)
        }
    )
    val lines = setGreedily(pieces, fits)
    return buildAnnotatedString {
        lines.forEachIndexed { index, shown ->
            if (index > 0) append('\n')
            append(shown)
        }
    }
}

/** The [pieces] set greedily into the lines [fits] accepts; a short part that fits no line of its own is set word by word. */
private fun setGreedily(
    pieces: ArrayDeque<Pair<AnnotatedString, AnnotatedString>>,
    fits: (AnnotatedString) -> Boolean
): List<AnnotatedString> {
    val lines = mutableListOf<AnnotatedString>()
    var line: AnnotatedString? = null
    while (pieces.isNotEmpty()) {
        val (glue, piece) = pieces.removeFirst()
        val joined = line?.let { (it + glue + piece).takeIf(fits) }
        val words = if (joined == null) splitAt(piece, SPACE) else emptyList()
        when {
            joined != null -> line = joined
            words.size > 1 && !fits(piece) -> pieces.addAll(0, listOf(glue to words.first().second) + words.drop(1))
            else -> {
                line?.let { lines += it }
                line = piece
            }
        }
    }
    line?.let { lines += it }
    return lines
}

/** [text] cut at each match of [at]: every piece with the match before it (empty for the first). */
private fun splitAt(text: AnnotatedString, at: Regex): List<Pair<AnnotatedString, AnnotatedString>> {
    val parts = mutableListOf<Pair<AnnotatedString, AnnotatedString>>()
    var joint = AnnotatedString("")
    var start = 0
    at.findAll(text.text).forEach {
        parts += joint to text.subSequence(start, it.range.first)
        joint = text.subSequence(it.range.first, it.range.last + 1)
        start = it.range.last + 1
    }
    parts += joint to text.subSequence(start, text.length)
    return parts
}

/**
 * A text whose parts are joined by „·“ ([SEP]), laid out by [breakJoined] for the width it gets: heads, cards and the timeline
 * show their rows of facts through it, so no screen sets the dot at a line's edge or breaks a name after its slash
 * ([keepSlashed]). The breaks are chosen in the measure pass, so
 * no frame shows the text unbroken and a parent reading its size gets the broken height. Its semantic text stays [text], with
 * every dot; its layout result is the one drawn. [spare] is a last part joined on only where it takes no line of its own; its
 * semantic text joins it with [spareJoint].
 */
@Composable
internal fun JoinedText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    textDecoration: TextDecoration? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    spare: AnnotatedString? = null,
    spareJoint: String = SEP,
    onTextLayout: (TextLayoutResult) -> Unit = {}
) {
    val measurer = rememberTextMeasurer()
    val ink = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val laid = style.merge(
        color = ink,
        fontWeight = fontWeight,
        textDecoration = textDecoration,
        textAlign = textAlign ?: TextAlign.Unspecified
    )
    val latestLayout = rememberUpdatedState(onTextLayout)
    val shown = remember { mutableStateOf<TextLayoutResult?>(null) }
    val withSpare = remember { mutableStateOf(false) }
    val policy = remember(text, spare, laid, maxLines, overflow, measurer) {
        val measure: MeasureText = { part, lines, within, density, direction ->
            measurer.measure(part, laid, overflow, maxLines = lines, constraints = within, layoutDirection = direction, density = density)
        }
        val kept = Drawn(keepSlashed(keepTail(text)), spare?.let { keepSlashed(keepTail(it)) })
        val loose = Drawn(keepSlashed(text), spare?.let(::keepSlashed))
        JoinedMeasure(kept, loose, maxLines, measure) {
            shown.value = it
            val drawn = it.layoutInput.text.text
            withSpare.value = listOfNotNull(kept.spare, loose.spare).any { s -> drawn.endsWith(s.text) }
            latestLayout.value(it)
        }
    }
    Layout(
        modifier = modifier
            .semantics {
                this.text = if (withSpare.value && spare != null) text + AnnotatedString(spareJoint) + spare else text
                getTextLayoutResult { results ->
                    shown.value?.let { results += it } != null
                }
            }.drawBehind {
                val layout = shown.value ?: return@drawBehind
                if (layout.hasVisualOverflow && overflow != TextOverflow.Visible) {
                    clipRect { drawText(layout) }
                } else {
                    drawText(layout)
                }
            },
        measurePolicy = policy
    )
}

/** Whether a line ends inside a word: neither side of the break is a space, a line feed or a hyphen. */
private fun TextLayoutResult.splitsAWord(): Boolean {
    val shown = layoutInput.text.text
    return (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end in 1 until shown.length && listOf(shown[end - 1], shown[end]).none { it.isWhitespace() || it == '-' }
    }
}

/** Lays out a text with the given line limit and constraints. */
private typealias MeasureText = (AnnotatedString, Int, Constraints, Density, LayoutDirection) -> TextLayoutResult

/** A text as drawn and its spare part. */
private class Drawn(val text: AnnotatedString, val spare: AnnotatedString?)

/**
 * Measures the [kept] text broken at its joints for the width given; keeps the layout for drawing and semantics. Where a short last
 * word held to the one before it ([keepTail]) leaves a word too long for the line, so that it breaks inside, [loose] is laid out.
 */
private class JoinedMeasure(
    private val kept: Drawn,
    private val loose: Drawn,
    private val maxLines: Int,
    private val measureText: MeasureText,
    private val laidOut: (TextLayoutResult) -> Unit
) : MeasurePolicy {
    private fun Density.layout(
        width: Int,
        direction: LayoutDirection,
        final: Constraints = Constraints(maxWidth = width)
    ): TextLayoutResult {
        val held = layout(kept, width, direction, final)
        return if (held.splitsAWord()) layout(loose, width, direction, final) else held
    }

    private fun Density.layout(drawn: Drawn, width: Int, direction: LayoutDirection, final: Constraints): TextLayoutResult {
        val (text, spare) = drawn.text to drawn.spare
        fun measure(it: AnnotatedString, lines: Int = maxLines, within: Constraints = Constraints(maxWidth = width)) =
            measureText(it, lines, within, this, direction)
        fun broken(it: AnnotatedString) =
            if (width == Constraints.Infinity) it else breakJoined(it) { line -> measure(line, Int.MAX_VALUE).lineCount == 1 }
        val alone = broken(text)
        val shown = spare?.let { broken(text + AnnotatedString(SEP) + it) }
            ?.takeIf { measure(it, Int.MAX_VALUE).lineCount <= measure(alone, Int.MAX_VALUE).lineCount }
        return measure(shown ?: alone, within = final)
    }

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val result = layout(constraints.maxWidth, layoutDirection, constraints)
        laidOut(result)
        val size = constraints.constrain(result.size)
        return layout(
            size.width,
            size.height,
            mapOf(FirstBaseline to result.firstBaseline.roundToInt(), LastBaseline to result.lastBaseline.roundToInt())
        ) {
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        ceil(layout(Constraints.Infinity, layoutDirection).multiParagraph.intrinsics.maxIntrinsicWidth).toInt()

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        ceil(layout(Constraints.Infinity, layoutDirection).multiParagraph.intrinsics.minIntrinsicWidth).toInt()

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        layout(width, layoutDirection).size.height

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        layout(width, layoutDirection).size.height
}

@Composable
internal fun JoinedText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    textDecoration: TextDecoration? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    spare: String? = null,
    spareJoint: String = SEP,
    onTextLayout: (TextLayoutResult) -> Unit = {}
) = JoinedText(
    AnnotatedString(text),
    modifier,
    style,
    color,
    fontWeight,
    textAlign,
    textDecoration,
    maxLines,
    overflow,
    spare?.let(::AnnotatedString),
    spareJoint,
    onTextLayout
)
