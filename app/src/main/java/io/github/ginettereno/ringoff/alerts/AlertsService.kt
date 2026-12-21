package io.github.ginettereno.ringoff.alerts

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.ginettereno.ringoff.R
import io.github.ginettereno.ringoff.net.RingApi
import io.github.ginettereno.ringoff.net.SessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

private const val TAG = "RingOffAlerts"

/**
 * Holds the relay's /v1/alerts stream open while alerts are on, reconnecting with
 * backoff and whenever the phone changes network, and posts each alert. A
 * foreground service of type specialUse: nothing else fits a sideloaded app
 * keeping its own push connection, and it has no time limit on Android 14 and 15
 * and may start after boot.
 */
class AlertsService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listener: Job? = null
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networkChanged = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var call: Call? = null
    @Volatile private var network: Network? = null
    @Volatile private var sessionInUse: String? = null
    @Volatile private var listening = false

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // A new network: the old connection may be dead without knowing it.
            if (network != this@AlertsService.network) {
                this@AlertsService.network = network
                call?.cancel()
                networkChanged.trySend(Unit)
            }
        }

        override fun onLost(network: Network) {
            if (network == this@AlertsService.network) call?.cancel()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Alerts.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Google push brings alerts now; the stream would only repeat them.
        if (!Alerts.isEnabled(this) || GooglePush.isActive(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ONGOING, ongoing("Connecting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ONGOING, ongoing("Connecting…"))
            }
        } catch (e: IllegalStateException) {
            // Android refused a start from the background; the app restarts alerts when it opens.
            Log.w(TAG, "Could not start in the foreground: $e")
            stopSelf()
            return START_NOT_STICKY
        }
        if (listener == null) {
            network = connectivity.activeNetwork
            connectivity.registerDefaultNetworkCallback(networks)
            listener = scope.launch { listen() }
        } else if (intent?.action == RECONNECT) {
            // Only a new session needs a new connection; the app asks on every sign-in.
            if (savedSession() != sessionInUse) {
                call?.cancel()
            } else if (listening) {
                Alerts.publish(AlertsStatus.Listening)
            }
            networkChanged.trySend(Unit)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        listener?.let { connectivity.unregisterNetworkCallback(networks) }
        scope.cancel()
        call?.cancel()
        if (!Alerts.isEnabled(this)) Alerts.publish(AlertsStatus.Off)
        super.onDestroy()
    }

    private suspend fun listen() {
        var backoff = FIRST_RETRY
        while (coroutineContext.isActive) {
            // The saved session, read again each time: signing in again replaces it.
            val api = RingApi.saved(this)
            if (api == null || !api.hasSessionCookie()) return stopFor(AlertsStatus.SignInRequired)
            sessionInUse = savedSession()
            update(AlertsStatus.Connecting)
            when (val ended = stream(api)) {
                Ended.SignedOut -> return stopFor(AlertsStatus.SignInRequired)
                Ended.NoRoute -> return stopFor(AlertsStatus.Unavailable)
                is Ended.Dropped -> {
                    Log.i(TAG, "Stream ended: ${ended.reason}")
                    // A stream that was open is retried soon; failing to open one backs off.
                    if (ended.wasOpen) backoff = FIRST_RETRY
                }
            }
            update(AlertsStatus.Retrying)
            withTimeoutOrNull(backoff) { networkChanged.receive() }
            backoff = (backoff * 2).coerceAtMost(LAST_RETRY)
        }
    }

    /** Stops for good until the person acts, and says so where they will see it. */
    private fun stopFor(reason: AlertsStatus) {
        Log.i(TAG, "Stopped: $reason")
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val notice = NotificationCompat.Builder(this, Alerts.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle("Alerts stopped")
            .setContentText(Alerts.describe(reason))
            .setStyle(NotificationCompat.BigTextStyle().bigText(Alerts.describe(reason)))
            .setAutoCancel(true)
            .apply {
                if (launch != null) setContentIntent(PendingIntent.getActivity(this@AlertsService, 0, launch, PendingIntent.FLAG_IMMUTABLE))
            }
            .build()
        show(STOPPED, notice)
        Alerts.stop(this, reason)
    }

    private sealed interface Ended {
        data object SignedOut : Ended
        data object NoRoute : Ended
        class Dropped(val reason: String, val wasOpen: Boolean) : Ended
    }

    private fun stream(api: RingApi): Ended {
        // The relay sends a comment every 45 s; two missed ones mean the connection is gone.
        val client = api.client.newBuilder().readTimeout(2, TimeUnit.MINUTES).build()
        val call = client.newCall(api.alertsRequest())
        this.call = call
        networkChanged.tryReceive()
        var open = false
        try {
            call.execute().use { response ->
                val type = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
                when {
                    response.code == 401 || response.code == 403 -> return Ended.SignedOut
                    // A server without the relay's route answers 404, or a web page.
                    response.code == 404 || (response.isSuccessful && type != "text/event-stream") -> return Ended.NoRoute
                    !response.isSuccessful -> return Ended.Dropped("HTTP ${response.code}", false)
                }
                open = true
                listening = true
                update(AlertsStatus.Listening)
                val parser = EventStreamParser()
                val source = response.body.source()
                while (true) {
                    val line = source.readUtf8Line() ?: return Ended.Dropped("closed by the relay", true)
                    val event = parser.line(line) ?: continue
                    if (event.type == "alert") RelayAlert.parse(event.data)?.let { AlertNotifications.post(this, it) }
                }
            }
        } catch (e: IOException) {
            return Ended.Dropped(e.javaClass.simpleName, open)
        } finally {
            this.call = null
            listening = false
        }
    }

    private fun savedSession(): String? =
        RingApi.saved(this)?.let { SessionStore(this).session(it.address)?.first }

    private fun update(status: AlertsStatus) {
        if (Alerts.status(this).value == status || GooglePush.isActive(this)) return
        Alerts.publish(status)
        val text = when (status) {
            AlertsStatus.Listening -> "Listening for alerts"
            AlertsStatus.Retrying -> "Reconnecting…"
            else -> "Connecting…"
        }
        show(ONGOING, ongoing(text))
    }

    private fun ongoing(text: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        return NotificationCompat.Builder(this, Alerts.CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle("Ring Off alerts")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .apply {
                if (launch != null) setContentIntent(PendingIntent.getActivity(this@AlertsService, 0, launch, PendingIntent.FLAG_IMMUTABLE))
            }
            .build()
    }

    private fun show(id: Int, notification: Notification) = AlertNotifications.show(this, id, notification)

    internal companion object {
        /** Reconnect now, for example with a new session after signing in again. */
        const val RECONNECT = "io.github.ginettereno.ringoff.alerts.RECONNECT"

        private const val ONGOING = 1
        private const val STOPPED = 2
        private const val FIRST_RETRY = 2_000L
        private const val LAST_RETRY = 5 * 60_000L
    }
}
