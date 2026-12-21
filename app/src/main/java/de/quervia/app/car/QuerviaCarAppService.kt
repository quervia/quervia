package de.quervia.app.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.model.CarIcon
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import de.quervia.app.QuerviaApplication
import de.quervia.app.R
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.planner.PHONE_NAVIGATE
import de.quervia.app.planner.navigationRequest
import de.quervia.app.transit.clock
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Entry point for Android Auto. The car display only shows what the phone app does: the one [de.quervia.app.guidance.NavigationSession]
 * of the process. At start it asks once where the driver is, for the first view of the map; beyond that nothing here starts
 * location, asks a server or keeps data of its own.
 */
class QuerviaCarAppService : CarAppService() {
    /** Only Google's Android Auto hosts may bind, except in a development build, where the Desktop Head Unit must too. */
    override fun createHostValidator(): HostValidator = if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
        HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    } else {
        HostValidator.Builder(applicationContext).addAllowedHosts(R.array.car_hosts).build()
    }

    override fun onCreateSession(): Session = QuerviaCarSession()
}

internal class QuerviaCarSession : Session() {
    private var map: CarMap? = null
    private var planner: CarPlanner? = null
    private val screens get() = carContext.getCarService(ScreenManager::class.java)
    private var clock: () -> ZonedDateTime = { ZonedDateTime.now() }

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext as QuerviaApplication
        val session = app.navigation
        val clock = app.clock().also { this.clock = it }
        val planner =
            CarPlanner(
                { app.planningService(app.currentEndpoint()) },
                { PreferencesDestinationStore(app).load() },
                app::locationSource,
                session
            )
        this.planner = planner
        lateinit var screen: NavigationCarScreen
        val carMap = CarMap(carContext, { app.planningService(app.currentEndpoint()).mapStyle }) { screen.invalidate() }
        map = carMap
        screen = NavigationCarScreen(carContext, session, carMap, clock) {
            screens.push(DestinationsCarScreen(carContext, planner, carMap, lifecycleScope, clock))
        }
        val turnIcons = mutableMapOf<Int, CarIcon>()
        val link =
            CarNavigationLink(
                carContext.getCarService(NavigationManager::class.java),
                onStop = session::stop,
                onAutoDrive = { planner.autoDrive = true },
                clock = clock
            ) { turn ->
                turnIcon(
                    turn
                ).let { id -> turnIcons.getOrPut(id) { CarIcon.Builder(IconCompat.createWithResource(carContext, id)).build() } }
            }
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(carMap)
        // The map opens where the driver is: the last position, a new fix or the city of the IP address.
        lifecycleScope.launch { planner.startView(carMap::startAt) }
        lifecycleScope.launch {
            var shown: Any? = null
            session.state.combine(session.muted) { navigation, muted -> navigation to muted }.collect { (navigation, muted) ->
                link.show(navigation)
                carMap.show(navigation)
                // A fix every second moves the map; the templates are sent again only when something on them changes.
                val content = carScreenContent(navigation, muted, clock())
                if (content != shown) {
                    shown = content
                    screen.invalidate()
                }
            }
        }
        val receive: (NavigationRequest) -> Unit = ::showRequest
        app.carRequests.receiver = receive
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (app.carRequests.receiver === receive) app.carRequests.receiver = null
                link.close()
                carMap.release()
                map = null
            }
        })
        val pending = app.carRequests.take()
        val target = target(intent.request() ?: pending) ?: return screen
        screens.push(screen)
        return target
    }

    /** Another app, or the driver's voice, asks Quervia to navigate somewhere: plan there, or search for it. */
    override fun onNewIntent(intent: Intent) {
        intent.request()?.let(::showRequest)
    }

    private fun showRequest(request: NavigationRequest) {
        val screen = target(request) ?: return
        screens.popToRoot()
        screens.push(screen)
    }

    private fun Intent.request(): NavigationRequest? = when (action) {
        CarContext.ACTION_NAVIGATE, PHONE_NAVIGATE, Intent.ACTION_VIEW -> navigationRequest(dataString)
        else -> null
    }

    private fun target(request: NavigationRequest?): Screen? {
        val planner = planner ?: return null
        return when (request) {
            is NavigationRequest.Point -> RoutePreviewCarScreen(carContext, planner, map, lifecycleScope, clock, request.endpoint)
            is NavigationRequest.Search -> SearchCarScreen(carContext, planner, map, lifecycleScope, clock, request)
            null -> null
        }
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        map?.setDark(carContext.isDarkMode)
    }
}
