package io.github.ginettereno.ringoff.alerts

import android.annotation.SuppressLint
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.runBlocking

/**
 * Receives alerts through Google push. The relay sends data messages only, so
 * every alert reaches this code and is shown exactly like one from the stream.
 */
// Registration is by installation ID: onRegistered reports changes, not the deprecated onNewToken.
@SuppressLint("MissingFirebaseInstanceTokenRefresh")
class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        // A registration that outlived the Alerts switch says nothing. While the phone
        // moves to the stream, both may bring an alert; it is shown once.
        if (!Alerts.isEnabled(this)) return
        RelayAlert.fromData(message.data)?.let { AlertNotifications.post(this, it) }
    }

    // Called on a background thread that may block, also when Google gives the phone a new id.
    override fun onRegistered(installationId: String) = runBlocking { GooglePush.idChanged(applicationContext, installationId) }
}
