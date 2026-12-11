package de.quervia.app.guidance

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue

/**
 * What the guidance screen keeps of itself: whether the map follows the rider, whether the course is open, and the heights it
 * measured of its parts, in pixels. Across it also settles, once per column, on the head's size and the message's spacing.
 */
@Stable
internal class GuidanceLayout(following: Boolean = true, timelineOpen: Boolean = false) {
    /** Off once the user moves the map; only "Zur Position" turns it back on, never a timer. */
    var following by mutableStateOf(following)

    /** The course of the connection with "Du bist hier"; the map stays visible above it. */
    var timelineOpen by mutableStateOf(timelineOpen)

    /**
     * The offer whose other connections "Andere" opened, by [OfferView.key]; a new offer starts with them shut. Kept by key, not as
     * a flag reset on a new offer, because the message leaves and re-enters the composition as the screen settles its layout.
     */
    private var othersOf by mutableStateOf<String?>(null)

    fun othersOpen(offer: OfferView) = othersOf == offer.key

    fun toggleOthers(offer: OfferView) {
        othersOf = if (othersOpen(offer)) null else offer.key
    }

    fun closeOthers() {
        othersOf = null
    }

    /** Taps on "Zur Position" without a position; "Gerade kein Standort." stands while it is above 0. */
    var noPosition by mutableIntStateOf(0)

    /** The step at the top; with [foot] the camera keeps the rider in the map between them. */
    var head by mutableIntStateOf(0)

    /** Where the head's first line of words ends, from its top: across, a head that scrolls keeps this much in view. */
    var headLead by mutableIntStateOf(0)

    /** Where the head's large line ends, from its top: what a head that scrolls keeps at least where the first row needs more. */
    var headLarge by mutableIntStateOf(0)

    /** The bar at the bottom with arrival and controls. */
    var foot by mutableIntStateOf(0)

    /** Upright, head and rows over the map; the open course stops below them. */
    var overlay by mutableIntStateOf(0)

    /** Across, the rows between head and foot; with [stops] it gives the room the stops in the vehicle may take. */
    var rows by mutableIntStateOf(0)

    /** The stops in the vehicle, across one below the other within [rows]. */
    var stops by mutableIntStateOf(0)

    /** Across, the steps after the stage ("Danach") as shown within [rows]; 0 where they gave way to the stops. */
    var later by mutableIntStateOf(0)

    /** Across, the departure strip's second line as shown within [rows]; 0 where it gave way to the stops and the rest. */
    var detail by mutableIntStateOf(0)

    /** The first row, the departure or what comes then: across it gives way whole or stands whole. */
    var firstRow by mutableIntStateOf(0)

    /** Across, the message below the rows, which never gives way. */
    var message by mutableIntStateOf(0)

    /** Of [message], the held transfer's notice that moved there from the first row as the rows gave way; 0 where it did not. */
    var notice by mutableIntStateOf(0)

    /** Of [firstRow], the held transfer's notice, as last measured there. */
    var rowNotice by mutableIntStateOf(0)

    /** The top of the open course: its title and "Andere Verbindungen", which must stand whole above the course. */
    var sheetTop by mutableIntStateOf(0)

    private var column by mutableStateOf<Any?>(null)
    private var uprightHeadFor by mutableStateOf<Any?>(null)
    private var compactMessageFor by mutableStateOf<Any?>(null)
    private var squeezedFor by mutableStateOf<Any?>(null)
    private var offerDrops by mutableIntStateOf(0)
    private var droppedOf by mutableStateOf<Any?>(null)
    private var largeFont by mutableStateOf(false)
    private var keepToHead by mutableStateOf(true)

    /** The message's measured height at each step of [OfferGiveWay] this column and offer took, tightened. */
    private val messageAt = mutableMapOf<Int, Int>()

    /** The message across measured [height] high, composed at give-way [step] with its spacing tightened or not ([compact]). */
    fun measuredMessage(height: Int, step: Int, compact: Boolean) {
        message = height
        if (compact) messageAt[step] = height
    }

    /**
     * Across, where the rows gave way to a message with a held transfer's notice in it: the notice keeps its first sentence and,
     * with a delay, both tighten, so the departure has a chance to come back.
     */
    val squeezed get() = column != null && squeezedFor == column

    /** Across, where the message would be cut short in this column, its spacing tightens. */
    val compactMessage get() = column != null && compactMessageFor == column

    /** Across, where an offer stands cut short even with tight spacing, how many steps of [OfferGiveWay] the column has taken. */
    val offerDropped get() = if (compactMessage) offerDrops else 0

    /** What the column has given up for the offer so far. */
    val giveWay get() = OfferGiveWay.at(offerDropped, largeFont, keepToHead)

    /**
     * Whether head and message have given up all they can in this column: the head its larger size, the message its spacing
     * and, an [offer], its lines.
     */
    fun messageSettled() = !largerHead && compactMessage && offerDrops >= OfferGiveWay.steps(largeFont)

    /** Across, the head is a size larger, unless in this column (its height and the font size) that leaves the rows too little room. */
    val largerHead get() = column == null || uprightHeadFor != column

    /**
     * Settles head and message for the column [key] after a layout with [fit]: the head only ever goes from larger to upright size
     * and the message only ever tightens and drops lines, once per column, so the sizes never take turns. The lines dropped
     * belong to the [offer] (its key) as well: a new offer starts whole. Where the head cannot take "Bleib in …" ([keepToHead]
     * false), that line stays and the first drop leaves out "an … · … später" at once. Above font scale 1.3 ([largeFont]) the
     * steps are those [OfferGiveWay] sets for it.
     */
    fun settle(key: Any, fit: ColumnFit, offer: Any? = null, keepToHead: Boolean = true, largeFont: Boolean = false) {
        val measured = head > 0 && foot > 0
        this.keepToHead = keepToHead
        this.largeFont = largeFont
        when {
            column != key -> {
                column = key
                startOver(offer)
            }
            droppedOf != offer -> startOver(offer)
            measured -> settleMeasured(key, fit)
        }
    }

    private fun startOver(offer: Any?) {
        droppedOf = offer
        offerDrops = 0
        messageAt.clear()
    }

    private fun settleMeasured(key: Any, fit: ColumnFit) {
        when {
            (fit.short || fit.messageShown && fit.messageCut) && largerHead -> uprightHeadFor = key
            fit.rowsGiveWay && notice > 0 && !squeezed -> squeezedFor = key
            !fit.messageShown -> Unit
            !compactMessage && fit.messageCut -> compactMessageFor = key
            fit.messageCut -> giveWayFurther()
            compactMessage -> takeBack(fit.room + message)
        }
    }

    /**
     * Takes back the last step where the message, as measured at the step before, fits in [free] pixels again: a step dropped
     * while the head was still larger, or before the rows gave way, comes back once there is room. Only a step that changed
     * the message's own lines comes back; head and foot keep what they gave up, so the column does not take turns.
     */
    private fun takeBack(free: Int) {
        if (offerDrops == 0) return
        val first = OfferGiveWay.firstStep(largeFont, keepToHead)
        val previous = if (offerDrops == first) 0 else offerDrops - 1
        val before = messageAt[previous] ?: return
        val now = OfferGiveWay.at(offerDrops, largeFont, keepToHead)
        val then = OfferGiveWay.at(previous, largeFont, keepToHead)
        val sameAround = now.copy(costDropped = false, factsDropped = false, walkMayGo = false) ==
            then.copy(costDropped = false, factsDropped = false, walkMayGo = false)
        if (sameAround && before <= free) offerDrops = previous
    }

    private fun giveWayFurther() {
        val steps = OfferGiveWay.steps(largeFont)
        if (offerDrops < steps) offerDrops = if (offerDrops == 0) OfferGiveWay.firstStep(largeFont, keepToHead) else offerDrops + 1
    }

    companion object {
        /** Following and the open course survive a new activity; the measurements are taken again. */
        val saver = Saver<GuidanceLayout, List<Boolean>>(
            save = { listOf(it.following, it.timelineOpen) },
            restore = { GuidanceLayout(it[0], it[1]) }
        )
    }
}

/**
 * The column of the guidance across, [total] pixels high: [least] is about one row, [course] what the open course needs below its
 * top to show "Du bist hier" and the step after it.
 * From the top: head, rows, message, foot, in the order they stand upright. Head, message with its buttons, the band, arrival and
 * "Beenden" always stay in view: where the height does not hold everything, the rows give way, the stops in the vehicle first,
 * and with a message the first row as a whole. No row is left half in view.
 */
internal class ColumnSpace(private val total: Int, private val least: Float, private val course: Float) {
    fun fit(layout: GuidanceLayout, ride: Boolean, hasMessage: Boolean, offer: Boolean = false): ColumnFit {
        val messageShown = hasMessage && !layout.timelineOpen
        // The first row at its least: without the strip's second line, which gives way before the row does.
        val firstRow = if (ride) (least * 2).toInt() else (layout.firstRow - layout.detail).takeIf { it > 0 } ?: least.toInt()
        // The notice in the message is the first row's own: with the rows back it stands there, as short as it is now. In the
        // vehicle the first row counts at its least, without a notice.
        val rowsNeed = if (ride) firstRow else firstRow - layout.rowNotice + if (layout.notice > 0) layout.notice else layout.rowNotice
        // The message's height stays measured after it leaves; only a message shown counts.
        val shownMessage = if (messageShown) minOf(layout.message, (total - layout.head - layout.foot).coerceAtLeast(0)) else 0
        val room = total - layout.head - layout.foot - shownMessage
        val messageCut = layout.head + layout.foot + layout.message > total
        // Where not even the first row fits between head and foot, e.g. at twice the font size, or a message stands cut short
        // with the head at its smaller size and all the message can give up given up, the head scrolls with the rows above the
        // message rather than the band or the message giving way.
        return ColumnFit(
            messageShown = messageShown,
            offerShown = offer && messageShown,
            // The notice in the message is the first row's own: the rows come back where they fit with it back in them.
            rowsGiveWay = messageShown && room + layout.notice < rowsNeed,
            room = room,
            // The open course needs its top whole and room below it for where the rider is and what comes next. Where the rows
            // leave less, it takes the head's place as well, its top fixed and its course scrolling.
            pinned = layout.timelineOpen && room < layout.sheetTop + course,
            tight = !layout.timelineOpen &&
                if (messageShown) {
                    messageCut && layout.messageSettled()
                } else {
                    room < maxOf(firstRow, least.toInt())
                },
            short = room < least * 2,
            messageCut = messageCut
        )
    }
}

/**
 * How the column shares its height: whether the message (an offer: [offerShown]) stands below the rows, whether the rows give
 * way to it, and the [room] left to them. [pinned]: the open course's top with where the rider is and the step after it does not
 * fit below the head, so the course takes the whole column above the foot. [tight]: not even the first row fits, so the head
 * scrolls with the rows above the message, or the message stands cut short however settled, so it is measured before the head.
 * [short]: less than about two rows, so the head first gives up its larger size. [messageCut]: the message is cut short.
 */
internal data class ColumnFit(
    val messageShown: Boolean,
    val offerShown: Boolean,
    val rowsGiveWay: Boolean,
    val room: Int,
    val pinned: Boolean,
    val tight: Boolean,
    val short: Boolean,
    val messageCut: Boolean
)
