package de.quervia.app.guidance

import org.junit.Assert.assertEquals
import org.junit.Test

class WholeRowsTest {
    private val title = 30
    private val row = 50

    @Test fun asManyWholeRowsAsFitStandWithTheirTitle() {
        val heights = listOf(title, row, row, row)
        assertEquals("title and two rows", 3, wholeRows(heights, title + 2 * row + row - 1, leading = 1))
        assertEquals("all", 4, wholeRows(heights, title + 3 * row, leading = 1))
    }

    @Test fun theTitleNeverStandsWithoutARow() {
        assertEquals(0, wholeRows(listOf(title, row), title + row - 1, leading = 1))
        assertEquals(0, wholeRows(listOf(title, row), 0, leading = 1))
    }

    @Test fun withoutATitleTheBlockStandsWholeOrNotAtAll() {
        assertEquals(2, wholeRows(listOf(row, row), 2 * row, leading = 0))
        assertEquals(0, wholeRows(listOf(row, row), 2 * row - 1, leading = 0))
    }
}
