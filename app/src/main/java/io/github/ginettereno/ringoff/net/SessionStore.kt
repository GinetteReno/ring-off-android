package io.github.ginettereno.ringoff.net

import android.content.Context
import androidx.core.content.edit

/**
 * App-private storage for the chosen server and its Ring Off session. The session is
 * kept per server address, including scheme, port and path, like the iPhone app does.
 * Backup and device transfer leave this file out (see data_extraction_rules.xml).
 */
internal class SessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var serverAddress: String?
        get() = prefs.getString(KEY_ADDRESS, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit { if (value == null) remove(KEY_ADDRESS) else putString(KEY_ADDRESS, value) }

    fun session(server: String, nowMillis: Long = System.currentTimeMillis()): Pair<String, Long>? {
        val token = prefs.getString(KEY_TOKEN + server, null) ?: return null
        val expiry = prefs.getLong(KEY_EXPIRY + server, 0)
        if (expiry <= nowMillis) {
            removeSession(server)
            return null
        }
        return token to expiry
    }

    fun saveSession(server: String, token: String, expiresAt: Long) = prefs.edit {
        putString(KEY_TOKEN + server, token)
        putLong(KEY_EXPIRY + server, expiresAt)
    }

    fun removeSession(server: String) = prefs.edit {
        remove(KEY_TOKEN + server)
        remove(KEY_EXPIRY + server)
    }

    private companion object {
        const val FILE = "ring_off_session"
        const val KEY_ADDRESS = "server_address"
        const val KEY_TOKEN = "session_token:"
        const val KEY_EXPIRY = "session_expiry:"
    }
}
