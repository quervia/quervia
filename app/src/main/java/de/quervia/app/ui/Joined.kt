package de.quervia.app.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints

/**
 * The joint between the parts of a row of facts („Köln Neumarkt · Gleis 2 · 10:27“). Texts are composed with it and shown with
 * [JoinedText], which drops it where the line wraps.
 */
internal const val SEP = " ·\u00A0"

/** Every way a dot joint is written: with plain or no-break spaces around it. */
private val JOINT = Regex("""[ \u00A0]·[ \u00A0]""")

private val SPACE = Regex(" ")

/** A part with at most this many words is never broken inside. */
private const val WHOLE_WORDS = 3

/**
 * [text] with a line break in place of each joint where the line must wrap, so that no line begins or ends with „·“: parts are
 * set greedily, a part of up to three words („dein Ziel“, „2 Min. Fußweg“) stays on one line, a longer part may wrap between its
 * words. A line is what [fits] accepts; a part that does not fit alone stands on lines of its own.
 */
internal fun breakJoined(text: AnnotatedString, fits: (AnnotatedString) -> Boolean): AnnotatedString {
    val parts = splitAt(text, JOINT).filter { it.second.text.isNotBlank() }
    if (parts.size < 2 || fits(text)) return text
    // Each piece with the glue that joins it to the one before, as the text had it (styles included): the joint between parts,
    // a space between the words of a long part.
    val pieces = parts.flatMapIndexed { index, (joint, part) ->
        val words = splitAt(part, SPACE)
        val glue = if (index == 0) AnnotatedString("") else joint
        if (words.size <= WHOLE_WORDS) listOf(glue to part) else listOf(glue to words.first().second) + words.drop(1)
    }
    val lines = mutableListOf<AnnotatedString>()
    var line: AnnotatedString? = null
    for ((glue, piece) in pieces) {
        val current = line
        line = if (current == null) {
            piece
        } else {
            (current + glue + piece).takeIf(fits) ?: piece.also { lines += current }
        }
    }
    line?.let { lines += it }
    return buildAnnotatedString {
        lines.forEachIndexed { index, shown ->
            if (index > 0) append('\n')
            append(shown)
        }
    }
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
 * show their rows of facts through it, so no screen sets the dot at a line's edge. Until the first layout knows the width it
 * shows [text] as it is. Its semantic text stays [text], with every dot.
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
    onTextLayout: (TextLayoutResult) -> Unit = {}
) {
    val measurer = rememberTextMeasurer()
    var room by remember { mutableIntStateOf(Constraints.Infinity) }
    val laid = style.merge(fontWeight = fontWeight, textDecoration = textDecoration)
    val shown = remember(text, laid, room, measurer) {
        if (room == Constraints.Infinity) {
            text
        } else {
            breakJoined(text) { measurer.measure(it, laid, constraints = Constraints(maxWidth = room)).lineCount == 1 }
        }
    }
    Text(
        shown,
        // Applied after the text's own semantics: tests and screen readers get the parts as composed, whatever the width.
        modifier = if (shown == text) modifier else modifier.semantics { this.text = text },
        style = laid,
        color = color,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = {
            room = it.layoutInput.constraints.maxWidth
            onTextLayout(it)
        }
    )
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
    onTextLayout: (TextLayoutResult) -> Unit = {}
) = JoinedText(AnnotatedString(text), modifier, style, color, fontWeight, textAlign, textDecoration, maxLines, overflow, onTextLayout)
