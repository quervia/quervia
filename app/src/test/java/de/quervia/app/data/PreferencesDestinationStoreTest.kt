package de.quervia.app.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.planner.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric runs Android's own SharedPreferences and org.json. Within one process the second store gets the cached
 * preferences, not a fresh read of the file, so this checks what is written and read back, not a real restart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreferencesDestinationStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun aStationStaysAStationAfterARestartAndAMapPointStaysAPoint() {
        val station = Endpoint(MapPoint(50.7320436, 7.0967647), "Bonn Hauptbahnhof", station = true)
        val point = Endpoint(MapPoint(50.94, 6.96), null)
        PreferencesDestinationStore(context).save(SavedDestinations(favorites = listOf(station), recents = listOf(point, station)))
        assertEquals(SavedDestinations(listOf(station), listOf(point, station)), PreferencesDestinationStore(context).load())
    }
}
