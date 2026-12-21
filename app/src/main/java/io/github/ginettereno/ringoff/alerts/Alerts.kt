package io.github.ginettereno.ringoff.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import io.github.ginettereno.ringoff.net.RingApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where alerts stand, for the line under the Alerts switch. */
sealed interface AlertsStatus {
    data object Off : AlertsStatus
    data object Connecting : AlertsStatus
    data object Listening : AlertsStatus
    data object Retrying : AlertsStatus
    data object Push : AlertsStatus
    data object PasswordRequired : AlertsStatus
    data object SignInRequired : AlertsStatus
    data object Unavailable : AlertsStatus

    /** Alerts are on but stopped until the person acts. */
    val stopped: Boolean get() = this == PasswordRequired || this == SignInRequired || this == Unavailable
}

/**
 * Doorbell and motion alerts. When the relay offers Google push and the phone has
 * Google Play services, they come through Google ([GooglePush], [PushService]).
 * Otherwise [AlertsService] holds the relay's /v1/alerts stream open. Either way
 * each alert becomes the same notification, and tapping it opens the app's launch
 * activity with [EXTRA_CAMERA_ID].
 */
object Alerts {
    /** The intent extra carrying the camera id when an alert is tapped. */
    const val EXTRA_CAMERA_ID = "io.github.ginettereno.ringoff.extra.CAMERA_ID"

    internal const val CHANNEL_DOORBELL = "doorbell"
    internal const val CHANNEL_ALERTS = "alerts"
    internal const val CHANNEL_CONNECTION = "connection"

    private const val TAG = "RingOffAlerts"
    private const val FILE = "alerts"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_STOPPED = "stopped"
    private const val STOPPED_PASSWORD = "password_required"
    private const val STOPPED_SIGN_IN = "sign_in_required"
    private const val STOPPED_UNAVAILABLE = "unavailable"

    private val current = MutableStateFlow<AlertsStatus>(AlertsStatus.Off)
    @Volatile private var loaded = false
    private val note = MutableStateFlow<String?>(null)
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deciding = Mutex()

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    /**
     * Turns alerts on or off. On, it starts at once, so call it while the app is on
     * screen. [api] is the server signed in now; this also hands alerts a new
     * session after signing in again.
     */
    fun setEnabled(context: Context, enabled: Boolean, api: RingApi?) {
        prefs(context).edit {
            putBoolean(KEY_ENABLED, enabled)
            remove(KEY_STOPPED)
        }
        if (!enabled) {
            context.stopService(Intent(context, AlertsService::class.java))
            publish(AlertsStatus.Off)
            note.value = null
            GooglePush.take(context)?.let { registration ->
                // Read the session now: changing server forgets it right after this.
                val cookie = api?.let { GooglePush.sessionCookie(context, it) }
                work.launch { GooglePush.unregister(context.applicationContext, registration, api, cookie) }
            }
            return
        }
        if (api == null || !api.hasSessionCookie()) {
            stop(context, AlertsStatus.PasswordRequired)
            return
        }
        if (GooglePush.isActive(context)) publish(AlertsStatus.Push) else startStream(context, reconnect = true)
        work.launch { choose(context.applicationContext, api) }
    }

    /**
     * For each time the app comes to the foreground: starts alerts again if Android
     * stopped them while the app was away, and moves between Google push and the
     * stream if the server gained or lost Google push.
     */
    fun ensureRunning(context: Context) {
        if (!isEnabled(context) || prefs(context).getString(KEY_STOPPED, null) != null) return
        if (!GooglePush.isActive(context)) startStream(context, reconnect = false)
        work.launch { choose(context.applicationContext, null) }
    }

    /** After a reboot or an app update. Google push needs nothing; Google wakes the app. */
    internal fun resumeAfterRestart(context: Context) {
        if (!isEnabled(context) || prefs(context).getString(KEY_STOPPED, null) != null) return
        if (!GooglePush.isActive(context)) startStream(context, reconnect = false)
    }

    /** Before signing out, while the session still works: Google push ends with it. */
    suspend fun signedOut(context: Context, api: RingApi) {
        val registration = deciding.withLock { GooglePush.take(context) } ?: return
        stop(context, AlertsStatus.SignInRequired)
        GooglePush.unregister(context.applicationContext, registration, api, null)
    }

    fun status(context: Context): StateFlow<AlertsStatus> {
        if (!loaded) {
            loaded = true
            current.value = savedStatus(context)
        }
        return current.asStateFlow()
    }

    /** Why Google push is not in use although the server offers it, when that is worth saying. */
    val pushNote: StateFlow<String?> = note.asStateFlow()

    internal fun publish(status: AlertsStatus) {
        loaded = true
        current.value = status
    }

    /** Alerts stay switched on but stop until the person signs in again or turns them off and on. */
    internal fun stop(context: Context, reason: AlertsStatus) {
        val saved = when (reason) {
            AlertsStatus.PasswordRequired -> STOPPED_PASSWORD
            AlertsStatus.Unavailable -> STOPPED_UNAVAILABLE
            else -> STOPPED_SIGN_IN
        }
        prefs(context).edit { putString(KEY_STOPPED, saved) }
        context.stopService(Intent(context, AlertsService::class.java))
        publish(reason)
    }

    /** The line under the Alerts switch. */
    fun describe(status: AlertsStatus): String = when (status) {
        AlertsStatus.Off -> "A notification when someone rings or a camera sees motion"
        AlertsStatus.Connecting -> "Connecting…"
        AlertsStatus.Listening -> "On. Alerts come through Ring Off’s own connection while this phone is online."
        AlertsStatus.Retrying -> "Can’t reach your Ring Off server. Trying again."
        AlertsStatus.Push -> "On. Alerts come through Google push."
        AlertsStatus.PasswordRequired -> "Set a password on your Ring Off server, then sign in to turn alerts on."
        AlertsStatus.SignInRequired -> "Sign in to your Ring Off server again to turn alerts back on."
        AlertsStatus.Unavailable -> "Alerts aren’t available on this Ring Off server. Its push relay needs the /v1/alerts route."
    }

    internal fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_DOORBELL, "Doorbell", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Someone rang a doorbell"
                },
                NotificationChannel(CHANNEL_ALERTS, "Motion and other alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Motion, people, low battery and lost connections"
                },
                NotificationChannel(CHANNEL_CONNECTION, "Alerts connection", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Shown while Ring Off stays connected to receive alerts"
                    setShowBadge(false)
                },
            )
        )
    }

    /**
     * Picks Google push or the stream from what the relay offers and the phone has,
     * and switches without a gap: the new way starts before the old one stops, and
     * an alert that comes both ways is shown once.
     */
    private suspend fun choose(context: Context, given: RingApi?) = deciding.withLock {
        if (!isEnabled(context) || prefs(context).getString(KEY_STOPPED, null) != null) return@withLock
        val api = given ?: RingApi.saved(context) ?: return@withLock
        // Without a session the stream says so; Google push has nothing to add.
        if (!api.hasSessionCookie()) return@withLock
        if (GooglePush.isActive(context) && GooglePush.server(context) != api.address) {
            GooglePush.unregister(context, GooglePush.take(context), null, null)
        }
        val current = if (GooglePush.isActive(context)) AlertWay.Push else AlertWay.Stream
        val offer = GooglePush.offer(context, api)
        val playServices = GooglePush.playServicesReady(context)
        val way = chooseWay(offer, playServices, current)
        Log.i(TAG, "Google push ${offer.describe()}, Google Play services ${if (playServices) "ready" else "not ready"}: $way")
        var problem: String? = null
        if (way == AlertWay.Push) {
            if (offer !is PushOffer.Offered) return@withLock
            when (val registration = GooglePush.register(context, api, offer.config)) {
                PushRegistration.Registered -> {
                    if (!isEnabled(context)) return@withLock GooglePush.unregister(context, GooglePush.take(context), api, null)
                    note.value = null
                    context.stopService(Intent(context, AlertsService::class.java))
                    publish(AlertsStatus.Push)
                    return@withLock
                }
                PushRegistration.GoogleFailed -> problem = PUSH_FAILED
                is PushRegistration.RelayRefused -> {
                    Log.w(TAG, "The relay refused Google push (HTTP ${registration.status})")
                    problem = RELAY_REFUSED
                }
                PushRegistration.Unreachable -> if (current == AlertWay.Push) return@withLock
                PushRegistration.SignedOut -> Unit
            }
        }
        note.value = problem
        val registration = GooglePush.take(context)
        startStream(context, reconnect = false)
        GooglePush.unregister(context, registration, api, null)
    }

    /** Starts the stream; with [reconnect], a running one reconnects with the session saved now. */
    private fun startStream(context: Context, reconnect: Boolean) {
        if (reconnect || current.value == AlertsStatus.Off || current.value == AlertsStatus.Push) publish(AlertsStatus.Connecting)
        val intent = Intent(context, AlertsService::class.java)
        if (reconnect) intent.action = AlertsService.RECONNECT
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: IllegalStateException) {
            // Android refuses a start from the background; the app tries again when it opens.
            Log.w(TAG, "Could not start the alerts stream: ${e.javaClass.simpleName}")
            publish(AlertsStatus.Retrying)
        }
    }

    private fun savedStatus(context: Context): AlertsStatus {
        if (!isEnabled(context)) return AlertsStatus.Off
        return when (prefs(context).getString(KEY_STOPPED, null)) {
            null -> if (GooglePush.isActive(context)) AlertsStatus.Push else AlertsStatus.Connecting
            STOPPED_PASSWORD -> AlertsStatus.PasswordRequired
            STOPPED_UNAVAILABLE -> AlertsStatus.Unavailable
            // Including reasons saved by 0.1.0 under names the release build had shortened.
            else -> AlertsStatus.SignInRequired
        }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private const val PUSH_FAILED = "Google push didn’t work on this phone, so alerts come through Ring Off’s own connection."
    private const val RELAY_REFUSED = "Your Ring Off server didn’t accept this phone for Google push, so alerts come through Ring Off’s own connection."
}
