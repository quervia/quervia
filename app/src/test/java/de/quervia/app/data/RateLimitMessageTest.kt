package de.quervia.app.data

import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimitMessageTest {
    @Test fun theWaitComesFromRetryAfterAndNothingIsInventedWithoutIt() {
        assertTrue(rateLimited("5").endsWith("bitte in 5 Sekunden erneut versuchen."))
        assertTrue(rateLimited("1").endsWith("bitte in einer Sekunde erneut versuchen."))
        assertTrue(rateLimited("150").endsWith("bitte in 3 Minuten erneut versuchen."))
        for (unusable in listOf(null, "", "soon", "-3", "0", "Wed, 21 Oct 2026 07:28:00 GMT")) {
            assertTrue(unusable.toString(), rateLimited(unusable).endsWith("bitte gleich erneut versuchen."))
        }
    }
}
