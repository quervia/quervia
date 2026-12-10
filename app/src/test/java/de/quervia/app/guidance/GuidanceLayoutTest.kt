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
        repeat(3) { layout.settle("column", fit) }
        assertEquals("never the departure", 2, layout.offerDropped)
        layout.settle("other column", fit)
        assertEquals("a new column starts whole", 0, layout.offerDropped)
    }

    @Test fun aNewOfferStartsWholeInTheSameColumn() {
        val layout = measured(message = 900)
        val fit = space.fit(layout, ride = false, hasMessage = true, offer = true)
        repeat(5) { layout.settle("column", fit, offer = "first") }
        assertEquals(2, layout.offerDropped)
        layout.settle("column", fit, offer = "second")
        assertEquals("a new offer starts whole", 0, layout.offerDropped)
        assertTrue("the column's head and spacing stay settled", layout.compactMessage && !layout.largerHead)
    }

    @Test fun whereTheHeadCannotTakeBleibInTheFirstDropLeavesOutTheCostAtOnce() {
        val layout = measured(message = 900)
        val fit = space.fit(layout, ride = false, hasMessage = true, offer = true)
        repeat(4) { layout.settle("column", fit, offer = "offer", keepToHead = false) }
        assertTrue(layout.compactMessage)
        assertEquals(2, layout.offerDropped)
    }

    @Test fun withAMessageTheFirstRowCountsWithoutTheStripsSecondLine() {
        // Rows get 1000 - 300 - 200 - 300 = 200 px: a strip of 260 does not fit, without its line of 60 it does.
        val layout = measured(message = 300, firstRow = 260).apply { detail = 60 }
        assertFalse(space.fit(layout, ride = false, hasMessage = true).rowsGiveWay)
        val without = measured(message = 300, firstRow = 260)
        assertTrue(space.fit(without, ride = false, hasMessage = true).rowsGiveWay)
    }

    @Test fun anOfferThatFitsDropsNothingAndOtherMessagesNeverDo() {
        val fitting = measured(message = 200)
        repeat(5) { fitting.settle("column", space.fit(fitting, ride = false, hasMessage = true, offer = true)) }
        assertEquals(0, fitting.offerDropped)
        val delay = measured(message = 900)
        repeat(6) { delay.settle("column", space.fit(delay, ride = false, hasMessage = true)) }
        assertTrue(delay.compactMessage)
        assertEquals(0, delay.offerDropped)
    }

    @Test fun aMessageCutShortAfterAllItCanGiveUpLetsTheHeadScrollWithTheRowsAboveIt() {
        val offer = measured(message = 900)
        fun fit() = space.fit(offer, ride = false, hasMessage = true, offer = true)
        repeat(3) { offer.settle("column", fit()) }
        assertFalse("not before its lines are dropped", fit().tight)
        repeat(2) { offer.settle("column", fit()) }
        assertTrue(fit().tight)
        val delay = measured(message = 900)
        fun delayFit() = space.fit(delay, ride = false, hasMessage = true)
        repeat(3) { delay.settle("column", delayFit()) }
        assertTrue("a delay has no lines to drop", delayFit().tight)
        val fitting = measured(message = 200)
        repeat(5) { fitting.settle("column", space.fit(fitting, ride = false, hasMessage = true, offer = true)) }
        assertFalse(space.fit(fitting, ride = false, hasMessage = true, offer = true).tight)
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
            return OfferView("Neu:", ride, null, null, null, "", emptyList(), null, null, "Linie 16 nehmen", emptyList(), keepOld = false)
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
