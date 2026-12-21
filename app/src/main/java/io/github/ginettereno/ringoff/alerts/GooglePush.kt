package io.github.ginettereno.ringoff.alerts

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import io.github.ginettereno.ringoff.net.RingApi
import io.github.ginettereno.ringoff.net.SessionStore
import io.github.ginettereno.ringoff.net.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The Firebase project a relay offers for Google push: the values the
 * google-services Gradle plugin would otherwise have built into the app. They
 * are public; the relay hands them only to signed-in phones.
 */
@Serializable
internal data class PushConfig(
    @SerialName("project_id") val projectId: String,
    @SerialName("application_id") val applicationId: String,
    @SerialName("api_key") val apiKey: String,
    @SerialName("sender_id") val senderId: String,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): PushConfig? = runCatching { json.decodeFromString(serializer(), text) }
            .getOrNull()?.takeIf { config -> listOf(config.projectId, config.applicationId, config.apiKey, config.senderId).none { it.isBlank() } }
    }
}

/** What the relay says about Google push. */
internal sealed interface PushOffer {
    data class Offered(val config: PushConfig) : PushOffer
    data object NotOffered : PushOffer
    data object SignedOut : PushOffer

    /** No answer now, for example offline: whatever works keeps working. */
    data object Unknown : PushOffer

    fun describe(): String = when (this) {
        is Offered -> "offered"
        NotOffered -> "not offered"
        SignedOut -> "needs a session"
        Unknown -> "unknown for now"
    }
}

internal enum class AlertWay { Push, Stream }

/** Google push when the relay offers it and the phone can take it; the stream otherwise. */
internal fun chooseWay(offer: PushOffer, playServices: Boolean, current: AlertWay): AlertWay = when (offer) {
    is PushOffer.Offered -> if (playServices) AlertWay.Push else AlertWay.Stream
    PushOffer.Unknown -> current
    PushOffer.NotOffered, PushOffer.SignedOut -> AlertWay.Stream
}

/** How registering for Google push went. */
internal sealed interface PushRegistration {
    data object Registered : PushRegistration
    data object GoogleFailed : PushRegistration
    data class RelayRefused(val status: Int) : PushRegistration
    data object SignedOut : PushRegistration
    data object Unreachable : PushRegistration
}

/**
 * Google push through the server owner's own Firebase project. Firebase starts
 * only here, from the relay's values, never from a file built into the app, so
 * the app talks to Google only once a server offers Google push and alerts are
 * on. The registration is saved, so a process that Google starts for a message
 * can set Firebase up again before the message is handled.
 */
internal object GooglePush {
    private const val TAG = "RingOffAlerts"
    private const val FILE = "google_push"
    private const val KEY_SERVER = "server"
    private const val KEY_PROJECT = "project_id"
    private const val KEY_APP = "application_id"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_SENDER = "sender_id"
    private const val KEY_FID = "fid"
    private val json = "application/json".toMediaType()
    private const val MIN_PLAY_SERVICES = 261_200_000

    /** True while this phone is registered for Google push. */
    fun isActive(context: Context): Boolean = prefs(context).getString(KEY_FID, null) != null

    /** The server address the registration belongs to. */
    fun server(context: Context): String? = prefs(context).getString(KEY_SERVER, null)

    /** For Application.onCreate. */
    fun restore(context: Context) {
        val config = savedConfig(context) ?: return
        try {
            firebase(context, config)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not set up Google push again: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Google Play services present and recent enough. Without them the stream is
     * used and nothing is said. Registering by installation ID needs Google Play
     * services 26.12 or later: firebase-messaging 26's cloud-messaging client asks
     * for 261200000, and with an older one register() never finishes. Check this
     * again when firebase-messaging is updated.
     */
    fun playServicesReady(context: Context): Boolean =
        GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context, MIN_PLAY_SERVICES) == ConnectionResult.SUCCESS

    suspend fun offer(context: Context, api: RingApi): PushOffer {
        val url = api.url("v1", "push", "android").newBuilder().addQueryParameter("package", context.packageName).build()
        return try {
            api.client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).await().use { response ->
                when (response.code) {
                    200 -> withContext(Dispatchers.IO) { response.body.string() }.let(PushConfig::parse)
                        ?.let { PushOffer.Offered(it) } ?: PushOffer.NotOffered
                    404 -> PushOffer.NotOffered
                    401, 403 -> PushOffer.SignedOut
                    else -> PushOffer.Unknown
                }
            }
        } catch (_: IOException) {
            PushOffer.Unknown
        }
    }

    suspend fun register(context: Context, api: RingApi, config: PushConfig): PushRegistration {
        if (isActive(context) && (server(context) != api.address || savedConfig(context) != config)) unregister(context, take(context), null, null)
        val fid = try {
            withTimeout(30_000) {
                withContext(Dispatchers.Main) { firebase(context, config) }
                FirebaseMessaging.getInstance().register().result()
                FirebaseInstallations.getInstance().id.result()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Google push registration failed: ${e.message ?: e.javaClass.simpleName}")
            return PushRegistration.GoogleFailed
        }
        val previous = prefs(context).getString(KEY_FID, null)
        val outcome = when (val status = relay(api, "PUT", fid, null)) {
            null -> PushRegistration.Unreachable
            204 -> PushRegistration.Registered
            401, 403 -> PushRegistration.SignedOut
            else -> PushRegistration.RelayRefused(status)
        }
        if (outcome != PushRegistration.Registered) {
            // Registered with Google but not with the relay: leave nothing behind at Google.
            unregister(context, Registration(config, fid), null, null)
            return outcome
        }
        save(context, api.address, config, fid)
        if (previous != null && previous != fid) relay(api, "DELETE", previous, null)
        // Keeps the registration fresh when Android starts the app, as Google asks.
        withContext(Dispatchers.Main) { FirebaseMessaging.getInstance().isAutoInitEnabled = true }
        return outcome
    }

    /** A saved registration, as [take] hands it over. */
    class Registration(val config: PushConfig, val fid: String)

    /** Forgets the registration at once, so the stream may start, and returns it for [unregister]. */
    fun take(context: Context): Registration? {
        val config = savedConfig(context)
        val fid = prefs(context).getString(KEY_FID, null)
        prefs(context).edit { clear() }
        return if (config != null && fid != null) Registration(config, fid) else null
    }

    /**
     * Ends a registration: tells the relay when [api] is given, and unregisters
     * with Google, so a relay that never heard drops the phone at its next send.
     * [cookie] is the session to use if [api] has already forgotten it.
     */
    suspend fun unregister(context: Context, registration: Registration?, api: RingApi?, cookie: String?) {
        registration ?: return
        if (api != null) relay(api, "DELETE", registration.fid, cookie ?: sessionCookie(context, api))
        try {
            withTimeout(15_000) {
                withContext(Dispatchers.Main) { firebase(context, registration.config) }
                FirebaseMessaging.getInstance().isAutoInitEnabled = false
                FirebaseMessaging.getInstance().unregister().result()
                // Nothing of this phone is left with the Firebase project.
                FirebaseInstallations.getInstance().delete().result()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not end the Google push registration: ${e.javaClass.simpleName}")
        }
    }

    /** Google gave this phone a new installation id: tell the relay. */
    suspend fun idChanged(context: Context, fid: String) {
        val previous = prefs(context).getString(KEY_FID, null) ?: return
        if (previous == fid) return
        val api = RingApi.saved(context)?.takeIf { it.address == server(context) } ?: return
        if (relay(api, "PUT", fid, null) == 204) {
            prefs(context).edit { putString(KEY_FID, fid) }
            relay(api, "DELETE", previous, null)
        }
    }

    /** The saved session for [api]'s server, read now while it still exists. */
    fun sessionCookie(context: Context, api: RingApi): String? = SessionStore(context).session(api.address)?.first

    private suspend fun relay(api: RingApi, method: String, fid: String, cookie: String?): Int? {
        val body = buildJsonObject { put("fid", fid) }.toString().toRequestBody(json)
        val request = Request.Builder().url(api.url("v1", "push", "android")).method(method, body)
            .apply { if (cookie != null) header("Cookie", RingApi.SESSION_COOKIE + "=" + cookie) }
            .build()
        return try {
            api.client.newCall(request).await().use { it.code }
        } catch (_: IOException) {
            null
        }
    }

    /** The default FirebaseApp for [config], replacing one set up for another project. */
    private fun firebase(context: Context, config: PushConfig): FirebaseApp {
        val options = FirebaseOptions.Builder()
            .setProjectId(config.projectId)
            .setApplicationId(config.applicationId)
            .setApiKey(config.apiKey)
            .setGcmSenderId(config.senderId)
            .build()
        FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }?.let { existing ->
            if (existing.options == options) return existing
            existing.delete()
        }
        return FirebaseApp.initializeApp(context, options)
    }

    private fun savedConfig(context: Context): PushConfig? {
        val prefs = prefs(context)
        return PushConfig(
            prefs.getString(KEY_PROJECT, null) ?: return null,
            prefs.getString(KEY_APP, null) ?: return null,
            prefs.getString(KEY_API_KEY, null) ?: return null,
            prefs.getString(KEY_SENDER, null) ?: return null,
        )
    }

    private fun save(context: Context, server: String, config: PushConfig, fid: String) = prefs(context).edit {
        putString(KEY_SERVER, server)
        putString(KEY_PROJECT, config.projectId)
        putString(KEY_APP, config.applicationId)
        putString(KEY_API_KEY, config.apiKey)
        putString(KEY_SENDER, config.senderId)
        putString(KEY_FID, fid)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            val failure = task.exception
            when {
                task.isSuccessful -> continuation.resume(task.result)
                failure != null -> continuation.resumeWithException(failure)
                else -> continuation.resumeWithException(IOException("Google Play services cancelled the request"))
            }
        }
    }
}
