package de.quervia.app.map

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteMapStateTest {
    private val scope = SaverScope { true }

    @Test
    fun saverRoundTripsAllFields() {
        val original = RouteMapState(
            camera = doubleArrayOf(50.73, 7.10, 14.5, 10.0, 45.0),
            framed = 42,
            stripSize = 320,
            touched = true,
            shownPlace = "place-1",
            walkStart = doubleArrayOf(50.73, 7.10, 15.0)
        )
        val saved = with(RouteMapState.saver) { scope.save(original) }!!
        val restored = RouteMapState.saver.restore(saved)!!
        assertArrayEquals(original.camera.value, restored.camera.value, 0.0)
        assertEquals(42, restored.framed.intValue)
        assertEquals(320, restored.stripSize.intValue)
        assertTrue(restored.touched.value)
        assertEquals("place-1", restored.shownPlace.value)
        assertArrayEquals(original.walkStart.value, restored.walkStart.value, 0.0)
    }

    @Test
    fun saverRoundTripsDefaultsWithNullOptionals() {
        val original = RouteMapState()
        val saved = with(RouteMapState.saver) { scope.save(original) }!!
        val restored = RouteMapState.saver.restore(saved)!!
        assertArrayEquals(original.camera.value, restored.camera.value, 0.0)
        assertEquals(0, restored.framed.intValue)
        assertEquals(0, restored.stripSize.intValue)
        assertEquals(false, restored.touched.value)
        assertNull(restored.shownPlace.value)
        assertNull(restored.walkStart.value)
    }
}
