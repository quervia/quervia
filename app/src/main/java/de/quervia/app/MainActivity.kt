package de.quervia.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import de.quervia.app.data.AndroidLocationSource
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.HttpPlanningService
import de.quervia.app.data.LocationSource
import de.quervia.app.data.PlanningService
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.data.RouteLink
import de.quervia.app.data.SharedRoute
import de.quervia.app.data.SharedTransitPreferences
import de.quervia.app.guidance.DeviceGuidance
import de.quervia.app.guidance.Guidance
import de.quervia.app.guidance.NavigationScreen
import de.quervia.app.guidance.NavigationService
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.map.LocalMapObstacles
import de.quervia.app.map.MapObstacles
import de.quervia.app.map.OfflineRoute
import de.quervia.app.map.mapRequests
import de.quervia.app.planner.CAR_NAVIGATE
import de.quervia.app.planner.EndpointDialog
import de.quervia.app.planner.GOOGLE_NAVIGATION
import de.quervia.app.planner.Grant
import de.quervia.app.planner.LocationAction
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.planner.PHONE_NAVIGATE
import de.quervia.app.planner.Permissions
import de.quervia.app.planner.PlannerScreen
import de.quervia.app.planner.PlannerStores
import de.quervia.app.planner.PlannerViewModel
import de.quervia.app.planner.navigationRequest
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.departureNow
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.QuerviaTheme
import de.quervia.app.ui.wideWindow
import java.time.ZonedDateTime
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil

open class QuerviaApplication : Application() {
    internal val carRequests = CarRequests()

    override fun onCreate() {
        super.onCreate()
        startMaps()
    }

    // MapLibre's native library does not load in JVM tests; they start the application without it.
    protected open fun startMaps() {
        MapLibre.getInstance(this)
        // Tile URLs carry z/x/y; MapLibre logs them for failed and cancelled requests, which puts the viewed area into the system log.
        HttpRequestUtil.setLogEnabled(false)
        HttpRequestUtil.setOkHttpClient(mapRequests(::currentEndpoint))
    }

    // A deterministic adapter is injected only by in-process instrumentation tests.
    internal var testService: PlanningService? = null
        set(value) {
            field = value
            // What another service told of its rides does not hold for this one.
            rides = liveRides()
        }
    internal fun planningService(endpoint: String): PlanningService = testService ?: HttpPlanningService(endpoint)

    // Instrumentation tests fix "now" so default dates and day changes are deterministic.
    internal var testClock: (() -> ZonedDateTime)? = null
    internal fun clock(): () -> ZonedDateTime = testClock ?: { departureNow() }

    // Instrumentation tests let live data grow old without waiting.
    internal var testElapsed: (() -> Long)? = null

    /** What the service last told of each ride; the planning and the guidance, which outlives every screen, both go by it. */
    internal var rides = liveRides()
        private set

    private fun liveRides() = LiveRides({ clock()().toInstant().toEpochMilli() }) { testElapsed?.invoke() ?: SystemClock.elapsedRealtime() }

    // How often a stop's departures are asked again while its view is in front; instrumentation tests shorten it.
    internal var stopReloadMillis = de.quervia.app.place.STOP_RELOAD_MILLIS

    // Instrumentation tests simulate location states, and answer in place of the system's permission dialog (asked for these grants).
    internal var testLocation: LocationSource? = null
    internal var testPermissionDialog: ((Set<Grant>) -> Unit)? = null
    internal fun locationSource(): LocationSource = testLocation ?: AndroidLocationSource(this)

    // JVM tests draw this in the place of every map (MapPlace).
    internal var testMap: (@Composable (Modifier) -> Unit)? = null

    private val offlineRoute by lazy { OfflineRoute(this) }

    // Downloads through MapLibre's native library, so JVM tests go without it like without startMaps.
    internal open fun keepMapAlong(route: BicycleRoute) =
        currentEndpoint().let { offlineRoute.prepare(route, planningService(it).mapStyle, it) }

    internal fun currentEndpoint(): String = getSharedPreferences("configuration", MODE_PRIVATE)
        .getString("endpoint", BuildConfig.DEFAULT_ENDPOINT)!!

    // Instrumentation tests record announcements instead of speaking and vibrating.
    internal var testGuidance: Guidance? = null

    internal val navigation by lazy {
        val settings = getSharedPreferences("navigation", MODE_PRIVATE)
        NavigationSession(
            onStart = {
                // Only reachable from a tap on "Begleiten" in the foreground; if Android still refuses, guidance continues on screen.
                runCatching { startForegroundService(Intent(this, NavigationService::class.java)) }
            },
            guidance = { testGuidance ?: DeviceGuidance(this) },
            muted = settings.getBoolean("muted", false),
            clock = { clock()().toInstant().toEpochMilli() },
            saveMuted = { settings.edit { putBoolean("muted", it) } },
            onRoute = { route -> keepMapAlong(route) },
            onEnd = { offlineRoute.clear() }
        )
    }
}

class MainActivity : ComponentActivity() {
    /** A route from a link still to be shown; handed to the planner once it exists. */
    private var sharedRoute by mutableStateOf<SharedRoute?>(null)

    /** A navigation request from another app or the Assistant, handed to the planner like [sharedRoute]. */
    private var askedDestination by mutableStateOf<NavigationRequest?>(null)

    private fun receive(intent: Intent?) {
        if (intent == null) return
        // Reopened from the recent apps, the app is handed its first intent again; that route was shown back then.
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val route = RouteLink.parse(intent.dataString, intent.getStringExtra(RouteLink.EXTRA))
                // A geo: link only shows a place; google.navigation asks to drive there, as the NAVIGATE actions do.
                if (route != null) sharedRoute = route else receiveDestination(intent, toCar = intent.data?.scheme == GOOGLE_NAVIGATION)
            }
            CAR_NAVIGATE, PHONE_NAVIGATE -> receiveDestination(intent, toCar = true)
        }
    }

    private fun receiveDestination(intent: Intent, toCar: Boolean) {
        navigationRequest(intent.dataString)?.let {
            askedDestination = it
            if (toCar) (application as QuerviaApplication).carRequests.offer(it)
        }
    }

    // No setIntent: the link is taken here once, and getIntent() keeps the start intent (ActivityScenario, too, follows
    // the activity by it and loses it otherwise).
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only on a fresh start: after a rotation or a return from the background the route was taken already.
        if (savedInstanceState == null) receive(intent)
        val prefs = getSharedPreferences("configuration", MODE_PRIVATE)
        setContent {
            val inputMode = plannerInputMode()
            // Reapply after every composition because opening a link can reset the window mode.
            SideEffect { window.setSoftInputMode(inputMode) }
            var endpoint by rememberSaveable { mutableStateOf(prefs.getString("endpoint", BuildConfig.DEFAULT_ENDPOINT)!!) }
            val app = application as QuerviaApplication
            val service = remember(endpoint) { app.planningService(endpoint) }
            val model = viewModel<PlannerViewModel>(
                factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = PlannerViewModel(
                        service,
                        PlannerStores(PreferencesDestinationStore(app), SharedTransitPreferences(app), app.rides),
                        app.navigation,
                        app.locationSource(),
                        Permissions({ notificationsAllowed(app) }, extras.createSavedStateHandle()),
                        app.clock()
                    ) as T
                }
            )
            val state by model.state.collectAsStateWithLifecycle()
            var settings by rememberSaveable { mutableStateOf(false) }
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            // The grant can change in the system settings while the app is in the background.
            LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { model.refreshAccess() } }
            val navigating = state.navigation != null
            // Only in front and only with a grant; a running navigation has its own fixes.
            LaunchedEffect(state.locationGranted, navigating) {
                if (!state.locationGranted || navigating) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.followPosition() }
            }
            // The system's permission dialog, only ever opened by a tap that needs the position: precise and approximate are
            // both offered. Tests answer in its place.
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.answered() }
            val ask = { action: LocationAction ->
                val grants = model.request(action)
                if (grants.isNotEmpty()) {
                    app.testPermissionDialog?.let { answer ->
                        answer(grants)
                        model.answered()
                    }
                        ?: permission.launch(grants.flatMap(Grant::permissions).toTypedArray())
                }
            }
            QuerviaTheme {
                Surface(Modifier.fillMaxSize(), color = Quervia.colors.ground) {
                    LaunchedEffect(sharedRoute) {
                        sharedRoute?.let {
                            model.openShared(it)
                            sharedRoute = null
                        }
                    }
                    LaunchedEffect(askedDestination) {
                        askedDestination?.let {
                            model.openRequest(it)
                            askedDestination = null
                        }
                    }
                    // After a route from a link, so the map frames that route instead of moving to the user.
                    LaunchedEffect(Unit) { model.showWhereTheUserIs() }
                    // The controls over the map, which its stop names and pills keep clear of.
                    val obstacles = remember { MapObstacles() }
                    CompositionLocalProvider(LocalMapObstacles provides obstacles) {
                        val navigation = state.navigation
                        if (navigation != null) {
                            NavigationScreen(
                                navigation, service.mapStyle, app.navigation, model::stopNavigation, model::replanTransit,
                                model::adoptConnection, model::dismissReplan, model::searchAgainFromHere, model.now
                            )
                        } else {
                            PlannerScreen(
                                state,
                                service.mapStyle,
                                model,
                                useLocation = { ask(LocationAction.Start) },
                                centerOnPosition = { ask(LocationAction.Center) },
                                navigate = { ask(LocationAction.Guide(it)) }
                            ) { settings = true }
                        }
                    }
                    if (settings) {
                        EndpointDialog(endpoint, onDismiss = { settings = false }) { next ->
                            endpoint = next
                            prefs.edit { putString("endpoint", next) }
                            val app = application as QuerviaApplication
                            // What another service told of its rides does not hold for this one.
                            app.rides.forget()
                            model.configure(app.planningService(next))
                            settings = false
                        }
                    }
                }
            }
        }
    }
}

/** What the system dialog asks for a grant; notifications exist as a grant from Android 13 on, and are allowed before. */
@get:SuppressLint("InlinedApi") // A plain string, inlined at compile time; the grant is asked for only from Android 13 on.
private val Grant.permissions get() = when (this) {
    Grant.LOCATION -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    Grant.NOTIFICATIONS -> listOf(Manifest.permission.POST_NOTIFICATIONS)
}

internal fun notificationsAllowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

// Panning would push the wide layout's search fields under the status bar.
@Composable
internal fun plannerInputMode() = if (wideWindow()) SOFT_INPUT_ADJUST_RESIZE else SOFT_INPUT_ADJUST_UNSPECIFIED

/** Activity and projected session share a process and dispatch intents on the main thread. */
internal class CarRequests(private val now: () -> Long = SystemClock::elapsedRealtime) {
    var receiver: ((NavigationRequest) -> Unit)? = null
    private var pending: Pair<Long, NavigationRequest>? = null

    /** The car only guides by car: a way on foot stays on the phone, and a request still waiting for the car is out of date with it. */
    fun offer(request: NavigationRequest) {
        if (request.mode == TravelMode.WALK) {
            pending = null
            return
        }
        val active = receiver
        if (active == null) pending = now() to request else active(request)
    }

    // Allow time for the host to bind, without replaying a phone search on a later drive.
    fun take(): NavigationRequest? {
        val last = pending
        pending = null
        return last?.takeIf { now() - it.first < BIND_WINDOW_MS }?.second
    }

    private companion object {
        const val BIND_WINDOW_MS = 30_000L
    }
}
