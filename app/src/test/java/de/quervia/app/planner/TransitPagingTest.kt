package de.quervia.app.planner

import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.TransitConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class TransitPagingTest : PlannerTestBase() {
    private val later = TransitConnection(at(8, 40), at(9, 20), listOf(leg("TRAM", null, null, at(8, 40)..at(9, 20), line = "16")))
    private val shown =
        PlannerState(connections = listOf(withTransfer, direct), expanded = 1, picked = direct, paging = PageDirection.LATER)

    @Test fun `a page joins the shown connections and the open one stays open where it moved`() {
        val paged = shown.withPage(PageDirection.LATER, listOf(later))
        assertEquals(listOf(withTransfer, direct, later), paged.connections)
        assertEquals(direct, paged.openConnection)
        assertNull(paged.paging)
        assertNull(paged.pageNotice)
    }

    @Test fun `a page with nothing new or a failure says so and keeps the connections`() {
        val empty = shown.withPage(PageDirection.EARLIER, listOf(direct))
        assertEquals(listOf(withTransfer, direct), empty.connections)
        assertEquals(PageNotice(PageDirection.EARLIER, "Keine früheren Verbindungen gefunden."), empty.pageNotice)
        val failed = shown.withPageFailed(PageDirection.LATER, "Dienst nicht erreichbar.")
        assertEquals(PageNotice(PageDirection.LATER, "Dienst nicht erreichbar."), failed.pageNotice)
        assertEquals(
            PageNotice(PageDirection.LATER, "Keine späteren Verbindungen gefunden."),
            shown.withPageFailed(PageDirection.LATER, null).pageNotice
        )
        assertEquals(listOf(withTransfer, direct), failed.connections)
        assertNull(failed.paging)
    }
}
