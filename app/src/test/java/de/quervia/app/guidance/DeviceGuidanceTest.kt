package de.quervia.app.guidance

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Modifier
import java.util.Locale
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTextToSpeech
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

    @Test fun wordsAreBeingSaidUntilTheEngineTellsOfTheirEndButNotForever() {
        val guidance = DeviceGuidance(ApplicationProvider.getApplicationContext())
        guidance.start()
        val engine = ReflectionHelpers.getField<TextToSpeech>(guidance, "speech")
        val shadow = shadowOf(engine)
        ShadowTextToSpeech.addVoice(Voice("de-de-x", Locale.GERMANY, Voice.QUALITY_HIGH, Voice.LATENCY_LOW, false, emptySet()))
        shadow.onInitListener.onInit(TextToSpeech.SUCCESS)
        assertFalse(guidance.speaking)
        guidance.announce(Announcement("Neue Route.", null), speak = false)
        assertFalse("nothing is said while the sound is off", guidance.speaking)

        guidance.announce(Announcement("Abseits der Route.", null), speak = true)
        assertTrue(guidance.speaking)
        guidance.announce(Announcement("Neue Route.", null), speak = true)
        val engineSays = shadow.utteranceProgressListener
        engineSays.onStop("u-1", true)
        assertTrue("the end of the words before is not that of these", guidance.speaking)
        engineSays.onDone("u-2")
        assertFalse(guidance.speaking)

        guidance.announce(Announcement("Ziel erreicht.", null), speak = true)
        ShadowSystemClock.advanceBy(13, TimeUnit.SECONDS)
        assertFalse("an engine that never tells of the end", guidance.speaking)
        guidance.stop()
    }
}
