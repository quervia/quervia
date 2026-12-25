package de.quervia.app.car

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import de.quervia.app.R
import de.quervia.app.guidance.DONE
import de.quervia.app.guidance.FINISH
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.guidanceView
import java.time.ZonedDateTime

/** What the car screen asks of the map behind it; [CarMap] on the car, a recorder in tests. */
internal interface CarMapControls {
    /** True while the map follows the car; panning ends that until [recenter]. */
    val following: Boolean
    fun recenter()
    fun zoomBy(steps: Double)
}

/**
 * The one screen on the car display: the map with the started car navigation, or a hint how to start one. The navigation
 * itself stays the phone's [NavigationSession]; this screen only shows it, and "Beenden" ends it there.
 */
internal class NavigationCarScreen(
    carContext: CarContext,
    private val session: NavigationSession,
    private val map: CarMapControls,
    private val clock: () -> ZonedDateTime,
    /** Opens the destination choice in the car; offered only while nothing is navigating. */
    private val chooseDestination: (() -> Unit)? = null
) : Screen(carContext) {
    private val icons = mutableMapOf<Int, CarIcon>()

    init {
        // Started is in view on the car's display: Quervia is in front there, or beside another app, and no other screen covers this one.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = session.shownInCar(this@NavigationCarScreen)

            override fun onStop(owner: LifecycleOwner) = session.goneFromCar(this@NavigationCarScreen)
        })
    }

    private fun icon(@DrawableRes id: Int, tinted: Boolean = true): CarIcon = icons.getOrPut(if (tinted) id else -id) {
        CarIcon.Builder(IconCompat.createWithResource(carContext, id)).apply { if (tinted) setTint(CarColor.DEFAULT) }.build()
    }

    // Manoeuvre arrows keep their own white; the routing card is dark in both designs.
    private val arrow: (Turn) -> CarIcon? = { icon(turnIcon(it), tinted = false) }

    override fun onGetTemplate(): Template {
        val navigation = session.state.value
        val car = navigation?.takeIf { it.pace == Pace.CAR }
        val builder = NavigationTemplate.Builder()
            .setActionStrip(actions(navigation, car))
            .setMapActionStrip(mapActions())
            // Pan mode only switches the host's gesture handling; the map hears the gestures through its surface callback.
            .setPanModeListener { }
        val progress = car?.progress
        when {
            navigation == null -> builder.setNavigationInfo(message(IDLE_TITLE, IDLE_TEXT))
            car == null -> builder.setNavigationInfo(message(OTHER_TITLE, OTHER_TEXT))
            // Arrived or replanning, the car says what the phone's notification says.
            car.arrived || car.routeNotice != null -> guidanceView(
                car,
                muted = false,
                notificationsOff = false,
                clock().toInstant()
            ).notification
                .let { (title, text) -> builder.setNavigationInfo(message(title, text)) }
            progress == null -> builder.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
            else -> builder.setNavigationInfo(
                routingInfo(progress, arrow)
            ).setDestinationTravelEstimate(destinationEstimate(progress, clock()))
        }
        return builder.build()
    }

    private fun message(title: String, text: String?) = MessageInfo.Builder(title).apply { text?.let { setText(it) } }.build()

    private fun actions(navigation: Navigation?, car: Navigation?): ActionStrip {
        val muted = session.muted.value
        return ActionStrip.Builder()
            .apply {
                val choose = chooseDestination
                if (navigation == null && choose != null) {
                    addAction(
                        Action.Builder().setTitle("Ziel").setOnClickListener { choose() }.build()
                    )
                }
                if (car != null) {
                    addAction(
                        Action.Builder().setTitle(if (car.arrived) DONE else FINISH).setOnClickListener {
                            session.stop()
                        }.build()
                    )
                }
            }
            .addAction(
                Action.Builder()
                    .setIcon(icon(if (muted) R.drawable.ic_car_sound_off else R.drawable.ic_car_sound_on))
                    .setOnClickListener {
                        session.toggleMute()
                        invalidate()
                    }
                    .build()
            )
            .build()
    }

    private fun mapActions(): ActionStrip = ActionStrip.Builder()
        .addAction(Action.PAN)
        .apply {
            if (!map.following) {
                addAction(
                    Action.Builder().setIcon(icon(R.drawable.ic_car_recenter)).setOnClickListener {
                        map.recenter()
                        invalidate()
                    }.build()
                )
            }
        }
        .addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_zoom_in)).setOnClickListener { map.zoomBy(1.0) }.build())
        .addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_zoom_out)).setOnClickListener { map.zoomBy(-1.0) }.build())
        .build()

    companion object {
        const val IDLE_TITLE = "Keine Autonavigation"

        // Short: the smallest car displays show only about forty characters here.
        const val IDLE_TEXT = "„Ziel“ antippen oder am Handy starten."
        const val OTHER_TITLE = "Navigation läuft am Handy"
        const val OTHER_TEXT = "Im Auto erscheinen nur Autorouten."
    }
}
