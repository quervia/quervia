package de.quervia.app.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import org.maplibre.android.maps.MapView

/**
 * Tracks a [MapView]'s started and resumed state so replayed events from [Lifecycle.addObserver] on an already
 * `RESUMED` owner and teardown on disposal never call `onStart`, `onResume`, `onPause` or `onStop` twice.
 */
internal class MapLifecycle(
    private val onStart: () -> Unit,
    private val onResume: () -> Unit,
    private val onPause: () -> Unit,
    private val onStop: () -> Unit,
    private val onDestroy: () -> Unit
) {
    private var started = false
    private var resumed = false
    private var destroyed = false

    fun onEvent(event: Lifecycle.Event) {
        if (destroyed) return
        when (event) {
            Lifecycle.Event.ON_START -> startIfNeeded()
            Lifecycle.Event.ON_RESUME -> {
                startIfNeeded()
                if (!resumed) {
                    resumed = true
                    onResume()
                }
            }
            Lifecycle.Event.ON_PAUSE -> pauseIfNeeded()
            Lifecycle.Event.ON_STOP -> {
                pauseIfNeeded()
                stopIfNeeded()
            }
            else -> Unit
        }
    }

    fun dispose() {
        if (destroyed) return
        pauseIfNeeded()
        stopIfNeeded()
        destroyed = true
        onDestroy()
    }

    private fun startIfNeeded() {
        if (!started) {
            started = true
            onStart()
        }
    }

    private fun pauseIfNeeded() {
        if (resumed) {
            resumed = false
            onPause()
        }
    }

    private fun stopIfNeeded() {
        if (started) {
            started = false
            onStop()
        }
    }
}

/** Binds [view] to [owner]'s lifecycle without double-starting when [owner] is already started or resumed. */
@Composable
internal fun MapLifecycleEffect(view: MapView, owner: LifecycleOwner, onPause: () -> Unit) {
    DisposableEffect(view, owner) {
        val tracker = MapLifecycle(
            onStart = view::onStart,
            onResume = view::onResume,
            onPause = {
                onPause()
                view.onPause()
            },
            onStop = view::onStop,
            onDestroy = view::onDestroy
        )
        val observer = LifecycleEventObserver { _, event -> tracker.onEvent(event) }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            tracker.dispose()
        }
    }
}
