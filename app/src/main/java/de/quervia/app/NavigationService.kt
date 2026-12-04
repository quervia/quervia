package de.quervia.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Keeps a started navigation running while the app is not on screen, with an ongoing notification that shows the next
 * turn and can end it. It stops itself on arrival or when the navigation ends; it never starts location on its own.
 */
class NavigationService : Service() {
    private val scope = MainScope()
    private var watching: Job? = null
    /** What the notification shows now; a fix every second must not repost an unchanged one. */
    private var shown: Any? = null
    private val session get() = (application as OpenMapsApplication).navigation
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) session.stop()
        val current = session.state.value
        // Android requires startForeground after startForegroundService even when there is nothing left to show.
        val started = runCatching {
            val notification = notification(current ?: Navigation(BicycleRoute(emptyList(), 0.0, 0.0)))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(ID, notification)
        }.isSuccess
        if (!started || current == null || current.arrived) {
            finish()
            return START_NOT_STICKY
        }
        if (watching == null) watching = scope.launch {
            session.state.collectLatest { navigation ->
                when {
                    navigation == null -> finish()
                    // "Ziel erreicht" is still being said. Without the service Android 17 silences it in the background (#159).
                    navigation.arrived -> {
                        if (shownOf(navigation) != shown) notifications.notify(ID, notification(navigation))
                        delay(LAST_WORDS_MS)
                        finish()
                    }
                    shownOf(navigation) != shown -> notifications.notify(ID, notification(navigation))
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

    private fun notification(navigation: Navigation): Notification {
        val now = ZonedDateTime.now(PlanningZone)
        val text = texts(navigation, now)
        val card = liveCard(navigation, now)
        shown = shownOf(text, card)
        // A silent (IMPORTANCE_LOW) notification is hidden from the Pixel lock screen; importance is fixed per channel, so
        // the old one goes (#165). The app speaks and vibrates itself, so the channel stays quiet.
        notifications.deleteNotificationChannel(OLD_CHANNEL)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Navigation", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Nächste Abbiegung oder Haltestelle während einer laufenden Navigation, auch auf dem Sperrbildschirm"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        val open = PendingIntent.getActivity(this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, NavigationService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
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
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) live(card) else setProgress(card.max, card.progress, false) }
            .build()
    }

    /** Android 16+: a Live Update, on top of the lock screen and as a chip in the status bar, with the trip as a bar. */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun Notification.Builder.live(card: LiveCard) {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val ride = if (night) RIDE_NIGHT else RIDE_DAY
        val foot = if (night) FOOT_NIGHT else FOOT_DAY
        // Builder.setRequestPromotedOngoing is only in API 36.1; the extra it sets works the same (like NotificationCompat).
        addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        card.chip?.let { setShortCriticalText(it) }
        style = Notification.ProgressStyle()
            .setStyledByProgress(true)
            .setProgressSegments(card.segments.map { Notification.ProgressStyle.Segment(it.length).setColor(if (it.ride) ride else foot) })
            .setProgressPoints(card.points.map { Notification.ProgressStyle.Point(it).setColor(ride) })
            .setProgress(card.progress)
    }

    companion object {
        private fun clock(at: java.time.Instant) = String.format(Locale.GERMANY, "%02d:%02d", at.atZone(PlanningZone).hour, at.atZone(PlanningZone).minute)

        fun transitTexts(transit: TransitProgress, destination: String?, now: ZonedDateTime): Pair<String, String> {
            val ending = "Ankunft ca. ${clock(transit.arrival)}${destination?.let { " · $it" }.orEmpty()}"
            transit.problem?.let { return it.text to ending }
            val title = when (val stage = transit.stage) {
                is TransitStage.Walk -> stage.progress?.takeIf { !it.arrived }?.let { "${distanceLabel(it.metersToNext)} · ${it.next.instruction()}" }
                    ?: stage.goal()
                is TransitStage.Wait -> "${lineOf(stage.ride)} um ${clock(stage.departure)}" +
                    "${stage.ride.from?.platform?.let { " · Gleis $it" }.orEmpty()} · " +
                    java.time.Duration.between(now.toInstant(), stage.departure).toMinutes().let { if (it < 1) "jetzt" else "in $it Min." }
                is TransitStage.Ride -> if (stage.exitSoon) "Gleich aussteigen: ${stage.ride.to?.name ?: ""}".trim()
                    else if (stage.getOffNext) "Nächste Haltestelle aussteigen: ${stage.ride.to?.name ?: ""}".trim()
                    else "Noch ${stage.stopsLeft} Halte bis ${stage.ride.to?.name ?: "zum Ausstieg"}"
                TransitStage.Arrived -> "Ziel erreicht"
            }
            return title to ending
        }

        const val ACTION_STOP = "de.quervia.app.STOP_NAVIGATION"
        private const val CHANNEL = "navigation_live"
        private const val OLD_CHANNEL = "navigation"
        /** Notification.EXTRA_REQUEST_PROMOTED_ONGOING (API 36.1): asks Android 16+ to show it as a Live Update. */
        const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private val RIDE_DAY = 0xff1f7a45.toInt()
        private val RIDE_NIGHT = 0xff5fc28f.toInt()
        private val FOOT_DAY = 0xff9aa29c.toInt()
        private val FOOT_NIGHT = 0xff7d867f.toInt()
        private const val ID = 1
        private const val LAST_WORDS_MS = 8_000L

        /** The bar moves in whole percent, so a repost follows the trip and not every fix. */
        private fun shownOf(text: Pair<String, String>, card: LiveCard) = Triple(text, card.chip, card.progress * 100 / card.max.coerceAtLeast(1))
        private fun shownOf(navigation: Navigation) = ZonedDateTime.now(PlanningZone).let { shownOf(texts(navigation, it), liveCard(navigation, it)) }

        fun texts(navigation: Navigation, now: ZonedDateTime = ZonedDateTime.now(PlanningZone)): Pair<String, String> {
            navigation.routeNotice?.let { return it to (navigation.destination?.let { "Ziel: $it" } ?: "Navigation läuft") }
            navigation.transit?.let { transit -> return transitTexts(transit, navigation.destination, now) }
            val progress = navigation.progress ?: return "Navigation läuft" to "Warte auf Standort …"
            if (progress.arrived) return "Ziel erreicht" to (navigation.destination ?: "Navigation beendet")
            val arrival = now.plusSeconds(progress.remainingSeconds.toLong())
            val to = navigation.destination?.let { " bis $it" }.orEmpty()
            return "${distanceLabel(progress.metersToNext)} · ${progress.next.instruction()}" to
                String.format(Locale.GERMANY, "Ankunft ca. %02d:%02d · %s%s", arrival.hour, arrival.minute, distanceLabel(progress.remainingMeters), to)
        }
    }
}
