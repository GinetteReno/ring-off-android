package io.github.ginettereno.ringoff

import android.app.Application
import io.github.ginettereno.ringoff.alerts.GooglePush

class RingOffApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // A process Google starts for a push needs Firebase before the message is handled.
        GooglePush.restore(this)
    }
}
