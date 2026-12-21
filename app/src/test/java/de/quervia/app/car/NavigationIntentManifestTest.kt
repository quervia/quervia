package de.quervia.app.car

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.car.app.CarContext
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Assistant looks for an Android Auto navigation app by an activity that takes its "Navigiere zu …" request; Google's
 * review rejects a navigation app that only declares it on the car service.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NavigationIntentManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun handlers(action: String) = context.packageManager
        .queryIntentActivities(Intent(action, Uri.parse("geo:0,0?q=K%C3%B6lner+Dom")), PackageManager.MATCH_DEFAULT_ONLY)
        .map { it.activityInfo.name }

    @Test fun googleNavigationResolvesOnBothComponents() {
        for (action in listOf(CarContext.ACTION_NAVIGATE, "android.intent.action.NAVIGATE", Intent.ACTION_VIEW)) {
            val intent = Intent(action, Uri.parse("google.navigation:q=Dom"))
            assertEquals(
                MainActivity::class.java.name,
                context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name
            )
            assertEquals(QuerviaCarAppService::class.java.name, context.packageManager.resolveService(intent, 0)?.serviceInfo?.name)
        }
    }

    @Test fun navigationRequestsFromTheCarAndThePhoneReachTheApp() {
        assertEquals(listOf(MainActivity::class.java.name), handlers(CarContext.ACTION_NAVIGATE))
        assertEquals(listOf(MainActivity::class.java.name), handlers("android.intent.action.NAVIGATE"))
        assertEquals(
            listOf(QuerviaCarAppService::class.java.name),
            context.packageManager.queryIntentServices(Intent(CarContext.ACTION_NAVIGATE, Uri.parse("geo:0,0?q=Dom")), 0)
                .map { it.serviceInfo.name }
        )
    }
}
