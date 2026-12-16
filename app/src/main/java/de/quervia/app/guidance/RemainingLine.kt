package de.quervia.app.guidance

import de.quervia.app.ui.SEP

/** The parts of the phrase below the arrival, each unbreakable: "noch" never stands apart from its number. */
internal fun remainingParts(phrase: String) = phrase.split(SEP).map { it.replace(' ', NBSP) }

/** The most parts of [phrase] from its start that [fits] one line, joined; null where not even the first does. */
internal fun remainingFitting(phrase: String, fits: (String) -> Boolean): String? {
    val parts = remainingParts(phrase)
    return (parts.size downTo 1).asSequence().map { parts.take(it).joinToString(SEP) }.firstOrNull(fits)
}
