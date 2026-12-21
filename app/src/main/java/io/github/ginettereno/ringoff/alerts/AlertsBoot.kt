package io.github.ginettereno.ringoff.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts listening again after a restart or an app update, if alerts were on. */
class AlertsBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Alerts.resumeAfterRestart(context)
        }
    }
}
