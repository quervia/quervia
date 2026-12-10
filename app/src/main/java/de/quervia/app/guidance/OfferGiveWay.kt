package de.quervia.app.guidance

/**
 * What the column across gives up, step by step, where head, an open offer and foot do not fit its height; the offer itself
 * never scrolls. The stops in the vehicle under the head have given way before any of this, at every font scale. Up to font
 * scale 1.3 the offer drops its lines from the bottom: "Bleib in …", which the head of a break then says ([keepInHead]),
 * then "an … · … später" ([costDropped]), which the foot carries, then the walk to the stop where it would take a line of its
 * own ([walkMayGo]), and a held transfer's notice keeps its first sentence; last the band turns compact, but stays. Above 1.3 the
 * design sets this order instead: the head keeps only its first line, the buttons stand side by side in their short forms,
 * the offer keeps only its first line and its departure, the band turns compact, and last the band goes while the offer is
 * open. Its label "Stattdessen" goes at every step where it would wrap the first line. Never given up: the head's first line,
 * the offer's first line and departure, both buttons with their verb, the arrival, and the three controls with sign and word.
 */
internal data class OfferGiveWay(
    val keepInHead: Boolean = false,
    val costDropped: Boolean = false,
    val headFirstLineOnly: Boolean = false,
    val buttonsBeside: Boolean = false,
    val factsDropped: Boolean = false,
    val walkMayGo: Boolean = false,
    val bandCompact: Boolean = false,
    val bandGone: Boolean = false
) {
    /** Whether "Bleib in …" stands in the offer. */
    val keepShown get() = !keepInHead && !factsDropped

    /** Whether "an … · … später" stands in the offer. */
    val costShown get() = !costDropped && !factsDropped

    companion object {
        val NONE = OfferGiveWay()

        /** How many steps there are to give up, above font scale 1.3 ([largeFont]) or up to it. */
        fun steps(largeFont: Boolean) = if (largeFont) LARGE_FONT_STEPS else SMALL_FONT_STEPS

        /**
         * What is given up after [step] steps. Up to 1.3, where the head cannot say "Bleib in …" ([keepToHead] false), the line
         * stays and the first step leaves out "an … · … später" at once (the caller counts that step as both).
         */
        fun at(step: Int, largeFont: Boolean, keepToHead: Boolean) = if (largeFont) {
            OfferGiveWay(
                headFirstLineOnly = step >= HEAD_FIRST_LINE,
                buttonsBeside = step >= BUTTONS_BESIDE,
                factsDropped = step >= FACTS,
                walkMayGo = step >= FACTS,
                bandCompact = step >= BAND_COMPACT,
                bandGone = step >= BAND_GONE
            )
        } else {
            OfferGiveWay(
                keepInHead = keepToHead && step >= 1,
                costDropped = step >= SMALL_FONT_COST,
                walkMayGo = step >= SMALL_FONT_WALK,
                bandCompact = step >= SMALL_FONT_STEPS
            )
        }

        private const val HEAD_FIRST_LINE = 1
        private const val BUTTONS_BESIDE = 2
        private const val FACTS = 3
        private const val BAND_COMPACT = 4
        private const val BAND_GONE = 5
        private const val LARGE_FONT_STEPS = BAND_GONE
        private const val SMALL_FONT_COST = 2
        private const val SMALL_FONT_WALK = 3
        private const val SMALL_FONT_STEPS = 4

        /** Up to 1.3, where the head cannot take "Bleib in …", the first step drops the cost line at once. */
        fun firstStep(largeFont: Boolean, keepToHead: Boolean) = if (!largeFont && !keepToHead) SMALL_FONT_COST else 1
    }
}
