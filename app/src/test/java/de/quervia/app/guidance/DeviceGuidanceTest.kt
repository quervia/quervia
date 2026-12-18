package de.quervia.app.guidance

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceGuidanceTest {
    @Test fun readyFieldIsVolatileForBinderThreadVisibility() {
        val field = DeviceGuidance::class.java.getDeclaredField("ready")
        assertTrue(Modifier.isVolatile(field.modifiers))
    }

    @Test fun utteranceIdsAreAnonymousAndMonotonic() {
        val guidance = DeviceGuidance(ApplicationProvider.getApplicationContext<Context>())
        val first = guidance.nextUtteranceId()
        val second = guidance.nextUtteranceId()
        assertEquals("u-1", first)
        assertEquals("u-2", second)
        assertFalse(first.contains("Venloer"))
    }
}
