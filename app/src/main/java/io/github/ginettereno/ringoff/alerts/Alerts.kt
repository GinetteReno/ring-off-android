package io.github.ginettereno.ringoff.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import io.github.ginettereno.ringoff.net.RingApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where alerts stand, for the line under the Alerts switch. */
sealed interface AlertsStatus {
    data object Off : AlertsStatus
    data object Connecting : AlertsStatus
    data object Listening : AlertsStatus
    data object Retrying : AlertsStatus
    data object PasswordRequired : AlertsStatus
    data object SignInRequired : AlertsStatus
    data object Unavailable : AlertsStatus

    /** Alerts are on but stopped until the person acts. */
    val stopped: Boolean get() = this == PasswordRequired || this == SignInRequired || this == Unavailable
}

/**
 * Doorbell and motion alerts without a push service: while the switch is on,
 * [AlertsService] holds the relay's /v1/alerts stream open and posts a
 * notification for each alert. Tapping one opens the app's launch activity with
 * [EXTRA_CAMERA_ID].
 */
object Alerts {
    /** The intent extra carrying the camera id when an alert is tapped. */
    const val EXTRA_CAMERA_ID = "io.github.ginettereno.ringoff.extra.CAMERA_ID"

    internal const val CHANNEL_DOORBELL = "doorbell"
    internal const val CHANNEL_ALERTS = "alerts"
    internal const val CHANNEL_CONNECTION = "connection"

    private const val FILE = "alerts"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_STOPPED = "stopped"

    private val current = MutableStateFlow<AlertsStatus>(AlertsStatus.Off)
    @Volatile private var loaded = false

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    /**
     * Turns alerts on or off. On, it starts listening at once, so call it while the
     * app is on screen. [api] is the server signed in now; the service itself
     * always uses the saved one, so this also restarts alerts after a new sign-in.
     */
    fun setEnabled(context: Context, enabled: Boolean, api: RingApi?) {
        prefs(context).edit {
            putBoolean(KEY_ENABLED, enabled)
            remove(KEY_STOPPED)
        }
        if (!enabled) {
            context.stopService(Intent(context, AlertsService::class.java))
            publish(AlertsStatus.Off)
            return
        }
        if (api == null || !api.hasSessionCookie()) {
            stop(context, AlertsStatus.PasswordRequired)
            return
        }
        start(context, reconnect = true)
    }

    /** Starts listening again if alerts are on and nothing stopped them. Safe to call on every app start. */
    fun ensureRunning(context: Context) {
        if (isEnabled(context) && prefs(context).getString(KEY_STOPPED, null) == null) start(context, reconnect = false)
    }

    fun status(context: Context): StateFlow<AlertsStatus> {
        if (!loaded) {
            loaded = true
            current.value = savedStatus(context)
        }
        return current.asStateFlow()
    }

    internal fun publish(status: AlertsStatus) {
        loaded = true
        current.value = status
    }

    /** Alerts stay switched on but stop until the person signs in again or turns them off and on. */
    internal fun stop(context: Context, reason: AlertsStatus) {
        prefs(context).edit { putString(KEY_STOPPED, reason.javaClass.simpleName) }
        context.stopService(Intent(context, AlertsService::class.java))
        publish(reason)
    }

    /** The line under the Alerts switch. */
    fun describe(status: AlertsStatus): String = when (status) {
        AlertsStatus.Off -> "A notification when someone rings or a camera sees motion"
        AlertsStatus.Connecting -> "Connecting…"
        AlertsStatus.Listening -> "On. Alerts arrive while this phone is online."
        AlertsStatus.Retrying -> "Can’t reach your Ring Off server. Trying again."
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

    /** Starts the service; with [reconnect], a running one reconnects with the session saved now. */
    private fun start(context: Context, reconnect: Boolean) {
        if (reconnect || current.value == AlertsStatus.Off) publish(AlertsStatus.Connecting)
        val intent = Intent(context, AlertsService::class.java)
        if (reconnect) intent.action = AlertsService.RECONNECT
        ContextCompat.startForegroundService(context, intent)
    }

    private fun savedStatus(context: Context): AlertsStatus {
        if (!isEnabled(context)) return AlertsStatus.Off
        return when (prefs(context).getString(KEY_STOPPED, null)) {
            AlertsStatus.PasswordRequired.javaClass.simpleName -> AlertsStatus.PasswordRequired
            AlertsStatus.SignInRequired.javaClass.simpleName -> AlertsStatus.SignInRequired
            AlertsStatus.Unavailable.javaClass.simpleName -> AlertsStatus.Unavailable
            else -> AlertsStatus.Connecting
        }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
