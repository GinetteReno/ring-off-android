package io.github.ginettereno.ringoff.alerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.ginettereno.ringoff.R
import java.util.concurrent.atomic.AtomicInteger

/** What an alert's notification says, where it goes, and what a tap opens. */
internal data class AlertContent(
    val channel: String,
    val title: String,
    val text: String,
    val highPriority: Boolean,
    val cameraId: String?,
) {
    companion object {
        fun of(alert: RelayAlert) = AlertContent(
            channel = if (alert.isDoorbell) Alerts.CHANNEL_DOORBELL else Alerts.CHANNEL_ALERTS,
            title = alert.title,
            text = alert.body,
            highPriority = alert.isDoorbell,
            cameraId = alert.cameraId,
        )
    }
}

/**
 * The ids of the alerts shown lately. While the phone moves between the stream
 * and Google push an alert can arrive both ways; it is shown once.
 */
internal class RecentAlerts(private val capacity: Int = 64) {
    private val ids = ArrayDeque<String>()

    /** True the first time an id is offered. Alerts without an id are always new. */
    @Synchronized
    fun firstTime(id: String?): Boolean {
        if (id == null) return true
        if (id in ids) return false
        ids.addLast(id)
        if (ids.size > capacity) ids.removeFirst()
        return true
    }
}

/** Posts alert notifications the same way whichever way the alert came. */
internal object AlertNotifications {
    private const val TAG = "RingOffAlerts"
    private val recent = RecentAlerts()
    private val nextId = AtomicInteger((System.currentTimeMillis() / 1000 % 1_000_000).toInt() + 100)

    fun post(context: Context, alert: RelayAlert) {
        if (!recent.firstTime(alert.id)) return
        Log.i(TAG, "Alert: ${alert.title}")
        val content = AlertContent.of(alert)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component ?: return
        val open = Intent(Intent.ACTION_MAIN)
            .setComponent(launch)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { content.cameraId?.let { putExtra(Alerts.EXTRA_CAMERA_ID, it) } }
        val id = nextId.incrementAndGet()
        Alerts.ensureChannels(context)
        val notification = NotificationCompat.Builder(context, content.channel)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setPriority(if (content.highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        show(context, id, notification)
    }

    /** Posts a notification if Android lets the app; without permission it would be dropped anyway. */
    @SuppressLint("MissingPermission")
    fun show(context: Context, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            NotificationManagerCompat.from(context).notify(id, notification)
        }
    }
}
