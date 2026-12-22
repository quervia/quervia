package de.quervia.app

import android.app.Activity
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.runner.Description

/**
 * Screen, windows and input focus of a failing test, which `verify.sh` puts next to the test's logcat and CI uploads.
 *
 * A test closes its activity while its failure is still on the way out (`finally`), so by the time JUnit reports it only the
 * launcher is left. The state is therefore taken earlier, kept in memory and written only for a test that failed:
 * - at the moment a `waitUntil` runs out of time ([emptyComposeRule]): screen, windows and focus;
 * - whenever an activity gives way ([atPause]): the screen alone, as every passing test pays for it. After a failed assertion
 *   that is the screen it failed on, unless the test turned the activity on its way out (`closeUpright` while across): then
 *   it is the recreated, upright one.
 *
 * [LayoutGuard] calls this for every test. Gradle names the folder and fetches the files after the run.
 */
internal object FailureEvidence {
    private val screens = linkedMapOf<String, Bitmap>()
    private var state = emptyMap<String, String>()

    @Synchronized fun clear() {
        screens.clear()
        state = emptyMap()
    }

    /** Not for the empty activities of `ActivityScenario`: the one it closes with would replace the screen of the app. */
    @Synchronized fun atPause(activity: Activity) {
        if (!activity.javaClass.name.startsWith("androidx.test.")) keepScreen("pause")
    }

    @Synchronized fun atTimeout() {
        Log.i("FailureEvidence", "test failed")
        keepScreen("timeout")
        state = windowsAndFocus("timeout")
    }

    /** Writes what is known about the failed [test]; never fails itself, so that the test's own failure is the one reported. */
    @Synchronized fun save(test: Description) {
        Log.i("FailureEvidence", "test failed")
        runCatching {
            val folder = File(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return).apply { mkdirs() }
            val prefix = "${test.testClass.simpleName}.${test.methodName}"
            for ((moment, image) in screens) {
                File(folder, "$prefix.screen-at-$moment.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            // Without a timeout the state is the one after the test has closed its activity; the event log still tells who had
            // the focus before that.
            for ((name, text) in state.ifEmpty { windowsAndFocus("end") }) File(folder, "$prefix.$name.txt").writeText(text)
        }.onFailure { Log.e("FailureEvidence", "Not saved for $test", it) }
    }

    /** Never throws, as the pause callback goes on to check the layout; why a picture is missing is in the test's logcat. */
    private fun keepScreen(moment: String) {
        Log.i("FailureEvidence", "capture started")
        screens.remove(moment)
        runCatching { checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()) }
            .onSuccess { screens[moment] = it }
            .onFailure { Log.e("FailureEvidence", "No screen at $moment", it) }
        Log.i("FailureEvidence", "capture finished")
    }

    private fun windowsAndFocus(moment: String) = mapOf(
        "window-at-$moment" to "dumpsys window",
        "input-at-$moment" to "dumpsys input",
        "events-at-$moment" to "logcat -d -b events -v threadtime -t 3000"
    ).mapValues { (_, command) -> runCatching { shell(command) }.getOrElse { "$command: $it" } }
}

/** A compose rule for activities the test launches itself; when its `waitUntil` runs out of time, [FailureEvidence] looks at once. */
internal fun emptyComposeRule(): ComposeTestRule = WatchedComposeRule(createEmptyComposeRule())

private class WatchedComposeRule(private val rule: ComposeTestRule) : ComposeTestRule by rule {
    override fun waitUntil(timeoutMillis: Long, condition: () -> Boolean) = watched { rule.waitUntil(timeoutMillis, condition) }

    override fun waitUntil(conditionDescription: String, timeoutMillis: Long, condition: () -> Boolean) =
        watched { rule.waitUntil(conditionDescription, timeoutMillis, condition) }

    private fun watched(wait: () -> Unit) = try {
        wait()
    } catch (timeout: ComposeTimeoutException) {
        FailureEvidence.atTimeout()
        throw timeout
    }
}
