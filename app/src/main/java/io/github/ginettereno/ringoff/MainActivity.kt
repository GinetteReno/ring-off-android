package io.github.ginettereno.ringoff

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.ginettereno.ringoff.alerts.Alerts
import io.github.ginettereno.ringoff.ui.theme.RingOffTheme

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openAlert(intent)
        setContent { RingOffTheme { RingOffApp(model) } }
    }

    override fun onStart() {
        super.onStart()
        // Picks alerts up again if Android stopped them while the app was away.
        Alerts.ensureRunning(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openAlert(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The activity handles dark mode changes itself; the bar icons follow.
        enableEdgeToEdge()
    }

    /** A tapped alert carries its camera; open that camera's live view. */
    private fun openAlert(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val cameraId = intent.getStringExtra(Alerts.EXTRA_CAMERA_ID)?.takeIf { it.isNotBlank() } ?: return
        intent.removeExtra(Alerts.EXTRA_CAMERA_ID)
        model.openCameraFromAlert(cameraId)
    }
}
