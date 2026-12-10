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
 * Above 1.3 with another message below a stage's head, whose second line alone names the stop to walk to or the direction and
 * platform of the ride, the band goes first and that line last. [GiveWayOrder] holds these orders.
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
    }
}

/** The order in which the column gives way: how many [steps] there are, and which one is taken first. */
internal enum class GiveWayOrder(val steps: Int, val firstStep: Int = 1) {
    /** Up to font scale 1.3 below a break, whose head takes "Bleib in …". */
    KEEP_TO_HEAD(steps = 4),

    /** Up to 1.3 below another head, which cannot: the line stays, and the first step leaves out "an … · … später" at once. */
    KEEP_IN_OFFER(steps = 4, firstStep = 2),

    /** Above 1.3, as the design set it for an offer. */
    LARGE_FONT(steps = 5),

    /**
     * Above 1.3 below a stage's head with a message that is no offer. A step is decided on the sizes measured before the last one:
     * the empty steps between keep the band and the head's second line from going where the step before already made the room.
     */
    LARGE_FONT_STAGE(steps = 5);

    /** Above 1.3 the head tightens before any of it is hidden. */
    val tightensHead get() = this == LARGE_FONT || this == LARGE_FONT_STAGE

    /** What is given up after [step] steps. */
    @Suppress("MagicNumber") // The steps themselves.
    fun at(step: Int) = when (this) {
        KEEP_TO_HEAD, KEEP_IN_OFFER -> OfferGiveWay(
            keepInHead = this == KEEP_TO_HEAD && step >= 1,
            costDropped = step >= 2,
            walkMayGo = step >= 3,
            bandCompact = step >= 4
        )
        LARGE_FONT -> OfferGiveWay(
            headFirstLineOnly = step >= 1,
            buttonsBeside = step >= 2,
            factsDropped = step >= 3,
            walkMayGo = step >= 3,
            bandCompact = step >= 4,
            bandGone = step >= 5
        )
        LARGE_FONT_STAGE -> OfferGiveWay(bandCompact = step >= 1, bandGone = step >= 3, headFirstLineOnly = step >= 5)
    }

    /**
     * What was given up belongs to the [message]: a new offer, or a message of another kind, starts whole. Above font scale 1.3
     * another message also takes the head's second line, so there a new [stage] starts whole too: its head has other words to show.
     */
    fun owner(message: GuidanceMessage, stage: TransitStage?): Any = when {
        message is GuidanceMessage.Offer -> message.offer.key
        tightensHead -> listOf(message::class, this, stage?.let { it::class })
        else -> message::class
    }

    companion object {
        fun of(largeFont: Boolean, head: GuidanceTop, message: GuidanceMessage?) = when {
            largeFont && head is GuidanceTop.Stage && message !is GuidanceMessage.Offer -> LARGE_FONT_STAGE
            largeFont -> LARGE_FONT
            head is GuidanceTop.Break -> KEEP_TO_HEAD
            else -> KEEP_IN_OFFER
        }
    }
}
