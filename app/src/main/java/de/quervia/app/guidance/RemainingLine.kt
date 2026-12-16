package de.quervia.app.guidance

/**
 * What may stand below the arrival, longest first: the whole phrase, then its short form, which keeps what matters most ("statt
 * 10:54" of an offer, the delay of a late trip). Where the layout is short only the short form.
 */
internal fun GuidanceFoot.remainingChoices(short: Boolean): List<String> =
    listOfNotNull(remaining.takeUnless { short }, remainingShort ?: remaining).distinct()
