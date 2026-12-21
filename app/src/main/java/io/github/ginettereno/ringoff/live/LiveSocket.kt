package io.github.ginettereno.ringoff.live

import android.os.SystemClock
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Why the go2rtc stream ended. Anything but a refused sign-in hands over to MJPEG. */
internal sealed class LiveEnd(message: String) : Exception(message) {
    class SignInRequired : LiveEnd("sign-in required")
    class Fallback(reason: String) : LiveEnd(reason)
}

/**
 * Ring Off's signed-in /ws/video socket. go2rtc answers the MSE request with a
 * JSON line, then sends an fMP4 init segment and one moof and mdat per frame.
 * Binary messages queue here for the player; the first reason the stream
 * cannot go on is kept in [end].
 */
internal class LiveSocket(client: OkHttpClient, request: Request) : WebSocketListener() {
    private val messages = LinkedBlockingQueue<ByteArray>()
    private val socket: WebSocket
    private var clock: FragmentClock? = null

    @Volatile var end: LiveEnd? = null
        private set

    /** SystemClock.elapsedRealtime() of the last binary message, 0 before the first. */
    @Volatile var lastDataAt = 0L
        private set

    init {
        socket = client.newWebSocket(request, this)
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        // go2rtc picks the tracks it can send in these formats.
        webSocket.send(MSE_REQUEST)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        val control = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        when (control?.get("type")?.jsonPrimitive?.contentOrNull) {
            null -> finish(LiveEnd.Fallback("unreadable control message"))
            "error" -> finish(LiveEnd.Fallback("server: " + (control["value"]?.jsonPrimitive?.contentOrNull ?: "error")))
        }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        lastDataAt = SystemClock.elapsedRealtime()
        val message = bytes.toByteArray()
        val clock = clock
        if (clock == null) {
            // Media3 would wait a long time on an unreadable start; say so now.
            if (!Fmp4.isInitSegment(message)) return finish(LiveEnd.Fallback("unreadable stream"))
            this.clock = FragmentClock(Fmp4.timescales(message))
        } else if (clock.adjust(message)) {
            Log.i(TAG, "Live: the stream's clock started over")
        }
        messages.add(message)
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        finish(LiveEnd.Fallback("socket closed ($code)"))
        webSocket.cancel()
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        finish(
            when (val status = response?.code) {
                401, 403 -> LiveEnd.SignInRequired()
                null, 101 -> LiveEnd.Fallback("socket closed: ${t.javaClass.simpleName}")
                else -> LiveEnd.Fallback("socket refused (HTTP $status)")
            }
        )
    }

    private fun finish(reason: LiveEnd) {
        if (end == null) end = reason
    }

    /** The next binary message, waiting up to [timeoutMs]; null if none came. */
    fun take(timeoutMs: Long): ByteArray? = messages.poll(timeoutMs, TimeUnit.MILLISECONDS)

    val pending: Int get() = messages.size

    /** Drops the connection at once, so the doorbell can go back to sleep. */
    fun close() {
        finish(LiveEnd.Fallback("closed"))
        socket.cancel()
        messages.clear()
    }

    private companion object {
        const val TAG = "RingOffLive"
        const val MSE_REQUEST = """{"type":"mse","value":"avc1.640029,avc1.64002A,avc1.640033,mp4a.40.2"}"""
    }
}
