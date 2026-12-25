package de.quervia.app.guidance

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.JvmApplication
import de.quervia.app.MainActivity
import de.quervia.app.PHONE_UPRIGHT
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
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
import java.time.LocalDateTime
import kotlinx.coroutines.flow.flowOf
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
            assertNotEquals(tram12.lineColors().background.asColor().toArgb(), segments[1])
        }
    }

    // Pulled open on the lock screen, the card shows this line under the next turn.
    @Test
    @Config(application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
    fun theOngoingNotificationSaysWhenTheRiderArrivesAlsoOnTheLockScreen() {
        val application = ApplicationProvider.getApplicationContext<JvmApplication>()
        val noon = LocalDateTime.of(2026, 11, 24, 12, 0).atZone(PlanningZone)
        application.testClock = { noon }
        application.testGuidance = SilentGuidance
        val start = MapPoint(50.9310, 6.9300)
        val corner = MapPoint(50.9345, 6.9300)
        val route = BicycleRoute(listOf(start, corner), 400.0, 600.0, listOf(RouteStep(Turn.DEPART, "Gottesweg", start, 400.0)))
        application.navigation.start(route, "Venloer Straße", preciseSource(flowOf(LocationOutcome.Fix(start, 8f, false))))
        shadowOf(Looper.getMainLooper()).idle()

        val controller = Robolectric.buildService(NavigationService::class.java).create().startCommand(0, 0)
        try {
            val shown = shadowOf(controller.get()).lastForegroundNotification
            assertEquals("Ankunft ca. 12:10 · 400 m bis Venloer Straße", shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(Notification.VISIBILITY_PUBLIC, shown.visibility)
        } finally {
            application.navigation.stop()
            controller.destroy()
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
        controller.destroy()
    }
}
