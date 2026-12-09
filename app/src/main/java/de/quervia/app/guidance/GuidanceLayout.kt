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

    /** The line band above the controls in the foot, which gives way across where a message needs the room. */
    var band by mutableIntStateOf(0)

    /** Across, the message fixed below the head. */
    var message by mutableIntStateOf(0)

    /** The time of arrival and the controls in the foot, which always stay. */
    var controls by mutableIntStateOf(0)

    /** The buttons of an offer or of nothing found, at the top of the foot, which always stay. */
    var buttons by mutableIntStateOf(0)

    /** The top of the open course: its title and "Andere Verbindungen", which must stand whole above the course. */
    var sheetTop by mutableIntStateOf(0)

    private var column by mutableStateOf<Any?>(null)
    private var uprightHeadFor by mutableStateOf<Any?>(null)
    private var compactMessageFor by mutableStateOf<Any?>(null)

    /** Across, where the message would be cut short in this column, its spacing tightens. */
    val compactMessage get() = column != null && compactMessageFor == column

    /** Across, the head is a size larger, unless in this column (its height and the font size) that leaves the rows too little room. */
    val largerHead get() = column == null || uprightHeadFor != column

    /**
     * Settles head and message for the column [key] after a layout with [fit]: the head only ever goes from larger to upright size
     * and the message only ever tightens, once per column, so the sizes never take turns.
     */
    fun settle(key: Any, fit: ColumnFit) {
        val measured = head > 0 && foot > 0
        when {
            column != key -> column = key
            !measured -> Unit
            fit.short && largerHead -> uprightHeadFor = key
            fit.messageShown && !compactMessage && fit.messageCut -> compactMessageFor = key
        }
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
 * The column of the guidance across, [total] pixels high: [least] is about one row, [hairline] the line above the foot, [course]
 * what the open course needs below its top to show "Du bist hier" and the step after it.
 * Head, message with its buttons, arrival and "Beenden" always stay in view; where the height does not hold everything, the band
 * above the controls gives way where that lets the first row (the departure) stand whole, also without a message (at large
 * fonts); else, with a message, that row gives way and the band stays where it fits. No row is left half in view.
 */
internal class ColumnSpace(private val total: Int, private val least: Float, private val hairline: Int, private val course: Float) {
    fun fit(layout: GuidanceLayout, ride: Boolean, hasMessage: Boolean): ColumnFit {
        val messageShown = hasMessage && !layout.timelineOpen
        val bareFoot = layout.controls + layout.buttons + hairline
        // The first row at its least: without the strip's second line, which gives way before the row does.
        val firstRow = if (ride) (least * 2).toInt() else (layout.firstRow - layout.detail).takeIf { it > 0 } ?: least.toInt()
        // The message's height stays measured after it leaves; only a message shown counts.
        val fixed = layout.head + (if (messageShown) layout.message else 0) + bareFoot
        // With or without a message: the open course stands in the rows' place, else the first row must stand whole.
        val band = layout.timelineOpen ||
            fixed + layout.band + firstRow <= total ||
            (fixed + firstRow > total && fixed + layout.band <= total)
        val shownMessage = if (messageShown) minOf(layout.message, (total - layout.head - layout.foot).coerceAtLeast(0)) else 0
        val room = total - layout.head - layout.foot - shownMessage
        val courseCut = layout.timelineOpen && room < layout.sheetTop + course
        val tight = tight(layout, room, hasMessage, courseCut)
        return ColumnFit(
            messageShown = messageShown,
            band = band,
            rowsGiveWay = messageShown && fixed + (if (band) layout.band else 0) + firstRow > total,
            room = room,
            // The open course needs its top whole and room below it for where the rider is and what comes next. Where the rows
            // leave less, it takes the head's place as well, its top fixed and its course scrolling.
            pinned = courseCut && !tight,
            tight = tight,
            short = room < least * 2,
            messageCut = layout.head + layout.foot + layout.message > total
        )
    }

    /** Less than about a row, e.g. at twice the font size, or not a row of the [courseCut] course even in the head's place. */
    private fun tight(layout: GuidanceLayout, room: Int, hasMessage: Boolean, courseCut: Boolean) =
        (!hasMessage && room < least) || (courseCut && total - layout.foot - layout.sheetTop < least)
}

/**
 * How the column shares its height: whether the message stands below the head, whether the band stays in the foot, whether the
 * rows give way to the message, and the [room] left to them. [pinned]: the open course's top with where the rider is and the step
 * after it does not fit below the head, so the course takes the whole column above the foot. [tight]: less than about a row, or
 * not even a row of the course without the head, so the head scrolls with the rows.
 * [short]: less than about two rows, so the head first gives up its larger size. [messageCut]: the message is cut short.
 */
internal data class ColumnFit(
    val messageShown: Boolean,
    val band: Boolean,
    val rowsGiveWay: Boolean,
    val room: Int,
    val pinned: Boolean,
    val tight: Boolean,
    val short: Boolean,
    val messageCut: Boolean
)
