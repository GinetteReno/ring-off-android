package io.github.ginettereno.ringoff.alerts

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.ginettereno.ringoff.net.RingApi

/**
 * The Alerts row in Settings: the switch, which way alerts come and how that is
 * going, and what Android needs from the person for them to work (notifications,
 * and for the stream, running in the background without battery optimisation).
 */
@Composable
fun AlertsSetting(api: RingApi) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(Alerts.isEnabled(context)) }
    val status by Alerts.status(context).collectAsState()
    val pushNote by Alerts.pushNote.collectAsState()
    var notifications by remember { mutableStateOf(notificationsAllowed(context)) }
    var notificationsRefused by remember { mutableStateOf(false) }
    var batteryExempt by remember { mutableStateOf(batteryExempt(context)) }
    var explainBattery by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { Alerts.ensureChannels(context) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        enabled = Alerts.isEnabled(context)
        notifications = notificationsAllowed(context)
        batteryExempt = batteryExempt(context)
    }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifications = notificationsAllowed(context)
        notificationsRefused = !granted
        if (granted) {
            enabled = true
            Alerts.setEnabled(context, true, api)
        }
    }

    fun turn(on: Boolean) {
        if (on && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        enabled = on
        Alerts.setEnabled(context, on, api)
    }

    Column {
        ListItem(
            headlineContent = { Text("Alerts") },
            supportingContent = {
                Text(
                    Alerts.describe(if (enabled) status else AlertsStatus.Off),
                    color = if (enabled && status.stopped) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
            modifier = Modifier.toggleable(enabled, role = Role.Switch) { turn(it) },
        )
        if (enabled && pushNote != null) {
            ListItem(headlineContent = { Text(pushNote!!, style = MaterialTheme.typography.bodyMedium) })
        }
        if ((enabled || notificationsRefused) && !notifications) {
            ListItem(
                headlineContent = { Text("Allow Ring Off notifications in Android settings.") },
                trailingContent = { TextButton(onClick = { openNotificationSettings(context) }) { Text("Open settings") } },
            )
        }
        // Google push wakes the phone itself; only the stream needs to stay awake.
        if (enabled && !batteryExempt && status != AlertsStatus.Push) {
            ListItem(
                headlineContent = { Text("Android may hold alerts back while the phone is idle.") },
                trailingContent = { TextButton(onClick = { explainBattery = true }) { Text("Keep on time") } },
            )
        }
    }

    if (explainBattery) {
        AlertDialog(
            onDismissRequest = { explainBattery = false },
            title = { Text("Keep alerts on time") },
            text = {
                Text(
                    "Ring Off keeps its own connection to your server instead of using Google’s push service. " +
                        "While the phone sits idle, Android can pause that connection to save battery, and alerts " +
                        "then arrive late. Letting Ring Off run in the background keeps the connection open, which " +
                        "uses some battery."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    explainBattery = false
                    askBatteryExemption(context)
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { explainBattery = false }) { Text("Not now") } },
        )
    }
}

private fun notificationsAllowed(context: Context) = NotificationManagerCompat.from(context).areNotificationsEnabled()

private fun batteryExempt(context: Context) =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

// Play's policy limits this request; the app is not distributed through Play, and
// without the exemption the alert connection can be paused while the phone is idle.
@SuppressLint("BatteryLife")
private fun askBatteryExemption(context: Context) {
    val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
    try {
        context.startActivity(ask)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}

private fun openNotificationSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    )
}
