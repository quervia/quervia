package de.quervia.app.guidance

import de.quervia.app.transit.TransitLeg
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class GuidanceLayoutTest {
    // A column of 1000 px: head 300, foot 200 with its band, rows of 50 px; the open course needs two of them below its top.
    private fun measured(message: Int = 0, firstRow: Int = 0) = GuidanceLayout().apply {
        head = 300
        foot = 200
        this.message = message
        this.firstRow = firstRow
    }

    private val space = ColumnSpace(total = 1000, least = 50f, course = 100f)

    @Test fun theHeldTransfersNoticeInTheMessageCountsOnceForTheRowsComingBack() {
        // 1000 - 300 - 200: the first row of 300 with its notice of 100 and a message of 200 just fit.
        val shown = measured(message = 200, firstRow = 300).apply { rowNotice = 100 }
        assertFalse(space.fit(shown, ride = false, hasMessage = true).rowsGiveWay)
        // Given way, the notice stands in the message: the same heights must bring the rows back.
        val givenWay = measured(message = 300, firstRow = 300).apply {
            rowNotice = 100
            notice = 100
        }
        assertFalse(space.fit(givenWay, ride = false, hasMessage = true).rowsGiveWay)
        assertTrue(space.fit(measured(message = 300, firstRow = 300), ride = false, hasMessage = true).rowsGiveWay)
    }

    @Test fun theRowsComeBackWithTheNoticeAsShortAsItIsInTheMessage() {
        // The first row of 300 was measured with a notice of 100; in the message the notice now takes 40, its first sentence.
        val layout = measured(message = 300, firstRow = 300).apply {
            rowNotice = 100
            notice = 40
        }
        // 1000 - 300 - 200 - 300 = 200 for the rows, plus the notice's 40 leaving the message: the departure's 200 and 40 fit.
        assertFalse(space.fit(layout, ride = false, hasMessage = true).rowsGiveWay)
        // A departure of 260 measured with that notice of 100: with the notice of 40 it needs 300, more than the 240 left.
        layout.firstRow = 360
        assertTrue(space.fit(layout, ride = false, hasMessage = true).rowsGiveWay)
        // In the vehicle the first row counts at its least, whatever the notice.
        assertFalse(space.fit(layout, ride = true, hasMessage = true).rowsGiveWay)
    }

    @Test fun withoutAMessageTheRowsGetWhatHeadAndFootLeave() {
        val fit = space.fit(measured(), ride = false, hasMessage = false)
        assertFalse(fit.messageShown)
        assertFalse(fit.rowsGiveWay)
        assertEquals(500, fit.room)
        assertFalse(fit.tight)
        assertFalse(fit.short)
    }

    @Test fun aMessageTakesItsHeightFromTheRowsAndNeverMoreThanIsLeft() {
        assertEquals(300, space.fit(measured(message = 200), ride = false, hasMessage = true).room)
        val tall = space.fit(measured(message = 900), ride = false, hasMessage = true)
        assertEquals(0, tall.room)
        assertTrue(tall.messageCut)
        assertFalse("with a message the head stays until it has settled", tall.tight)
        assertTrue(tall.short)
    }

    @Test fun aMessageThatFitsLeavesTheRowsInPlace() {
        val fit = space.fit(measured(message = 200, firstRow = 60), ride = false, hasMessage = true)
        assertTrue(fit.messageShown)
        assertFalse(fit.rowsGiveWay)
        assertFalse(fit.messageCut)
    }

    @Test fun withTheCourseOpenTheMessageStepsAside() {
        val layout = measured(message = 200).apply { timelineOpen = true }
        val fit = space.fit(layout, ride = false, hasMessage = true)
        assertFalse(fit.messageShown)
        assertEquals(500, fit.room)
    }

    @Test fun whereTheFirstRowDoesNotFitBesideTheMessageItGivesWayNotTheMessageOrTheBand() {
        // Head 300 + message 450 + foot 200 = 950: a first row of 60 does not fit in the 50 left, and gives way whole.
        val fit = space.fit(measured(message = 450, firstRow = 60), ride = false, hasMessage = true)
        assertTrue(fit.rowsGiveWay)
        assertEquals(50, fit.room)
        assertFalse(fit.messageCut)
        // In a vehicle the first row counts two rows: 300 + 400 + 200 leaves 100, just enough.
        assertFalse(space.fit(measured(message = 400), ride = true, hasMessage = true).rowsGiveWay)
        assertTrue(space.fit(measured(message = 450), ride = true, hasMessage = true).rowsGiveWay)
    }

    @Test fun lessThanARowLetsTheHeadScrollWithTheRows() {
        val fit = ColumnSpace(total = 540, least = 50f, course = 100f).fit(measured(), ride = false, hasMessage = false)
        assertEquals(40, fit.room)
        assertTrue(fit.tight)
    }

    @Test fun withoutAMessageAFirstRowTallerThanItsRoomLetsTheHeadScrollWithIt() {
        // 1000 - 300 - 200 leaves 500: a strip of 520 does not fit, e.g. at twice the font size; the band stays in the foot.
        assertTrue(space.fit(measured(firstRow = 520), ride = false, hasMessage = false).tight)
        assertFalse(space.fit(measured(firstRow = 500), ride = false, hasMessage = false).tight)
        // The strip's second line gives way first.
        assertFalse(space.fit(measured(firstRow = 520).apply { detail = 60 }, ride = false, hasMessage = false).tight)
    }

    @Test fun theOpenCourseStaysBelowTheHeadWhereItsTopAndTwoRowsFit() {
        // Rows get 1000 - 300 - 200 = 500 px: a top of 380 leaves the course its two rows of 50.
        val fits = measured().apply {
            timelineOpen = true
            sheetTop = 380
        }
        val fit = space.fit(fits, ride = true, hasMessage = false)
        assertFalse(fit.pinned)
        assertFalse(fit.tight)
    }

    @Test fun theOpenCourseTakesTheHeadsPlaceWhereItsTopLeavesNoRoomForWhereTheRiderIs() {
        // Across at the usual font the title and "Andere Verbindungen" fit below the head, but "Du bist hier" and the step after
        // it would not: 500 - 420 = 80 px. The course takes the column, its top fixed.
        val topOnly = measured().apply {
            timelineOpen = true
            sheetTop = 420
        }
        val fit = space.fit(topOnly, ride = true, hasMessage = false)
        assertTrue(fit.pinned)
        assertFalse(fit.tight)
        assertTrue("also with a message, which gives way to the course", space.fit(topOnly, ride = true, hasMessage = true).pinned)
        val withRoom = ColumnSpace(total = 1000, least = 50f, course = 80f)
        assertFalse("where the course needs less, the head stays", withRoom.fit(topOnly, ride = true, hasMessage = false).pinned)
        assertFalse(
            "closed, the course's top does not count",
            space.fit(measured().apply { sheetTop = 420 }, ride = true, hasMessage = false).pinned
        )
    }

    @Test fun theOpenCourseKeepsItsTopFixedEvenWhereTheWholeColumnLeavesItLessThanARow() {
        // A top of 760 px leaves 1000 - 200 - 760 = 40 px: the head never scrolls with the course, whose top stays.
        val large = measured().apply {
            timelineOpen = true
            sheetTop = 760
        }
        val fit = space.fit(large, ride = true, hasMessage = false)
        assertTrue(fit.pinned)
        assertFalse(fit.tight)
    }

    @Test fun aColumnSettlesOnTheUprightHeadOnceAndKeepsIt() {
        val layout = measured()
        val short = ColumnSpace(total = 580, least = 50f, course = 100f).fit(measured(), ride = false, hasMessage = false)
        assertTrue(layout.largerHead)
        layout.settle("column", short)
        assertTrue("the first pass only learns the column", layout.largerHead)
        layout.settle("column", short)
        assertFalse(layout.largerHead)
        layout.settle("column", space.fit(measured(), ride = false, hasMessage = false))
        assertFalse("never back to the larger head in the same column", layout.largerHead)
        layout.settle("other column", short)
        assertTrue(layout.largerHead)
    }

    @Test fun aCutMessageTightensOnceTheHeadIsUpright() {
        val layout = measured(message = 900)
        val fit = space.fit(layout, ride = false, hasMessage = true)
        layout.settle("column", fit)
        layout.settle("column", fit)
        assertFalse(layout.largerHead)
        assertFalse(layout.compactMessage)
        layout.settle("column", fit)
        assertTrue(layout.compactMessage)
    }

    @Test fun aCutOfferThenDropsItsLinesFromTheBottomOneAtATime() {
        val layout = measured(message = 900)
        val fit = space.fit(layout, ride = false, hasMessage = true, offer = true)
        repeat(4) { layout.settle("column", fit) }
        assertTrue(layout.compactMessage)
        assertEquals("first „Bleib in …“", 1, layout.offerDropped)
        layout.settle("column", fit)
        assertEquals("then „an … · … später“", 2, layout.offerDropped)
        layout.settle("column", fit)
        assertEquals("then the walk where it takes a line", 3, layout.offerDropped)
        assertTrue(layout.giveWay.walkMayGo && !layout.giveWay.bandCompact)
        layout.settle("column", fit)
        assertEquals("then the band turns compact", 4, layout.offerDropped)
        assertTrue(layout.giveWay.bandCompact && !layout.giveWay.bandGone)
        repeat(3) { layout.settle("column", fit) }
        assertEquals("never the departure", 4, layout.offerDropped)
        layout.settle("other column", fit)
        assertEquals("a new column starts whole", 0, layout.offerDropped)
    }

    @Test fun aLineDroppedWhileTheHeadWasLargerComesBackOnceThereIsRoomAndStays() {
        // 1000 - 300 - 200 leaves 500: an offer of 560 is cut and gives up "Bleib in …", then the cost line. Each layout measures
        // the message at the step it was composed with.
        val layout = measured(message = 560)
        fun frame(height: Int, step: Int = layout.offerDropped) {
            layout.measuredMessage(height, step, layout.compactMessage)
            layout.settle("column", space.fit(layout, ride = false, hasMessage = true, offer = true), owner = "offer")
        }
        repeat(4) { frame(560) }
        assertEquals("„Bleib in …“ into the head", 1, layout.offerDropped)
        frame(520)
        assertEquals("the cost line as well", 2, layout.offerDropped)
        // Measured at step 1 once more, as composed before the step: it counts for step 1 and takes nothing back.
        layout.measuredMessage(520, 1, compact = true)
        frame(480)
        assertEquals("without room for step 1 the cost line stays away", 2, layout.offerDropped)
        // The head turns smaller (another message left it): the offer as measured at step 1 fits again.
        layout.head = 250
        frame(480)
        assertEquals("the cost line comes back", 1, layout.offerDropped)
        repeat(4) { frame(520) }
        assertEquals("and stays: no turns", 1, layout.offerDropped)
        assertFalse("„Bleib in …“ stays in the head", layout.giveWay.keepShown)
    }

    @Test fun aboveFontScale13ABandThatTurnedCompactForAMessageStaysSoOnceItFits() {
        val layout = measured(message = 560)
        fun frame(height: Int) {
            layout.measuredMessage(height, layout.offerDropped, layout.compactMessage)
            layout.settle("column", space.fit(layout, ride = false, hasMessage = true), owner = "delay", order = GiveWayOrder.BAND_FIRST)
        }
        repeat(7) { frame(560) }
        assertEquals(2, layout.offerDropped)
        assertEquals(OfferGiveWay(bandCompact = true), layout.giveWay)
        // The compact band made the foot smaller: the message as measured a step before fits now.
        layout.foot = 100
        repeat(6) {
            frame(540)
            assertEquals("no turns, the band does not grow back", OfferGiveWay(bandCompact = true), layout.giveWay)
        }
    }

    @Test fun aNewOfferStartsWholeInTheSameColumn() {
        val layout = measured(message = 900)
        val fit = space.fit(layout, ride = false, hasMessage = true, offer = true)
        repeat(7) { layout.settle("column", fit, owner = "first") }
        assertEquals(4, layout.offerDropped)
        layout.settle("column", fit, owner = "second")
        assertEquals("a new offer starts whole", 0, layout.offerDropped)
        assertTrue("the column's head and spacing stay settled", layout.compactMessage && !layout.largerHead)
    }

    @Test fun whereTheHeadCannotTakeBleibInTheFirstDropLeavesOutTheCostAtOnce() {
        val layout = measured(message = 900)
        val fit = space.fit(layout, ride = false, hasMessage = true, offer = true)
        repeat(4) { layout.settle("column", fit, owner = "offer", order = GiveWayOrder.KEEP_IN_OFFER) }
        assertTrue(layout.compactMessage)
        assertEquals(2, layout.offerDropped)
        assertTrue(layout.giveWay.keepShown && !layout.giveWay.costShown && !layout.giveWay.bandCompact)
    }

    @Test fun withAMessageTheFirstRowCountsWithoutTheStripsSecondLine() {
        // Rows get 1000 - 300 - 200 - 300 = 200 px: a strip of 260 does not fit, without its line of 60 it does.
        val layout = measured(message = 300, firstRow = 260).apply { detail = 60 }
        assertFalse(space.fit(layout, ride = false, hasMessage = true).rowsGiveWay)
        val without = measured(message = 300, firstRow = 260)
        assertTrue(space.fit(without, ride = false, hasMessage = true).rowsGiveWay)
    }

    @Test fun aMessageThatFitsDropsNothingAndOneCutShortGivesWayAsAnOfferDoes() {
        val fitting = measured(message = 200)
        repeat(5) { fitting.settle("column", space.fit(fitting, ride = false, hasMessage = true, offer = true)) }
        assertEquals(0, fitting.offerDropped)
        val delay = measured(message = 900)
        repeat(6) { delay.settle("column", space.fit(delay, ride = false, hasMessage = true)) }
        assertTrue(delay.compactMessage)
        assertTrue("the band and the held transfer's notice give way for a delay as well", delay.offerDropped > 0)
    }

    @Test fun aMessageCutShortAfterAllItCanGiveUpLetsTheHeadScrollWithTheRowsAboveIt() {
        val offer = measured(message = 900)
        fun fit() = space.fit(offer, ride = false, hasMessage = true, offer = true)
        repeat(3) { offer.settle("column", fit()) }
        assertFalse("not before its lines are dropped and the band is compact", fit().tight)
        repeat(4) { offer.settle("column", fit()) }
        assertTrue(fit().tight)
        val delay = measured(message = 900)
        fun delayFit() = space.fit(delay, ride = false, hasMessage = true)
        repeat(3) { delay.settle("column", delayFit()) }
        assertFalse("not before the column gave way for it", delayFit().tight)
        repeat(GiveWayOrder.KEEP_TO_HEAD.steps) { delay.settle("column", delayFit()) }
        assertTrue(delayFit().tight)
        val fitting = measured(message = 200)
        repeat(5) { fitting.settle("column", space.fit(fitting, ride = false, hasMessage = true, offer = true)) }
        assertFalse(space.fit(fitting, ride = false, hasMessage = true, offer = true).tight)
    }

    @Test fun aboveFontScale13TheColumnGivesWayForAnOfferInTheOrderTheDesignSet() {
        val layout = measured(message = 900)
        fun fit() = space.fit(layout, ride = false, hasMessage = true, offer = true)
        fun settle() = layout.settle("column", fit(), owner = "offer", order = GiveWayOrder.HEAD_LINE_FIRST)
        repeat(3) { settle() }
        assertTrue("head upright and spacing tight first", layout.compactMessage && !layout.largerHead)
        assertEquals(OfferGiveWay.NONE, layout.giveWay)
        val steps = generateSequence {
            settle()
            layout.giveWay
        }.take(5).toList()
        assertEquals(OfferGiveWay(headFirstLineOnly = true), steps[0])
        assertEquals(OfferGiveWay(headFirstLineOnly = true, buttonsBeside = true), steps[1])
        assertEquals(OfferGiveWay(headFirstLineOnly = true, buttonsBeside = true, factsDropped = true, walkMayGo = true), steps[2])
        assertTrue("then the band turns compact", steps[3].bandCompact && !steps[3].bandGone)
        assertTrue("last the band goes", steps[4].bandGone)
        assertFalse("the head never takes „Bleib in …“ above 1.3", steps.any { it.keepInHead })
        repeat(3) { settle() }
        assertEquals("nothing more to give up", steps[4], layout.giveWay)
        assertTrue("only then the head scrolls above the offer", fit().tight)
    }

    @Test fun aboveFontScale13EachStepIsTakenOnlyWhileTheOfferStillDoesNotFit() {
        val layout = measured(message = 900)
        fun settle() = layout.settle(
            "column",
            space.fit(layout, ride = false, hasMessage = true, offer = true),
            owner = "offer",
            order = GiveWayOrder.HEAD_LINE_FIRST
        )
        repeat(5) { settle() }
        assertTrue(layout.giveWay.buttonsBeside)
        // The buttons beside each other and the head's single line made it fit: 300 + 450 + 200 < 1000.
        layout.message = 450
        repeat(4) { settle() }
        assertFalse(layout.giveWay.factsDropped)
        assertFalse(layout.giveWay.bandCompact || layout.giveWay.bandGone)
    }

    @Test fun aboveFontScale13AStagesHeadTightensThenTheBandGoesBeforeTheHeadsSecondLine() {
        val layout = measured(message = 900)
        fun settle() = layout.settle(
            "column",
            space.fit(layout, ride = false, hasMessage = true),
            owner = "delay",
            order = GiveWayOrder.BAND_FIRST
        )
        repeat(3) { settle() }
        assertFalse("the upright size is measured first", layout.compactHead || layout.largerHead)
        settle()
        assertTrue("the head tightens first", layout.compactHead && !layout.compactMessage)
        repeat(2) { settle() }
        assertEquals(OfferGiveWay(bandCompact = true), layout.giveWay)
        repeat(2) { settle() }
        assertEquals(OfferGiveWay(bandCompact = true, bandGone = true), layout.giveWay)
        repeat(2) { settle() }
        assertTrue("the line that names the ride last", layout.giveWay.headFirstLineOnly)
    }

    @Test fun aboveFontScale13WhatAMessageTookComesBackOnceTheHeadHasOtherWords() {
        fun owner(stage: TransitStage) = GiveWayOrder.BAND_FIRST.owner(GuidanceMessage.Delay(300), stage)
        val tram = EbertplatzTransfer.tram12
        val arrival = EbertplatzTransfer.at(17, 22)
        val toTheBicycle = TransitStage.Walk(0, null, tram, null)
        assertNotEquals("another walk", owner(toTheBicycle), owner(toTheBicycle.copy(leg = 1)))
        val riding = TransitStage.Ride(1, tram, 3, arrival)
        assertEquals("the stops left change only the first line", owner(riding), owner(riding.copy(stopsLeft = 2)))
        val next = riding.copy(stopsLeft = 1, getOffNext = true)
        assertNotEquals("the exit is next", owner(riding), owner(next))
        assertNotEquals("time to get off", owner(next), owner(next.copy(exitSoon = true)))
    }

    @Test fun upToFontScale13TheHeadNeverTightens() {
        val layout = measured(firstRow = 520)
        repeat(6) { layout.settle("column", space.fit(layout, ride = false, hasMessage = false)) }
        assertFalse(layout.compactHead)
    }

    @Test fun aHeadThatFitsAtItsUprightSizeDoesNotTighten() {
        val layout = measured(firstRow = 520)
        fun settle() = layout.settle("column", space.fit(layout, ride = false, hasMessage = false), order = GiveWayOrder.BAND_FIRST)
        repeat(3) { settle() }
        assertFalse("upright first", layout.largerHead || layout.compactHead)
        layout.head -= 50
        repeat(3) { settle() }
        assertFalse(layout.compactHead)
    }

    @Test fun aHeadTooTallAtItsUprightSizeTightens() {
        val layout = measured(firstRow = 520)
        repeat(4) { layout.settle("column", space.fit(layout, ride = false, hasMessage = false), order = GiveWayOrder.BAND_FIRST) }
        assertTrue(layout.compactHead)
    }

    @Test fun upToFontScale13TheBandAndTheHeadsFirstLineAlwaysStay() {
        val layout = measured(message = 900)
        repeat(10) {
            layout.settle("column", space.fit(layout, ride = false, hasMessage = true, offer = true), owner = "offer")
        }
        assertEquals(OfferGiveWay(keepInHead = true, costDropped = true, walkMayGo = true, bandCompact = true), layout.giveWay)
        assertFalse(layout.giveWay.bandGone || layout.giveWay.headFirstLineOnly || layout.giveWay.buttonsBeside)
    }

    @Test fun atTheUsualFontAcrossALostConnectionsOfferFitsOnceItsLinesAndTheBandHaveGivenWay() {
        // Measured across at 1.0 on the CI emulator: 1017 px below the status bar, head 362, foot 539 with a band of 87,
        // the offer 158; the stops in the vehicle had already given way (rows 0). 42 px were missing.
        val space = ColumnSpace(total = 1017, least = 131f, course = 262f)
        val layout = GuidanceLayout().apply {
            head = 362
            foot = 539
            message = 158
        }
        fun settle() = layout.settle("column", space.fit(layout, ride = false, hasMessage = true, offer = true), owner = "lost")
        repeat(3) { settle() }
        assertTrue(!layout.largerHead && layout.compactMessage)
        // The head at its usual size and the tight spacing: 340 and 150 px, still 12 px too many.
        layout.head = 340
        layout.message = 150
        repeat(4) { settle() }
        assertTrue("„Bleib in …“ into the head, the cost line and the walk out, the band compact", layout.giveWay.bandCompact)
        assertFalse("the band stays", layout.giveWay.bandGone)
        // The offer without its two lines and a one-line band: 104 and 500 px.
        layout.message = 104
        layout.foot = 500
        val fit = space.fit(layout, ride = false, hasMessage = true, offer = true)
        assertFalse("the offer stands whole", fit.messageCut)
        assertFalse("and the head does not scroll", fit.tight)
    }

    @Test fun whatAnOfferShowsFollowsWhatTheColumnGaveUp() {
        assertTrue(OfferGiveWay.NONE.keepShown && OfferGiveWay.NONE.costShown)
        val small = GiveWayOrder.KEEP_TO_HEAD.at(1)
        assertFalse("„Bleib in …“ moved into the head", small.keepShown)
        assertTrue(small.costShown)
        val noHead = GiveWayOrder.KEEP_IN_OFFER.at(2)
        assertTrue("without a head to take it, „Bleib in …“ stays", noHead.keepShown)
        assertFalse(noHead.costShown)
        val large = GiveWayOrder.HEAD_LINE_FIRST.at(3)
        assertFalse(large.keepShown || large.costShown)
        assertFalse("a new offer starts whole", GiveWayOrder.HEAD_LINE_FIRST.at(0).headFirstLineOnly)
    }

    @Test fun nothingSettlesBeforeHeadAndFootAreMeasured() {
        val layout = GuidanceLayout()
        val fit = space.fit(measured(message = 900), ride = false, hasMessage = true)
        repeat(3) { layout.settle("column", fit) }
        assertTrue(layout.largerHead)
        assertFalse(layout.compactMessage)
    }

    @Test fun `the others stay open for their offer, whatever recomposes, and are shut for a new one`() {
        fun offer(trip: String?): OfferView {
            val ride = TransitLeg("TRAM", "16", null, null, null, null, null, Instant.EPOCH, Instant.EPOCH, 0.0, emptyList(), trip = trip)
            return OfferView(
                "Stattdessen", ride, null, null, null, "", emptyList(), null, null, "Linie 16 nehmen", emptyList(), keepOld = false
            )
        }
        val layout = GuidanceLayout()
        layout.toggleOthers(offer("t9"))
        assertTrue(layout.othersOpen(offer("t9")))
        assertFalse(layout.othersOpen(offer("t10")))
        assertFalse(layout.othersOpen(offer(null)))
        layout.toggleOthers(offer("t9"))
        assertFalse(layout.othersOpen(offer("t9")))
        layout.toggleOthers(offer(null))
        assertTrue(layout.othersOpen(offer(null)))
        layout.closeOthers()
        assertFalse(layout.othersOpen(offer(null)))
    }
}
