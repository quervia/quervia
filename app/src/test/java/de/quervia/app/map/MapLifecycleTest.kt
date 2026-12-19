package de.quervia.app.map

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class MapLifecycleTest {
    private fun ownerIn(state: Lifecycle.State): Pair<LifecycleOwner, LifecycleRegistry> {
        lateinit var registry: LifecycleRegistry
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = registry
        }
        registry = LifecycleRegistry.createUnsafe(owner)
        registry.currentState = state
        return owner to registry
    }

    @Test fun attachingToAlreadyResumedOwnerStartsAndResumesExactlyOnce() {
        val events = mutableListOf<String>()
        val (owner, registry) = ownerIn(Lifecycle.State.RESUMED)
        val tracker = MapLifecycle(
            onStart = { events += "start" },
            onResume = { events += "resume" },
            onPause = { events += "pause" },
            onStop = { events += "stop" },
            onDestroy = { events += "destroy" }
        )
        val observer = LifecycleEventObserver { _, event -> tracker.onEvent(event) }
        registry.addObserver(observer)
        assertEquals(listOf("start", "resume"), events)

        registry.removeObserver(observer)
        tracker.dispose()
        assertEquals(listOf("start", "resume", "pause", "stop", "destroy"), events)
    }

    @Test fun disposalAfterNormalStopDoesNotRepeatPauseOrStop() {
        val events = mutableListOf<String>()
        val (owner, registry) = ownerIn(Lifecycle.State.CREATED)
        val tracker = MapLifecycle(
            onStart = { events += "start" },
            onResume = { events += "resume" },
            onPause = { events += "pause" },
            onStop = { events += "stop" },
            onDestroy = { events += "destroy" }
        )
        val observer = LifecycleEventObserver { _, event -> tracker.onEvent(event) }
        registry.addObserver(observer)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        registry.removeObserver(observer)
        tracker.dispose()
        tracker.dispose()

        assertEquals(listOf("start", "resume", "pause", "stop", "destroy"), events)
    }
}
