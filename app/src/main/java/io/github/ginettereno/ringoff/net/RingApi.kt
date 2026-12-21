package io.github.ginettereno.ringoff.net

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.core.graphics.scale
import io.github.ginettereno.ringoff.model.AuthStatus
import io.github.ginettereno.ringoff.model.CameraStatus
import io.github.ginettereno.ringoff.model.RingCamera
import io.github.ginettereno.ringoff.model.RingJson
import io.github.ginettereno.ringoff.model.RingRecording
import io.github.ginettereno.ringoff.model.RingRecordingSettings
import io.github.ginettereno.ringoff.model.RingSnapshot
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * One Ring Off server. Every request, sockets included, goes through [client], which
 * carries the ring_session cookie and follows redirects only within the same origin.
 */
class RingApi(context: Context, val baseUrl: HttpUrl) {
    /** The address as typed back to the person and saved: no trailing slash. */
    val address: String = displayAddress(baseUrl)

    private val store = SessionStore(context)
    private val cookies = SessionCookies()
    private val expired = MutableStateFlow(false)

    /** Becomes true on any 401 from Ring Off, or when [reportSessionExpired] is called. */
    val sessionExpired: StateFlow<Boolean> = expired.asStateFlow()

    /**
     * Shared by the whole app. For a long-lived socket or event stream, derive a client
     * with `client.newBuilder().readTimeout(...)`; the cookie and redirect rules carry over.
     */
    val client: OkHttpClient = sharedClient.newBuilder()
        .cookieJar(cookies)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(SameOriginRedirects)
        .build()

    init {
        store.session(address)?.let { (token, expiry) -> cookies.restore(baseUrl, token, expiry) }
    }

    /** Tells the app the session is no longer valid; it returns to sign-in. */
    fun reportSessionExpired() {
        expired.value = true
    }

    fun hasSessionCookie(): Boolean = cookies.session(baseUrl) != null

    fun url(vararg pathSegments: String): HttpUrl =
        baseUrl.newBuilder().apply { pathSegments.forEach { addPathSegment(it) } }.build()

    // Sign-in

    suspend fun authStatus(): AuthStatus = decode(getJson("api", "app", "status"), RingJson::authStatus)

    suspend fun login(password: String) {
        val body = buildJsonObject { put("password", password) }.toString().toRequestBody(JSON)
        val reply = bytes(Request.Builder().url(url("api", "app", "login")).post(body).build(), isLogin = true)
        val success = runCatching { (json.parseToJsonElement(reply.decodeToString()) as? JsonObject)?.get("success") }
            .getOrNull()?.let { (it as? JsonPrimitive)?.booleanOrNull }
        if (success != true) throw RingApiException.InvalidResponse()
        // A reverse proxy can drop Set-Cookie even when the password is right.
        if (!authStatus().authenticated) throw RingApiException.Unauthorized()
        cookies.session(baseUrl)?.takeIf { it.persistent }?.let { store.saveSession(address, it.value, it.expiresAt) }
    }

    suspend fun logout() {
        try {
            bytes(Request.Builder().url(url("api", "app", "logout")).post(ByteArray(0).toRequestBody()).build())
        } finally {
            forgetSession()
        }
    }

    fun forgetSession() {
        cookies.clear()
        store.removeSession(address)
    }

    // Cameras

    suspend fun cameras(): List<RingCamera> = decode(getJson("api", "cameras"), RingJson::cameras)

    /** Readings by lower-case device id, only for devices that report any. */
    suspend fun cameraStatuses(): Map<String, CameraStatus> = decode(getJson("api", "devices"), RingJson::statuses)

    /**
     * The server's latest snapshot. Ring Off keeps it in memory until ring-mqtt publishes
     * another, which for a battery doorbell can be hours later.
     */
    suspend fun snapshot(camera: RingCamera): RingSnapshot? {
        val id = camera.deviceId?.takeIf { camera.hasSnapshot && it.isNotEmpty() } ?: return null
        return try {
            send(Request.Builder().url(url("api", "snapshot", id)).build()).use { response ->
                val data = withContext(Dispatchers.IO) { response.body.bytes() }
                RingSnapshot(data, response.headers.getDate("Last-Modified")?.toInstant())
            }
        } catch (e: RingApiException.Rejected) {
            if (e.status == 404) null else throw e
        }
    }

    // Recordings

    suspend fun recordings(): List<RingRecording> = decode(getJson("api", "recordings"), RingJson::recordings)

    /** Removes the clip's file from the server. A clip that is already gone counts as removed. */
    suspend fun deleteRecording(clip: RingRecording) {
        try {
            bytes(Request.Builder().url(url("api", "recordings", clip.deviceId, clip.filename)).delete().build())
        } catch (e: RingApiException.Rejected) {
            // Already gone, for example removed by Ring Off's retention sweep.
            if (e.status != 404) throw e
        }
    }

    suspend fun recordingSettings(): RingRecordingSettings = RingRecordingSettings.from(getJson("api", "settings"))

    fun recordingUrl(clip: RingRecording): HttpUrl = url("recordings", "files", clip.deviceId, clip.filename)

    /** Streams the clip into [out]. [progress] gets 0 to 1, or null while the size is unknown. */
    suspend fun downloadClip(clip: RingRecording, out: OutputStream, progress: (Float?) -> Unit) {
        val download = client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
        send(Request.Builder().url(recordingUrl(clip)).build(), download).use { response ->
            withContext(Dispatchers.IO) {
                val total = response.body.contentLength()
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                response.body.byteStream().use { input ->
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                        copied += count
                        progress(if (total > 0) (copied.toFloat() / total).coerceIn(0f, 1f) else null)
                    }
                }
                if (total > 0 && copied != total) throw IOException("The download ended early.")
            }
        }
    }

    /**
     * A frame from the last second of a saved clip, at most 1280 pixels across. The
     * recorder already woke the camera to make the clip, so reading it costs the doorbell
     * nothing. Throws [IOException] when the server can't be read and
     * [ClipFrameUnavailable] when the clip can't be decoded, for example while it is still
     * being recorded.
     */
    suspend fun lastFrame(clip: RingRecording): Bitmap = withContext(Dispatchers.IO) {
        val source = HttpRangeSource(client, recordingUrl(clip))
        val retriever = MediaMetadataRetriever()
        try {
            try {
                retriever.setDataSource(source)
            } catch (e: RuntimeException) {
                source.failure?.let { throw it }
                throw ClipFrameUnavailable(e)
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (durationMs <= 0) throw source.failure ?: ClipFrameUnavailable(null)
            val atUs = (durationMs - 1000).coerceAtLeast(0) * 1000
            val frame = if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(atUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, 1280, 1280)
            } else {
                retriever.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)?.let(::fit)
            }
            frame ?: throw source.failure ?: ClipFrameUnavailable(null)
        } finally {
            retriever.release()
            source.close()
        }
    }

    class ClipFrameUnavailable(cause: Throwable?) : Exception("The clip has no readable picture.", cause)

    // Requests for the live view, Talk and alerts. Each one carries the session cookie
    // through [client]'s cookie jar.

    /**
     * go2rtc's stream through Ring Off's signed-in WebSocket at /ws/video. Null when the
     * server address does not allow a socket; the MJPEG feed then plays.
     */
    fun liveSocketRequest(camera: RingCamera): Request? {
        val endpoint = url("ws", "video")
        val address = socketAddress(endpoint.newBuilder().addQueryParameter("src", camera.stream).build()) ?: return null
        return Request.Builder().url(address).build()
    }

    /** Ring Off's MJPEG feed (multipart/x-mixed-replace). */
    fun mjpegRequest(camera: RingCamera): Request = Request.Builder().url(url("stream", camera.stream)).build()

    /**
     * The relay's intercom socket for this camera's doorbell, at /v1/intercom/<device id>.
     * Throws [IntercomUnavailableException] when Talk can't work for this camera or server.
     */
    fun intercomRequest(camera: RingCamera): Request {
        val deviceId = camera.deviceId?.lowercase()
        if (deviceId == null || deviceId.length !in 1..80 || !deviceId.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }) {
            throw IntercomUnavailableException(IntercomUnavailableException.Reason.NoDeviceId)
        }
        val endpoint = url("v1", "intercom", deviceId)
        val address = socketAddress(endpoint) ?: throw IntercomUnavailableException(IntercomUnavailableException.Reason.NeedsHttps)
        if (cookies.session(endpoint) == null) throw IntercomUnavailableException(IntercomUnavailableException.Reason.NotSignedIn)
        return Request.Builder().url(address).build()
    }

    /** The relay's stream of alerts (Server-Sent Events) at /v1/alerts. */
    fun alertsRequest(): Request = Request.Builder()
        .url(url("v1", "alerts"))
        .header("Accept", "text/event-stream")
        .build()

    // Plumbing

    private suspend fun getJson(vararg path: String): JsonElement {
        val data = bytes(Request.Builder().url(url(*path)).build())
        return try {
            json.parseToJsonElement(data.decodeToString())
        } catch (_: SerializationException) {
            throw RingApiException.InvalidResponse()
        }
    }

    private inline fun <T> decode(element: JsonElement, read: (JsonElement) -> T): T = try {
        read(element)
    } catch (_: IllegalArgumentException) {
        // SerializationException is an IllegalArgumentException, as are bad dates.
        throw RingApiException.InvalidResponse()
    }

    private suspend fun bytes(request: Request, isLogin: Boolean = false): ByteArray =
        send(request, client, isLogin).use { withContext(Dispatchers.IO) { it.body.bytes() } }

    /** Returns a successful response for the caller to close; throws for anything else. */
    private suspend fun send(request: Request, via: OkHttpClient = client, isLogin: Boolean = false): Response {
        val response = via.newCall(request).await()
        if (response.code == 401 && !isLogin) {
            response.close()
            reportSessionExpired()
            throw RingApiException.Unauthorized()
        }
        if (!response.isSuccessful) {
            val detail = withContext(Dispatchers.IO) {
                runCatching { response.body.string() }.getOrNull()
            }?.let(::detailOf)
            response.close()
            throw RingApiException.Rejected(response.code, detail)
        }
        return response
    }

    private fun detailOf(body: String): String? = runCatching {
        ((json.parseToJsonElement(body) as? JsonObject)?.get("detail") as? JsonPrimitive)?.takeIf { it.isString }?.content
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Ring Off's session cookie, kept in memory and saved per server address. */
    private class SessionCookies : CookieJar {
        private val cookies = mutableListOf<Cookie>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val now = System.currentTimeMillis()
            for (cookie in cookies) {
                this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                if (cookie.expiresAt > now) this.cookies += cookie
            }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            cookies.removeAll { it.expiresAt <= now }
            return cookies.filter { it.matches(url) }
        }

        fun session(url: HttpUrl): Cookie? = loadForRequest(url).firstOrNull { it.name == SESSION_COOKIE }

        @Synchronized
        fun restore(server: HttpUrl, token: String, expiresAt: Long) {
            // Path "/" like the cookie Ring Off sets at sign-in, so signing in again replaces it.
            val cookie = Cookie.Builder()
                .name(SESSION_COOKIE)
                .value(token)
                .hostOnlyDomain(server.host)
                .path("/")
                .expiresAt(expiresAt)
                .httpOnly()
                .apply { if (server.isHttps) secure() }
                .build()
            cookies.removeAll { it.name == SESSION_COOKIE }
            cookies += cookie
        }

        @Synchronized
        fun clear() = cookies.clear()
    }

    /**
     * A server may redirect, for example to add a trailing slash. Follow only within the
     * same scheme, host and port, so a password or the session never reaches another
     * origin. Sockets never follow redirects.
     */
    private object SameOriginRedirects : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            var request = chain.request()
            var response = chain.proceed(request)
            var hops = 0
            while (response.isRedirect && hops < 5 && request.header("Upgrade") == null) {
                val next = response.header("Location")?.let { request.url.resolve(it) } ?: break
                if (next.scheme != request.url.scheme || next.host != request.url.host || next.port != request.url.port) break
                val keepsBody = response.code == 307 || response.code == 308
                request = request.newBuilder().url(next).apply {
                    if (!keepsBody && request.method != "GET" && request.method != "HEAD") get()
                }.build()
                response.close()
                response = chain.proceed(request)
                hops++
            }
            return response
        }
    }

    companion object {
        const val SESSION_COOKIE = "ring_session"

        private val JSON = "application/json".toMediaType()
        private val json = RingJson.format

        private val sharedClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        /** The server the app is signed in to, for code that runs without the app's screen. */
        fun saved(context: Context): RingApi? {
            val address = SessionStore(context).serverAddress ?: return null
            return runCatching { RingApi(context, serverUrl(address)) }.getOrNull()
        }

        /** The address the person last connected to, if any. */
        fun savedAddress(context: Context): String? = SessionStore(context).serverAddress

        fun saveAddress(context: Context, address: String?) {
            SessionStore(context).serverAddress = address
        }

        /**
         * Reads a typed server address. Without a scheme it is https. Plain http is allowed
         * only for local addresses; see [isLocalHost].
         */
        fun serverUrl(input: String): HttpUrl {
            val address = input.trim()
            if (address.isEmpty()) throw RingApiException.InvalidServerUrl()
            val absolute = if ("://" in address) address else "https://$address"
            val url = absolute.toHttpUrlOrNull() ?: throw RingApiException.InvalidServerUrl()
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
                throw RingApiException.InvalidServerUrl()
            }
            if (!url.isHttps && !isLocalHost(url.host)) throw RingApiException.CleartextNotAllowed()
            val builder = url.newBuilder()
            var segments = url.pathSegments.size
            while (segments > 1 && url.pathSegments[segments - 1].isEmpty()) {
                builder.removePathSegment(--segments)
            }
            return builder.build()
        }

        fun displayAddress(url: HttpUrl): String = url.toString().trimEnd('/')

        /** The wss:// form of an https address, ws:// for plain http to a local host, otherwise null. */
        fun socketAddress(url: HttpUrl): String? {
            val scheme = when {
                url.isHttps -> "wss"
                isLocalHost(url.host) -> "ws"
                else -> return null
            }
            return scheme + ":" + url.toString().substringAfter(':')
        }

        /**
         * localhost, *.local, and private, loopback and link-local IP addresses: the
         * addresses where plain http is allowed.
         */
        fun isLocalHost(hostname: String): Boolean {
            val host = hostname.lowercase().trim('[', ']')
            if (host == "localhost" || host.endsWith(".local")) return true
            ipv4(host)?.let { return isLocalIpv4(it) }
            if (':' !in host) return false
            // A literal with a colon is parsed, never looked up.
            return when (val ip = runCatching { InetAddress.getByName(host) }.getOrNull()) {
                is Inet6Address -> ip.isLoopbackAddress || ip.isLinkLocalAddress || (ip.address[0].toInt() and 0xfe) == 0xfc
                is Inet4Address -> isLocalIpv4(ip.address.map { it.toInt() and 0xff })
                else -> false
            }
        }

        private fun ipv4(host: String): List<Int>? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            return parts.map { part ->
                if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
                part.toInt().takeIf { it <= 255 } ?: return null
            }
        }

        private fun isLocalIpv4(b: List<Int>): Boolean =
            b[0] == 127 || (b[0] == 169 && b[1] == 254) || b[0] == 10 ||
                (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168)

        private fun fit(frame: Bitmap): Bitmap {
            val largest = maxOf(frame.width, frame.height)
            if (largest <= 1280) return frame
            val scale = 1280f / largest
            return frame.scale((frame.width * scale).toInt(), (frame.height * scale).toInt())
        }
    }
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }
    })
}
