package de.quervia.app.guidance

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.MainActivity
import de.quervia.app.data.BicycleRoute
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.guidance.EbertplatzTransfer.tram18
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.asColor
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.paletteFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NavigationServiceTest {
    @Test fun liveBarColorsFollowRidingColourRuleAndPalette() {
        val nav = Navigation(
            BicycleRoute(emptyList(), 0.0, 0.0),
            "Slabystr.",
            connection = connection,
            transit = TransitProgress(TransitStage.Walk(2, null, tram18, at(17, 34)), null, at(17, 49))
        )
        val card = liveCard(nav, at(17, 25).atZone(PlanningZone))

        for (dark in listOf(false, true)) {
            val palette = paletteFor(dark)
            val (segments, points) = liveBarColors(nav, card, dark)
            assertEquals(5, segments.size)
            assertEquals(palette.ridden.toArgb(), segments[0])
            assertEquals(palette.ridden.toArgb(), segments[1])
            assertEquals(palette.walk.toArgb(), segments[2])
            assertEquals(tram18.lineColors().background.asColor().toArgb(), segments[3])
            assertEquals(palette.walk.toArgb(), segments[4])
            assertEquals(listOf(palette.ridden.toArgb(), tram18.lineColors().background.asColor().toArgb()), points)

            // Fallback without matching connection uses ink and walk tokens, never legacy brand green.
            val street = Navigation(BicycleRoute(listOf(a, b), 800.0, 200.0), "Venloer Straße")
            val synthetic = LiveCard(null, listOf(LiveSegment(100, ride = true), LiveSegment(50, ride = false)), listOf(0), 10)
            val (fallbackSegs, fallbackPoints) = liveBarColors(street, synthetic, dark)
            assertEquals(listOf(palette.accent.toArgb(), palette.walk.toArgb()), fallbackSegs)
            assertEquals(listOf(palette.accent.toArgb()), fallbackPoints)
            assertNotEquals(0xff1f7a45.toInt(), fallbackSegs[0])
            assertNotEquals(0xff5fc28f.toInt(), fallbackSegs[0])
            assertNotEquals(tram12.lineColors().background.asColor().toArgb(), segments[1])
        }
    }

    @Test fun launchIntentFallsBackToExplicitMainActivityWhenPackageManagerReturnsNull() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val noLaunch = object : ContextWrapper(context) {
            override fun getPackageName(): String = "de.quervia.app.missing"
        }
        assertNull(noLaunch.packageManager.getLaunchIntentForPackage(noLaunch.packageName))
        val intent = launchIntentFor(noLaunch)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertEquals(true, intent.hasCategory(Intent.CATEGORY_LAUNCHER))
    }

    @Test fun onCreateCreatesLiveChannelAndRemovesLegacySilentChannel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            android.app.NotificationChannel(NavigationService.OLD_CHANNEL, "Old", NotificationManager.IMPORTANCE_LOW)
        )
        assertNotNull(manager.getNotificationChannel(NavigationService.OLD_CHANNEL))

        val controller = Robolectric.buildService(NavigationService::class.java).create()
        val channel = manager.getNotificationChannel(NavigationService.CHANNEL)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertNull(channel.sound)
        assertEquals(false, channel.shouldVibrate())
        assertNull(manager.getNotificationChannel(NavigationService.OLD_CHANNEL))
        assertNotNull(shadowOf(manager))
        controller.destroy()
    }
}
