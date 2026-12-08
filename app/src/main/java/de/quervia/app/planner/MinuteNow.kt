package de.quervia.app.planner

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import java.time.Instant
import kotlinx.coroutines.delay

/** [now] read again at every full minute, so the counts to a departure ("Los in 4 Min.") keep step while the list stays open. */
@Composable
internal fun minuteNow(now: () -> Instant): Instant {
    val read by rememberUpdatedState(now)
    val current by produceState(read()) {
        while (true) {
            delay(MINUTE_MILLIS - value.toEpochMilli() % MINUTE_MILLIS)
            value = read()
        }
    }
    return current
}

private const val MINUTE_MILLIS = 60_000L
