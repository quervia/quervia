package de.quervia.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import org.junit.rules.ExternalResource

/** Test installs grant location, but these flows are about planning without it, so the app must not start from a real position. */
internal object NoLocation : LocationSource {
    override fun access() = LocationAccess.NONE
    override suspend fun currentFix() = LocationOutcome.Denied
}

/** Runs each test with [NoLocation] and gives the app its own position source back afterwards. */
class WithoutLocation : ExternalResource() {
    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()

    override fun before() {
        application.testLocation = NoLocation
    }

    override fun after() {
        application.testLocation = null
    }
}

/** Forgets every saved destination, favourite and recent alike. */
internal fun QuerviaApplication.clearSavedDestinations() =
    getSharedPreferences("destinations", Context.MODE_PRIVATE).edit().clear().commit()
