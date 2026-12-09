package de.quervia.app.car

import androidx.car.app.model.CarIcon
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.Turn
import java.time.ZonedDateTime

/**
 * Tells Android Auto when Quervia is navigating, so the car treats it as the active navigation app: it then routes the
 * announcements to the car's speakers, shows the next turn on the car's own displays and stops other navigation apps. When
 * the driver starts another navigation app, Android Auto asks to stop, and the phone's navigation ends ([onStop]). For
 * Google's review it can ask for a simulated drive ([onAutoDrive]).
 */
internal class CarNavigationLink(
    private val manager: NavigationManager,
    private val onStop: () -> Unit,
    private val onAutoDrive: () -> Unit,
    private val clock: () -> ZonedDateTime,
    private val icon: (Turn) -> CarIcon?
) {
    private var navigating = false

    init {
        manager.setNavigationManagerCallback(object : NavigationManagerCallback {
            // The phone's navigation ends, and with it this link through [show]; Android Auto takes the late "ended" calmly.
            override fun onStopNavigation() = onStop()

            override fun onAutoDriveEnabled() = onAutoDrive()
        })
    }

    /** Called for every state of the phone's navigation. */
    fun show(navigation: Navigation?) {
        val car = navigation?.takeIf { it.pace == Pace.CAR && !it.arrived }
        if (car == null) {
            end()
            return
        }
        if (!navigating) {
            manager.navigationStarted()
            navigating = true
        }
        carTrip(car, clock(), icon)?.let(manager::updateTrip)
    }

    /** When the car disconnects, or the navigation ends or arrives. */
    fun end() {
        if (!navigating) return
        navigating = false
        manager.navigationEnded()
    }

    fun close() {
        end()
        manager.clearNavigationManagerCallback()
    }
}
