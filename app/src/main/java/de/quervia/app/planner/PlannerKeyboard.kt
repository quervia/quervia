package de.quervia.app.planner

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.SoftwareKeyboardController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** How long the keyboard has to stay against the wish before it is asked again. */
internal const val HOLD_MILLIS = 2_000L

/** A keyboard that stays this long has arrived. A late hiding takes it sooner, and who closes one has mostly looked at it for longer. */
internal const val ARRIVED_MILLIS = 1_000L

/** How long a keyboard, or the hiding of one, can still be on its way. */
internal const val LATE_MILLIS = 8_000L

/** How often the keyboard is asked again for one wish. */
private const val MAX_REQUESTS = 2

/**
 * The keyboard of the search's fields. One that starts cold takes a second or more to open. When the app changes its wish meanwhile,
 * the requests overlap, and Android can carry out an earlier one last or drop the latest: the field stands without its keyboard, or the
 * keyboard over the planned route. So after such an overlap a keyboard that stays against the wish is asked again. Otherwise
 * whoever opens or closes it means it.
 *
 * The window counts a keyboard as gone as soon as the app hides it. Its process can be behind and take the next field's keyboard along,
 * so [hideAndHear] hides it and calls back once the process has done so; it returns false when there is nothing to hide.
 */
internal class PlannerKeyboard(private val android: SoftwareKeyboardController?, private val hideAndHear: (done: () -> Unit) -> Boolean) :
    SoftwareKeyboardController {
    /** Whether the app wants the keyboard: a field is focused, and no search was sent since. */
    var wanted by mutableStateOf(false)

    /** The last hiding the keyboard's process has not carried out yet. */
    private var hiding: Any? = null

    override fun show() {
        wanted = true
        android?.show()
    }

    override fun hide() {
        wanted = false
        android?.hide()
    }

    private var wish = false

    /** Whether the keyboard has been as the current wish wants it. */
    private var followed = false
    private var overlap = false

    /** How often the keyboard was asked again for the current wish. */
    private var requests = 0

    /**
     * [visible] is null while another window has the focus: the keyboard is then a dialog's. [hold] waits that many milliseconds in real
     * time, which the keyboard's process keeps to, not by the clock of the frames.
     */
    suspend fun follow(visible: () -> Boolean?, hold: suspend (Long) -> Unit) {
        wish = wanted
        snapshotFlow { wanted to visible() }.collectLatest { (wanted, visible) ->
            if (wanted != wish) change(wanted)
            if (visible != null) {
                followed = followed || visible == wanted
                if (overlap) {
                    settle(visible, hold)
                } else if (hiding != null) {
                    hold(LATE_MILLIS)
                }
            }
            overlap = false
            hiding = null
        }
    }

    private fun change(wanted: Boolean) {
        // A keyboard that had followed the last wish and is gone since was closed by the user: nothing is on its way.
        overlap = overlap || !followed || hiding != null
        wish = wanted
        followed = false
        requests = 0
        if (!wanted) hearOfTheHiding()
    }

    private fun hearOfTheHiding() {
        val mine = Any()
        hiding = mine
        if (!hideAndHear { if (hiding === mine) hiding = null }) hiding = null
    }

    /** Waits until nothing can be on its way any more, and asks again for what stays against the wish. */
    private suspend fun settle(visible: Boolean, hold: suspend (Long) -> Unit) {
        if (visible && wish) return hold(ARRIVED_MILLIS)
        // One that never came is asked for more than once: it can come and go too quickly to be seen. One that came and went only once,
        // as the user may be the one who closed it.
        while (visible != wish && requests < MAX_REQUESTS) {
            hold(HOLD_MILLIS)
            requests++
            if (wish) android?.show() else android?.hide()
            if (visible) break
            if (followed) return
        }
        hold(LATE_MILLIS)
    }
}

/**
 * Hides the keyboard of [view]'s window with a request that the keyboard's process answers when it has carried it out. From Android 16 on
 * the window answers instead, at once or not at all, so nothing is asked there and no hiding counts as late.
 */
@Suppress("DEPRECATION") // Deprecated for what Android 16 made of the answer; before, only this request has one from the process.
private fun hideAndHearFrom(view: View): (() -> Unit) -> Boolean = { done ->
    val answer = object : ResultReceiver(Handler(Looper.getMainLooper())) {
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) = done()
    }
    Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA &&
        view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0, answer)
}

private val LocalPlannerKeyboard = staticCompositionLocalOf<PlannerKeyboard?> { null }

/** Gives the fields in [content] a [PlannerKeyboard]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProvidePlannerKeyboard(
    hold: suspend (Long) -> Unit = { withContext(Dispatchers.Default) { delay(it) } },
    hideAndHear: (done: () -> Unit) -> Boolean = hideAndHearFrom(LocalView.current),
    content: @Composable () -> Unit
) {
    val android = LocalSoftwareKeyboardController.current
    val hear by rememberUpdatedState(hideAndHear)
    val keyboard = remember(android) { PlannerKeyboard(android) { done -> hear(done) } }
    val visible by rememberUpdatedState(WindowInsets.isImeVisible)
    val window = LocalWindowInfo.current
    LaunchedEffect(keyboard, window) { keyboard.follow({ visible.takeIf { window.isWindowFocused } }, hold) }
    CompositionLocalProvider(LocalPlannerKeyboard provides keyboard, LocalSoftwareKeyboardController provides keyboard, content = content)
}

/** The field in whose place this stands is focused and wants the keyboard. */
@Composable
internal fun WantKeyboard() {
    val keyboard = LocalPlannerKeyboard.current
    DisposableEffect(keyboard) {
        keyboard?.wanted = true
        onDispose { keyboard?.wanted = false }
    }
}
