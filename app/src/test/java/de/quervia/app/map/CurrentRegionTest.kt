package de.quervia.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CurrentRegionTest {
    private val stopped = mutableListOf<String>()
    private val logged = mutableListOf<String>()
    private var failure: Throwable? = null
    private val slot = CurrentRegion<String>(
        deactivate = { region ->
            failure?.let { throw it }
            stopped += region
        },
        log = { logged += it }
    )

    @Test fun anOldRegionReportingCompletionAfterReplacementIsIgnored() {
        slot.set("old")
        slot.release()
        slot.set("new")
        slot.stop("old")
        assertEquals(listOf("old"), stopped)
        assertEquals("new", slot.release())
        assertEquals(listOf("old", "new"), stopped)
    }

    @Test fun aRegionIsStoppedOnlyOnce() {
        slot.set("a")
        slot.stop("a")
        slot.stop("a")
        assertSame("a", slot.release())
        assertEquals(listOf("a"), stopped)
    }

    @Test fun aNativeErrorWhileStoppingIsLoggedNotThrown() {
        failure = Error("The associated promise has been destructed prior to the associated state becoming ready.")
        slot.set("a")
        slot.stop("a")
        assertEquals(1, logged.size)
        assertSame("a", slot.release())
        assertNull(slot.release())
    }
}
