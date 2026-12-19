package de.quervia.app.guidance

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceGuidanceTest {
    @Test fun readyFieldIsVolatileForBinderThreadVisibility() {
        val field = DeviceGuidance::class.java.getDeclaredField("ready")
        assertTrue(Modifier.isVolatile(field.modifiers))
    }

    @Test fun utteranceIdsAreAnonymousAndMonotonic() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val guidance = DeviceGuidance(context)
        val texts = mutableListOf<String>()
        val ids = mutableListOf<String>()
        val engine = object : TextToSpeech(context, {}) {
            override fun speak(text: CharSequence, queueMode: Int, params: Bundle, utteranceId: String): Int {
                texts += text.toString()
                ids += utteranceId
                return SUCCESS
            }
        }
        ReflectionHelpers.setField(guidance, "speech", engine)
        ReflectionHelpers.setField(guidance, "ready", true)
        val announcements = listOf("Venloer Straße", "Hauptbahnhof")
        announcements.forEach { guidance.announce(Announcement(it, null), speak = true) }
        assertEquals(announcements, texts)
        assertEquals(listOf("u-1", "u-2"), ids)
        assertFalse(ids.any { id -> announcements.any { it in id } })
        guidance.stop()
    }
}
