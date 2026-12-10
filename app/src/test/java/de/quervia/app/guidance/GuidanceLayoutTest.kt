package de.quervia.app.guidance

import de.quervia.app.transit.TransitLeg
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class GuidanceLayoutTest {
    // A column of 1000 px: head 300, foot 200 of which 150 are the controls and 40 the band, rows of 50 px; the open course needs
    // two of them below its top.
    private fun measured(message: Int = 0, firstRow: Int = 0) = GuidanceLayout().apply {
        head = 300
        foot = 200
        controls = 150
        band = 40
        this.message = message
        this.firstRow = firstRow
    }

    private val space = ColumnSpace(total = 1000, least = 50f, hairline = 1, course = 100f)

    @Test fun withoutAMessageTheRowsGetWhatHeadAndFootLeave() {
        val fit = space.fit(measured(), ride = false, hasMessage = false)
        assertFalse(fit.messageShown)
        assertTrue(fit.band)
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
        assertFalse("with a message the head stays", tall.tight)
        assertTrue(tall.short)
    }

    @Test fun aMessageThatFitsLeavesBandAndRowsInPlace() {
        val fit = space.fit(measured(message = 200, firstRow = 60), ride = false, hasMessage = true)
        assertTrue(fit.messageShown)
        assertTrue(fit.band)
        assertFalse(fit.rowsGiveWay)
        assertFalse(fit.messageCut)
    }

    @Test fun withTheCourseOpenTheMessageStepsAside() {
        val layout = measured(message = 200).apply { timelineOpen = true }
        val fit = space.fit(layout, ride = false, hasMessage = true)
        assertFalse(fit.messageShown)
        assertEquals(500, fit.room)
    }

    @Test fun theBandGivesWaySoTheFirstRowStandsWhole() {
        // Head 300 + message 450 + bare foot 151 = 901: the first row of 60 fits only without the band of 40.
        val fit = space.fit(measured(message = 450, firstRow = 60), ride = false, hasMessage = true)
        assertFalse(fit.band)
        assertFalse(fit.rowsGiveWay)
    }

    @Test fun theButtonsOfAnOfferCountWithTheFootSoTheBandGivesWayForTheWholeOffer() {
        // Head 300 + offer 400 + controls 150 + buttons 60 + hairline 1 = 911: band 40 and first row 60 do not both fit.
        val layout = measured(message = 400, firstRow = 60).apply {
            buttons = 60
            foot = 251
        }
        val fit = space.fit(layout, ride = false, hasMessage = true)
        assertFalse(fit.band)
        assertFalse(fit.rowsGiveWay)
    }

    @Test fun whereTheFirstRowDoesNotFitAnywayItGivesWayAndTheBandStays() {
        // In a vehicle the first row counts two rows: 901 + 100 > 1000, while the band still fits.
        val fit = space.fit(measured(message = 450), ride = true, hasMessage = true)
        assertTrue(fit.band)
        assertTrue(fit.rowsGiveWay)
    }

    @Test fun lessThanARowLetsTheHeadScrollWithTheRows() {
        val fit = ColumnSpace(total = 540, least = 50f, hairline = 1, course = 100f).fit(measured(), ride = false, hasMessage = false)
        assertEquals(40, fit.room)
        assertTrue(fit.tight)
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
        // it would not: 500 - 420 = 80 px. Without the head, 1000 - 200 - 420 = 380 px hold them: the course takes the column.
        val topOnly = measured().apply {
            timelineOpen = true
            sheetTop = 420
        }
        val fit = space.fit(topOnly, ride = true, hasMessage = false)
        assertTrue(fit.pinned)
        assertFalse(fit.tight)
        assertTrue("also with a message, which gives way to the course", space.fit(topOnly, ride = true, hasMessage = true).pinned)
        val withRoom = ColumnSpace(total = 1000, least = 50f, hairline = 1, course = 80f)
        assertFalse("where the course needs less, the head stays", withRoom.fit(topOnly, ride = true, hasMessage = false).pinned)
        assertFalse(
            "closed, the course's top does not count",
            space.fit(measured().apply { sheetTop = 420 }, ride = true, hasMessage = false).pinned
        )
    }

    @Test fun theOpenCourseScrollsWithTheHeadWhereEvenTheWholeColumnLeavesItLessThanARow() {
        // A top of 760 px leaves 1000 - 200 - 760 = 40 px, less than a row even without the head.
        val large = measured().apply {
            timelineOpen = true
            sheetTop = 760
        }
        val fit = space.fit(large, ride = true, hasMessage = false)
        assertTrue(fit.tight)
        assertFalse(fit.pinned)
        assertTrue("also with a message", space.fit(large, ride = true, hasMessage = true).tight)
    }

    @Test fun withoutAMessageTheBandGivesWaySoTheFirstRowStandsWhole() {
        // Head 300 + controls 150 + hairline 1 = 451: a strip of 520 fits only without the band of 40, e.g. at twice the font size.
        val fit = space.fit(measured(firstRow = 520), ride = false, hasMessage = false)
        assertFalse(fit.band)
        assertFalse(fit.rowsGiveWay)
        assertFalse(fit.tight)
    }

    @Test fun withoutAMessageTheBandStaysWhereTheFirstRowFitsWithItOrNotEvenWithout() {
        assertTrue(space.fit(measured(firstRow = 500), ride = false, hasMessage = false).band)
        // 451 + 600 > 1000 either way: the row scrolls, and the band is not given up for nothing.
        assertTrue(space.fit(measured(firstRow = 600), ride = false, hasMessage = false).band)
    }

    @Test fun aMessageGoneNoLongerCountsAgainstTheBand() {
        // A message of 300 px was measured and has left: 451 + 40 + 500 fits.
        assertTrue(space.fit(measured(message = 300, firstRow = 500), ride = false, hasMessage = false).band)
    }

    @Test fun withTheCourseOpenTheBandStaysWhateverTheFirstRow() {
        val layout = measured(firstRow = 520).apply { timelineOpen = true }
        assertTrue(space.fit(layout, ride = false, hasMessage = false).band)
    }

    @Test fun theFirstRowCountsWithoutTheStripsSecondLineWhichGivesWayFirst() {
        // Head 300 + message 300 + controls 150 + hairline 1 = 751: a strip of 300 does not fit, without its line of 60 it does.
        val layout = measured(message = 300, firstRow = 300).apply { detail = 60 }
        val fit = space.fit(layout, ride = false, hasMessage = true)
        assertFalse(fit.band)
        assertFalse(fit.rowsGiveWay)
    }

    @Test fun aColumnSettlesOnTheUprightHeadOnceAndKeepsIt() {
        val layout = measured()
        val short = ColumnSpace(total = 580, least = 50f, hairline = 1, course = 100f).fit(measured(), ride = false, hasMessage = false)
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
