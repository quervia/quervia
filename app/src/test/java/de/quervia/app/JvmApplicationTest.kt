package de.quervia.app

import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
class JvmApplicationTest {
    /** The height the status and navigation bar take from a window opened now. */
    private fun barsOfANewWindow(): Int {
        var height = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity {
                val bars = ViewCompat.getRootWindowInsets(it.window.decorView)!!.getInsets(WindowInsetsCompat.Type.systemBars())
                height = bars.top + bars.bottom
            }
        }
        return height
    }

    /** All test classes share one process: bars left behind would make the screens of the next ones lower. */
    @Test fun theSystemBarsStandDuringATestAndAreGoneAfterIt() {
        assertTrue("no bars during the test", barsOfANewWindow() > 0)
        ApplicationProvider.getApplicationContext<JvmApplication>().afterTest(null)
        assertEquals("bars left behind", 0, barsOfANewWindow())
    }
}
