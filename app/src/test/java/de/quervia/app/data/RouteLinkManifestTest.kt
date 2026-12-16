package de.quervia.app.data

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The manifest's filter, which App Links verification (quervia.de/.well-known/assetlinks.json) then makes the default. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RouteLinkManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun handler(address: String) = context.packageManager.resolveActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName),
        0
    )

    @Test fun theSystemHandsRouteLinksToThisApp() {
        assertEquals(MainActivity::class.java.name, handler("https://quervia.de/route#$ZOO_TO_DOM")?.activityInfo?.name)
        assertNull(handler("https://quervia.de/"))
    }
}
