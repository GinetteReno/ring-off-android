package io.github.ginettereno.ringoff.talk

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ginettereno.ringoff.model.RingCamera
import io.github.ginettereno.ringoff.net.IntercomUnavailableException
import io.github.ginettereno.ringoff.net.RingApi
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

private const val TAG = "RingOffTalk"

/**
 * A Talk call with the doorbell through the relay's /v1/intercom socket. The
 * microphone starts only once the doorbell's side is ready. Used from the main
 * thread; socket callbacks are posted back to it.
 */
class IntercomCall(context: Context) {
    sealed interface Phase {
        data object Idle : Phase
        data object Permission : Phase
        data object Connecting : Phase
        data object Talking : Phase
        data object Denied : Phase
        data class Failed(val message: String) : Phase

        val inCall: Boolean get() = this == Permission || this == Connecting || this == Talking
    }

    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    var phase by mutableStateOf<Phase>(Phase.Idle)
        private set

    private var call = 0
    private var socket: WebSocket? = null
    @Volatile private var audio: IntercomAudio? = null
    private val readyTimeout = Runnable { fail(IntercomFailure.timeout, call) }

    /** Talk was tapped and the microphone permission is being asked for. */
    fun awaitPermission() {
        if (!phase.inCall) phase = Phase.Permission
    }

    /** The person said no to the microphone. */
    fun denied() {
        if (phase == Phase.Permission) phase = Phase.Denied
    }

    /** Back to idle after a denial, once the microphone is allowed in settings. */
    fun permissionGranted() {
        if (phase == Phase.Denied) phase = Phase.Idle
    }

    fun start(api: RingApi, camera: RingCamera) {
        if (phase == Phase.Connecting || phase == Phase.Talking) return
        val id = ++call
        val request = try {
            api.intercomRequest(camera)
        } catch (e: IntercomUnavailableException) {
            phase = Phase.Failed(
                when (e.reason) {
                    IntercomUnavailableException.Reason.NoDeviceId -> IntercomFailure.unavailableCamera
                    IntercomUnavailableException.Reason.NeedsHttps -> IntercomFailure.requiresHttps
                    IntercomUnavailableException.Reason.NotSignedIn -> IntercomFailure.signIn
                }.message!!
            )
            return
        }
        // Plain ws only to a local address, like every other socket in the app.
        if (!request.url.isHttps && !RingApi.isLocalHost(request.url.host)) {
            phase = Phase.Failed(IntercomFailure.requiresHttps.message!!)
            return
        }
        phase = Phase.Connecting
        val client = api.client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()
        socket = client.newWebSocket(request, Listener(id))
        // A battery doorbell can take most of a minute to wake.
        main.postDelayed(readyTimeout, 90_000)
    }

    fun end() {
        call++
        main.removeCallbacks(readyTimeout)
        audio?.stop()
        audio = null
        socket?.cancel()
        socket = null
        phase = Phase.Idle
    }

    /** The audio route changed under the call, or a phone call took the audio. */
    fun interrupted() {
        if (phase.inCall) fail(IntercomFailure.interrupted, call)
    }

    private fun fail(failure: IntercomFailure, id: Int) {
        if (id != call || !phase.inCall) return
        Log.i(TAG, "Call ended: ${failure.message}")
        end()
        phase = Phase.Failed(failure.message!!)
    }

    private fun ready(socket: WebSocket, id: Int) {
        if (id != call || phase != Phase.Connecting) return
        main.removeCallbacks(readyTimeout)
        val voice = IntercomAudio(context) { main.post { interrupted() } }
        audio = voice
        voice.start(
            send = { pcm ->
                // Skip a packet rather than queue sound behind a stalled network.
                if (socket.queueSize() < 32 * 1024) socket.send(pcm.toByteString())
            },
            done = { failure ->
                when {
                    id != call -> Unit
                    failure != null -> fail(failure, id)
                    else -> {
                        Log.i(TAG, "Talking")
                        phase = Phase.Talking
                    }
                }
            },
        )
    }

    private inner class Listener(private val id: Int) : WebSocketListener() {
        private var readied = false

        override fun onMessage(webSocket: WebSocket, text: String) {
            val failure = try {
                IntercomWire.readControl(text)
                null
            } catch (e: IntercomFailure) {
                e
            }
            when {
                failure != null -> main.post { fail(failure, id) }
                !readied -> {
                    readied = true
                    main.post { ready(webSocket, id) }
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!readied || !IntercomWire.isValidAudio(bytes.size)) {
                main.post { fail(IntercomFailure.invalidMessage, id) }
                return
            }
            audio?.play(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.cancel()
            main.post { fail(IntercomFailure.ended, id) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val status = response?.code
            val failure = when (status) {
                401, 403 -> IntercomFailure.signIn
                404, 405, 502, 503 -> IntercomFailure.unavailable
                409, 429 -> IntercomFailure.busy
                null -> IntercomFailure.connectionLost
                else -> IntercomFailure.unavailable
            }
            main.post {
                if (id == call) Log.i(TAG, "Socket failed, HTTP ${status ?: "none"}: ${t.javaClass.simpleName}")
                fail(failure, id)
            }
        }
    }
}
