package de.quervia.app.guidance

import de.quervia.app.ui.SEP

/**
 * What may stand below the arrival, longest first: the whole phrase, then its short form, which keeps what matters most ("statt
 * 10:54" of an offer, the delay of a late trip), then that form without its last parts ("noch 23 Min." without the distance by car).
 * Where the layout is short only the short form and its shortenings. A part is never broken: "noch" stays with its number.
 */
internal fun GuidanceFoot.remainingChoices(short: Boolean): List<String> {
    val parts = (remainingShort ?: remaining)?.split(SEP).orEmpty()
    val shortened = (parts.size downTo 1).map { parts.take(it).joinToString(SEP) }
    return (listOfNotNull(remaining.takeUnless { short }) + shortened).distinct()
}
