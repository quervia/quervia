package de.quervia.app.guidance

import kotlin.reflect.KClass

/**
 * What the column across gives up, step by step, where head, an open offer and foot do not fit its height; the offer itself
 * never scrolls. The stops in the vehicle under the head have given way before any of this, at every font scale. Up to font
 * scale 1.3 the offer drops its lines from the bottom: below a break first "Bleib in …" ([keepDropped]), which nothing
 * else takes over, as the ride the rider sits in goes on unchanged and the stops under the head name the exit; then
 * "an … · … später" ([costDropped]), which the foot carries, then the walk to the stop where it would take a line of its own
 * ([walkMayGo]), and a held transfer's notice keeps its first sentence; then the band turns compact, but stays; last how the ride
 * runs, where it would take a line of its own or the room of "Alte behalten" ([stateMayGo]), and is only read out. Above 1.3 the
 * design sets this order instead: the head keeps only its first line, the buttons stand side by side in their short forms,
 * the offer keeps only its first line and its departure, the band turns compact, and last the band goes while the offer is
 * open. Its label "Stattdessen" goes at every step where it would wrap the first line. Never given up: the head's first line,
 * the offer's first line and departure, both buttons with their verb, the arrival, and the three controls with sign and word.
 * For another message the order differs: [GiveWayOrder] holds them all.
 */
internal data class OfferGiveWay(
    val keepDropped: Boolean = false,
    val costDropped: Boolean = false,
    val headFirstLineOnly: Boolean = false,
    val buttonsBeside: Boolean = false,
    val factsDropped: Boolean = false,
    val walkMayGo: Boolean = false,
    val stateMayGo: Boolean = false,
    val bandCompact: Boolean = false,
    val bandGone: Boolean = false
) {
    /** Whether "Bleib in …" stands in the offer. */
    val keepShown get() = !keepDropped && !factsDropped

    /** Whether "an … · … später" stands in the offer. */
    val costShown get() = !costDropped && !factsDropped

    companion object {
        val NONE = OfferGiveWay()
    }
}

private typealias GiveUp = OfferGiveWay.() -> OfferGiveWay

/** A step that gives up nothing: the next is decided on sizes measured after the one before. */
private val MEASURE: GiveUp = { this }

/** The order in which the column gives way, one entry of [gives] per step; [firstStep] is the one taken first. */
internal enum class GiveWayOrder(private vararg val gives: GiveUp, val firstStep: Int = 1) {
    /** Up to font scale 1.3 below a break, whose head keeps its reason: "Bleib in …" goes first. */
    DROP_KEEP(
        { copy(keepDropped = true) },
        { copy(costDropped = true) },
        { copy(walkMayGo = true) },
        { copy(bandCompact = true) },
        { copy(stateMayGo = true) }
    ),

    /** Up to 1.3 below another head: the line stays, and the first step leaves out "an … · … später" at once. */
    KEEP_IN_OFFER(
        MEASURE,
        { copy(costDropped = true) },
        { copy(walkMayGo = true) },
        { copy(bandCompact = true) },
        { copy(stateMayGo = true) },
        firstStep = 2
    ),

    /** Above 1.3 for an offer, as the design set it, and for any message below a break, whose pill says which ride is gone. */
    HEAD_LINE_FIRST(
        { copy(headFirstLineOnly = true) },
        { copy(buttonsBeside = true) },
        { copy(factsDropped = true, walkMayGo = true, stateMayGo = true) },
        { copy(bandCompact = true) },
        { copy(bandGone = true) }
    ),

    /** Above 1.3 for another message below another head, whose second line alone says where to go or which ride to take. */
    BAND_FIRST({ copy(bandCompact = true) }, MEASURE, { copy(bandGone = true) }, MEASURE, { copy(headFirstLineOnly = true) });

    val steps get() = gives.size

    /** Above 1.3 the head tightens before any of it is hidden. */
    val tightensHead get() = this == HEAD_LINE_FIRST || this == BAND_FIRST

    fun at(step: Int) = gives.take(step).fold(OfferGiveWay.NONE) { given, give -> given.give() }

    /**
     * What was given up belongs to the [message]: a new offer, or a message of another kind, starts whole. Above font scale 1.3
     * another message also takes the head's second line, so there it starts whole too once the [stage] gives the head other words.
     */
    fun owner(message: GuidanceMessage, stage: TransitStage?): Any = when {
        message is GuidanceMessage.Offer -> message.offer.key
        tightensHead -> GiveWayOwner(message::class, this, stage?.headWords())
        else -> message::class
    }

    companion object {
        fun of(largeFont: Boolean, head: GuidanceTop, message: GuidanceMessage?) = when {
            largeFont && head !is GuidanceTop.Break && message !is GuidanceMessage.Offer -> BAND_FIRST
            largeFont -> HEAD_LINE_FIRST
            head is GuidanceTop.Break -> DROP_KEEP
            else -> KEEP_IN_OFFER
        }
    }
}

private data class GiveWayOwner(val message: KClass<out GuidanceMessage>, val order: GiveWayOrder, val words: HeadWords?)

private data class HeadWords(
    val stage: KClass<out TransitStage>,
    val leg: Int? = null,
    val getOffNext: Boolean = false,
    val exitSoon: Boolean = false
)

private fun TransitStage.headWords() = when (this) {
    is TransitStage.Walk -> HeadWords(this::class, leg)
    is TransitStage.Wait -> HeadWords(this::class, leg)
    is TransitStage.Ride -> HeadWords(this::class, leg, getOffNext, exitSoon)
    TransitStage.Arrived -> HeadWords(this::class)
}
