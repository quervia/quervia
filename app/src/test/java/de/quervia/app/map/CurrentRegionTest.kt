package de.quervia.app.map

import org.junit.Assert.assertEquals
import org.junit.Test

class CurrentRegionTest {
    private val calls = mutableListOf<String>()
    private val logged = mutableListOf<String>()
    private var failure: Throwable? = null
    private val slot = CurrentRegion<String>(
        deactivate = { region ->
            failure?.let { throw it }
            calls += "stop $region"
        },
        delete = { region ->
            failure?.let { throw it }
            calls += "delete $region"
        },
        log = { logged += it }
    )

    @Test fun anOldRegionReportingCompletionAfterReplacementIsIgnored() {
        slot.set("old")
        slot.discard()
        slot.set("new")
        slot.stop("old")
        assertEquals(listOf("stop old", "delete old"), calls)
    }

    @Test fun aRegionIsStoppedOnlyOnce() {
        slot.set("a")
        slot.stop("a")
        slot.stop("a")
        slot.discard()
        assertEquals(listOf("stop a", "delete a"), calls)
    }

    @Test fun settingANewRegionDiscardsTheOneStillHeld() {
        slot.set("a")
        slot.set("b")
        assertEquals(listOf("stop a", "delete a"), calls)
    }

    @Test fun aNativeErrorWhileStoppingOrDeletingIsLoggedNotThrown() {
        failure = Error("The associated promise has been destructed prior to the associated state becoming ready.")
        slot.set("a")
        slot.stop("a")
        slot.discard()
        assertEquals(2, logged.size)
        assertEquals(emptyList<String>(), calls)
    }
}
