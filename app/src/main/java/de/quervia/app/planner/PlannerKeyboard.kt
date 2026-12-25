package de.quervia.app.planner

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
import androidx.compose.ui.platform.SoftwareKeyboardController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** How long the keyboard has to stay as it is before that counts: as wished it has arrived, otherwise it is asked again. */
internal const val HOLD_MILLIS = 2_000L

/** How long a keyboard can still be on its way while none is there. */
internal const val LATE_MILLIS = 8_000L

/** How often a field asks for its keyboard again. */
private const val MAX_REQUESTS = 2

/**
 * The keyboard of the search's fields. One that starts cold takes a second or more to open. When the app changes its wish meanwhile,
 * the requests overlap, and Android can carry out an earlier one last or drop the latest: the field stands without its keyboard, or the
 * keyboard over the planned route. The window counts a keyboard as gone at once, while its process may hide it only after the next field
 * has asked for its own, so hiding one that has not stayed yet is an overlap too. After an overlap a keyboard that stays against the
 * wish is asked again. Otherwise whoever opens or closes it means it.
 */
internal class PlannerKeyboard(private val android: SoftwareKeyboardController?) : SoftwareKeyboardController {
    /** Whether the app wants the keyboard: a field is focused, and no search was sent since. */
    var wanted by mutableStateOf(false)

    override fun show() {
        wanted = true
        android?.show()
    }

    override fun hide() {
        wanted = false
        android?.hide()
    }

    /** [hold] waits that many milliseconds in real time, which the keyboard's process keeps to, not by the clock of the frames. */
    suspend fun follow(visible: () -> Boolean, hold: suspend (Long) -> Unit) {
        var wish = wanted
        var followed = false
        var settled = false
        var overlap = false
        var requests = 0
        snapshotFlow { wanted to visible() }.collectLatest { (wanted, visible) ->
            if (wanted != wish) {
                overlap = overlap || !settled
                wish = wanted
                followed = false
                settled = false
                requests = 0
            }
            followed = followed || visible == wanted
            if (visible) hold(HOLD_MILLIS)
            // Reached once the keyboard has stayed, or when one that had come is gone: the user closed it, nothing is on its way.
            settled = followed
            if (!overlap) return@collectLatest
            if (!visible || !wanted) {
                if (visible) android?.hide()
                // More than once: it can come and go too quickly to be seen. Not without end: the user may be the one who closes it.
                while (wanted && requests < MAX_REQUESTS) {
                    hold(HOLD_MILLIS)
                    requests++
                    android?.show()
                }
                hold(LATE_MILLIS)
            }
            overlap = false
        }
    }
}

private val LocalPlannerKeyboard = staticCompositionLocalOf<PlannerKeyboard?> { null }

/** Gives the fields in [content] a [PlannerKeyboard]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProvidePlannerKeyboard(
    hold: suspend (Long) -> Unit = { withContext(Dispatchers.Default) { delay(it) } },
    content: @Composable () -> Unit
) {
    val android = LocalSoftwareKeyboardController.current
    val keyboard = remember(android) { PlannerKeyboard(android) }
    val visible by rememberUpdatedState(WindowInsets.isImeVisible)
    LaunchedEffect(keyboard) { keyboard.follow({ visible }, hold) }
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
