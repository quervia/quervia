package de.quervia.app.guidance

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import de.quervia.app.MainActivity
import de.quervia.app.QuerviaApplication
import de.quervia.app.R
import de.quervia.app.data.BicycleRoute
import de.quervia.app.transit.asColor
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.paletteFor
import java.time.ZonedDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps a started navigation running while the app is not on screen, with an ongoing notification that shows the next
 * turn and can end it. It stops itself on arrival or when the navigation ends; it never starts location on its own.
 */
class NavigationService : Service() {
    private val scope = MainScope()
    private var watching: Job? = null

    /** What the notification shows now; a fix every second must not repost an unchanged one. */
    private var shown: Any? = null

    /** The guidance's clock, which instrumentation tests fix: the notification says what the screen says. */
    private fun now(): ZonedDateTime = (application as QuerviaApplication).clock()()

    private fun shownOf(navigation: Navigation) = now().let {
        shownOf(guidanceView(navigation, muted = false, notificationsOff = false, it.toInstant()).notification, liveCard(navigation, it))
    }
    private val session get() = (application as QuerviaApplication).navigation
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        // A silent (IMPORTANCE_LOW) notification is hidden from the Pixel lock screen; importance is fixed per channel, so
        // the old one goes. The app speaks and vibrates itself, so the channel stays quiet.
        notifications.deleteNotificationChannel(OLD_CHANNEL)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Navigation", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Nächste Abbiegung oder Haltestelle während einer laufenden Navigation, auch auf dem Sperrbildschirm"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) session.stop()
        val current = session.state.value
        // Android requires startForeground after startForegroundService even when there is nothing left to show.
        val started = runCatching {
            val notification = notification(current ?: Navigation(BicycleRoute(emptyList(), 0.0, 0.0)))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(ID, notification)
            }
        }.isSuccess
        if (!started || current == null || current.arrived) {
            finish()
            return START_NOT_STICKY
        }
        if (watching == null) {
            watching = scope.launch {
                session.state.collectLatest { navigation ->
                    when {
                        navigation == null -> finish()
                        // "Ziel erreicht" is still being said. Without the service Android 17 silences it in the background.
                        navigation.arrived -> {
                            if (shownOf(navigation) != shown) notifications.notify(ID, notification(navigation))
                            delay(LAST_WORDS_MS)
                            finish()
                        }
                        shownOf(navigation) != shown -> notifications.notify(ID, notification(navigation))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @SuppressLint("InlinedApi") // CATEGORY_NAVIGATION is a plain string; older Android ignores a category it does not know.
    private fun notification(navigation: Navigation): Notification {
        val now = now()
        val text = guidanceView(navigation, muted = false, notificationsOff = false, now.toInstant()).notification
        val card = liveCard(navigation, now)
        shown = shownOf(text, card)
        val open = PendingIntent.getActivity(this, 0, launchIntentFor(this), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, NavigationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_navigation)
            .setContentTitle(text.first)
            .setContentText(text.second)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            // Readable without unlocking, like the voice that says the same out loud.
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Beenden", stop).build())
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setForegroundServiceBehavior(
                        Notification.FOREGROUND_SERVICE_IMMEDIATE
                    )
                }
            }
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    live(navigation, card)
                } else {
                    setProgress(card.max, card.progress, false)
                }
            }
            .build()
    }

    /** Android 16+: a Live Update, on top of the lock screen and as a chip in the status bar, with the trip as a bar. */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun Notification.Builder.live(navigation: Navigation, card: LiveCard) {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val (segmentColors, pointColors) = liveBarColors(navigation, card, dark = night)
        // Builder.setRequestPromotedOngoing is only in API 36.1; the extra it sets works the same (like NotificationCompat).
        addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        card.chip?.let { setShortCriticalText(it) }
        style = Notification.ProgressStyle()
            .setStyledByProgress(true)
            .setProgressSegments(
                card.segments.mapIndexed { index, segment ->
                    Notification.ProgressStyle.Segment(segment.length).setColor(segmentColors[index])
                }
            )
            .setProgressPoints(
                card.points.mapIndexed { index, point ->
                    Notification.ProgressStyle.Point(point).setColor(pointColors[index])
                }
            )
            .setProgress(card.progress)
    }

    companion object {
        const val ACTION_STOP = "de.quervia.app.STOP_NAVIGATION"
        internal const val CHANNEL = "navigation_live"
        internal const val OLD_CHANNEL = "navigation"

        /** Notification.EXTRA_REQUEST_PROMOTED_ONGOING (API 36.1): asks Android 16+ to show it as a Live Update. */
        const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val ID = 1
        private const val LAST_WORDS_MS = 8_000L
        private const val PERCENT = 100

        /** The bar moves in whole percent, so a repost follows the trip and not every fix. */
        private fun shownOf(text: Pair<String, String>, card: LiveCard) =
            Triple(text, card.chip, card.progress * PERCENT / card.max.coerceAtLeast(1))
    }
}

/** Opens the app via its launcher intent, falling back to an explicit [MainActivity] intent if package lookup returns null. */
internal fun launchIntentFor(context: Context): Intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    ?: Intent(context, MainActivity::class.java).apply {
        action = Intent.ACTION_MAIN
        addCategory(Intent.CATEGORY_LAUNCHER)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
    }

/**
 * Colours for the Live Update bar following DESIGN.md's Riding-Colour and Two-Themes rules: each upcoming or active
 * transit ride uses its own line colour, completed segments turn ridden grey, walks use the walk token, and any fallback
 * uses ink instead of a brand colour.
 */
internal fun liveBarColors(navigation: Navigation, card: LiveCard, dark: Boolean): Pair<List<Int>, List<Int>> {
    val palette = paletteFor(dark)
    val accent = palette.accent.toArgb()
    val walk = palette.walk.toArgb()
    val ridden = palette.ridden.toArgb()
    val legs = navigation.connection?.legs?.takeIf { it.size == card.segments.size }
    val currentLeg = when (val stage = navigation.transit?.stage) {
        is TransitStage.Walk -> stage.leg
        is TransitStage.Wait -> stage.leg
        is TransitStage.Ride -> stage.leg
        TransitStage.Arrived -> legs?.size ?: Int.MAX_VALUE
        null -> 0
    }
    val segmentColors = card.segments.mapIndexed { index, segment ->
        when {
            !segment.ride -> if (legs != null && index < currentLeg) ridden else walk
            legs != null && index < currentLeg -> ridden
            legs != null -> legs[index].lineColors().background.asColor().toArgb()
            else -> accent
        }
    }
    val rideColors = card.segments.indices
        .filter { card.segments[it].ride }
        .map { segmentColors[it] }
    val pointColors = card.points.indices.map { i -> rideColors.getOrElse(i) { accent } }
    return segmentColors to pointColors
}
