package de.quervia.app.planner

import android.os.SystemClock
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

/** How long the keyboard has to stay on screen to count as open. */
internal const val OPEN_MILLIS = 2_500L

/** How long after an interrupted opening its hiding can come. */
private const val LATE_HIDE_MILLIS = 8_000L

/** How long the keyboard has to stay gone before it is asked for again. Asked at once, it would run into the next hiding on its way. */
private const val GONE_MILLIS = 700L

/** How long a tapped field waits for its keyboard, which can be hidden again so soon that the app never sees it. */
private const val UNSEEN_MILLIS = 3_000L

/**
 * What the fields of a window share about their keyboard: until when the hiding of an interrupted one can still come (0 when none is
 * outstanding), and whether the focused field wants its keyboard. [pause] waits in real time, which the keyboard's process keeps to, not
 * by the clock of the frames.
 */
internal class InterruptedKeyboard(val pause: suspend (Long) -> Unit = { withContext(Dispatchers.Default) { delay(it) } }) {
    var hidesUntil = 0L
    var wanted = false
}

internal val LocalInterruptedKeyboard = staticCompositionLocalOf { InterruptedKeyboard() }

/** The window's [InterruptedKeyboard]. */
@Composable
internal fun rememberInterruptedKeyboard(create: () -> InterruptedKeyboard = { InterruptedKeyboard() }): InterruptedKeyboard {
    val interrupted = remember { create() }
    WatchKeyboard(interrupted)
    return interrupted
}

/**
 * Once a keyboard is seen to go, no hiding is outstanding: the next to go was closed by the user. On its own, because a composable that
 * returns a value would have the whole screen composed again whenever the keyboard comes or goes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchKeyboard(interrupted: InterruptedKeyboard) {
    val visible by rememberUpdatedState(WindowInsets.isImeVisible)
    LaunchedEffect(interrupted) { snapshotFlow { visible }.drop(1).collect { if (!it) interrupted.hidesUntil = 0 } }
}

/**
 * Keeps the keyboard of the [focused] field when the hiding of an earlier one arrives late. A keyboard starting cold takes a second or
 * more to open. Dismissed meanwhile, it opens nevertheless and hides afterwards, and Android then also hides the keyboard that a field
 * tapped in between has asked for: the field would keep the focus without one. So it is asked for again.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeepKeyboard(focused: Boolean) {
    val interrupted = LocalInterruptedKeyboard.current
    val keyboard = LocalSoftwareKeyboardController.current
    val visible by rememberUpdatedState(WindowInsets.isImeVisible)
    LaunchedEffect(focused) {
        if (!focused) return@LaunchedEffect
        val hidesUntil = interrupted.hidesUntil
        interrupted.wanted = true
        // From when on the keyboard counts as open: never while none is there. Once reached it stays, and whoever closes it means it.
        var openFrom = Long.MAX_VALUE
        try {
            snapshotFlow { visible }.collectLatest { shown ->
                val now = SystemClock.uptimeMillis()
                val seen = openFrom != Long.MAX_VALUE
                when {
                    now >= openFrom -> Unit
                    shown -> openFrom = now + OPEN_MILLIS
                    now >= hidesUntil -> if (seen) openFrom = now
                    else -> {
                        openFrom = Long.MAX_VALUE
                        interrupted.pause(if (seen) GONE_MILLIS else UNSEEN_MILLIS)
                        if (interrupted.wanted) keyboard?.show()
                    }
                }
            }
        } finally {
            val now = SystemClock.uptimeMillis()
            if (now < openFrom) interrupted.hidesUntil = now + LATE_HIDE_MILLIS
        }
    }
}
