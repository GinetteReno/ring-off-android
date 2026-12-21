package io.github.ginettereno.ringoff.talk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Why a Talk call could not start or ended, worded for the person using the app. */
internal class IntercomFailure(message: String) : Exception(message) {
    companion object {
        val unavailableCamera get() = IntercomFailure("Talk is unavailable for this camera.")
        val requiresHttps get() = IntercomFailure("Use your secure Ring Off address to talk from outside your network.")
        val signIn get() = IntercomFailure("Sign in to a password-protected Ring Off server to use Talk.")
        val unavailable get() = IntercomFailure("The intercom is unavailable on this Ring Off server.")
        val busy get() = IntercomFailure("The doorbell is already in a call. Try again in a moment.")
        val timeout get() = IntercomFailure("The doorbell didn’t answer. Try again.")
        val invalidMessage get() = IntercomFailure("The intercom sent audio in an unexpected format.")
        val audioUnavailable get() = IntercomFailure("The microphone or speaker is unavailable. Check your audio connection.")
        val interrupted get() = IntercomFailure("Your audio connection changed. Tap Talk to reconnect.")
        val connectionLost get() = IntercomFailure("The connection to the doorbell was lost. Try again.")
        val ended get() = IntercomFailure("The doorbell ended the call.")
    }
}

/**
 * The relay's intercom socket: a JSON control line first ({"type":"ready"} or
 * {"type":"error","message":...}), then 16 kHz mono signed 16-bit little-endian
 * PCM both ways.
 */
internal object IntercomWire {
    const val SAMPLE_RATE = 16_000
    const val FRAMES_PER_PACKET = 320
    const val MAX_PACKET_BYTES = 4096

    /** Queued playout is capped at this many frames (180 ms), even when packets arrive in a burst. */
    const val MAX_QUEUED_FRAMES = 2880

    /** Returns normally for "ready"; throws [IntercomFailure] for anything else. */
    fun readControl(text: String) {
        val control = if (text.length <= MAX_PACKET_BYTES) {
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        } else {
            null
        }
        val type = (control?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content
        when (type) {
            "ready" -> return
            "error" -> {
                val message = (control["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                throw if (message.isEmpty()) IntercomFailure.ended else IntercomFailure(message.take(240))
            }
            else -> throw IntercomFailure.invalidMessage
        }
    }

    /** A packet from the doorbell: whole 16-bit samples, at most [MAX_PACKET_BYTES]. */
    fun isValidAudio(size: Int) = size in 2..MAX_PACKET_BYTES && size % 2 == 0
}
