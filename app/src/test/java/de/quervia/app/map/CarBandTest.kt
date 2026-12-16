package de.quervia.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The car's band stays a band at the far end of the tilted map. */
class CarBandTest {
    @Test fun `on the flat map and close to the middle the band keeps its width`() {
        assertEquals(1f, carWidening(1f))
        assertEquals(1f, carWidening(.8f))
    }

    @Test fun `far up the tilted map it widens so that it is at least 6 dp at the mark, in steps`() {
        listOf(.7f, .53f, .45f).forEach { shrink ->
            val widening = carWidening(shrink)
            assertTrue("$shrink: ${CAR_BAND_DP * widening * shrink} dp", CAR_BAND_DP * widening * shrink >= CAR_BAND_LEAST_DP)
            assertTrue("$shrink: no more than a step wider than needed", CAR_BAND_DP * (widening - .1f) * shrink < CAR_BAND_LEAST_DP)
        }
    }

    @Test fun `a mark moved far out of view widens it at most twice`() {
        assertEquals(2f, carWidening(.05f))
    }
}
