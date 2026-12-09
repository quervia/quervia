package de.quervia.app.place

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

internal class StopBoardViewTest {
    private val now = ZonedDateTime.of(2026, 12, 8, 8, 0, 0, 0, ZoneId.of("Europe/Berlin")).toInstant()

    private fun inSeconds(seconds: Long): Instant = now.plusSeconds(seconds)

    @Test fun `a departure within the hour counts minutes, a later one its clock time and day, one due now says jetzt`() {
        assertEquals("jetzt", untilLabel(inSeconds(30), now))
        assertEquals("jetzt", untilLabel(inSeconds(-90), now))
        assertEquals("1 Min.", untilLabel(inSeconds(60), now))
        assertEquals("59 Min.", untilLabel(inSeconds(59 * 60 + 59), now))
        assertEquals("09:00", untilLabel(inSeconds(3600), now))
        assertEquals("00:10 (+1)", untilLabel(inSeconds(16 * 3600 + 600), now))
    }

    @Test fun `the way to the nearest stop is counted on foot with detours, at least a minute`() {
        // 240 m straight is about 312 m of streets: 4 minutes at 80 m a minute.
        assertEquals(4, walkMinutes(240))
        assertEquals(1, walkMinutes(10))
        assertEquals(1, walkMinutes(0))
    }
}
