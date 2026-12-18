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
        slot.set("old", slot.begin())
        slot.discard()
        slot.set("new", slot.begin())
        slot.stop("old")
        assertEquals(listOf("stop old", "delete old"), calls)
    }

    @Test fun aRegionIsStoppedOnlyOnce() {
        slot.set("a", slot.begin())
        slot.stop("a")
        slot.stop("a")
        slot.discard()
        assertEquals(listOf("stop a", "delete a"), calls)
    }

    @Test fun settingANewRegionDiscardsTheOneStillHeld() {
        slot.set("a", slot.begin())
        slot.set("b", slot.begin())
        assertEquals(listOf("stop a", "delete a"), calls)
    }

    @Test fun aNativeErrorWhileStoppingOrDeletingIsLoggedNotThrown() {
        failure = Error("The associated promise has been destructed prior to the associated state becoming ready.")
        slot.set("a", slot.begin())
        slot.stop("a")
        slot.discard()
        assertEquals(2, logged.size)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun aNativeErrorLogNeverIncludesRawExceptionMessage() {
        val secretUrl = "https://api.quervia.de/tiles/14/8512/5432.pbf"
        failure = Error("Failed loading $secretUrl")
        slot.set("a", slot.begin())
        slot.stop("a")
        slot.discard()
        assertEquals(2, logged.size)
        logged.forEach { message ->
            assert(!message.contains(secretUrl)) { "Raw error message leaked into log: $message" }
            assert(!message.contains("Failed loading")) { "Raw exception text leaked into log: $message" }
        }
    }

    @Test fun aLateOnCreateAfterDiscardImmediatelyDropsTheRegion() {
        val request = slot.begin()
        slot.discard()
        val accepted = slot.set("late", request)
        assertEquals(false, accepted)
        assertEquals(listOf("stop late", "delete late"), calls)
    }

    @Test fun aLateOnCreateFromAnOlderPrepareDoesNotReplaceANewerRegion() {
        val first = slot.begin()
        val second = slot.begin()
        assertEquals(true, slot.set("newer", second))
        assertEquals(false, slot.set("stale", first))
        assertEquals(listOf("stop stale", "delete stale"), calls)
        slot.discard()
        assertEquals(listOf("stop stale", "delete stale", "stop newer", "delete newer"), calls)
    }
}
