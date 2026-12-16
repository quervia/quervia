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
        // As written by the website (web/tests/share.spec.ts).
        val zooToDom = "https://quervia.de/route#from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo" +
            "&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=bicycle"
        assertEquals(MainActivity::class.java.name, handler(zooToDom)?.activityInfo?.name)
        assertNull(handler("https://quervia.de/"))
    }
}
