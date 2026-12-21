package io.github.ginettereno.ringoff.alerts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One alert from the relay, worded as the iPhone shows it, from the /v1/alerts
 * stream or from Google push.
 */
@Serializable
internal data class RelayAlert(
    val title: String,
    val body: String,
    /** Ring Off's id of the camera the alert is about, when there is one. */
    @SerialName("camera_id") val cameraId: String? = null,
    /** The relay's name for this alert, the same whichever way it arrives. */
    val id: String? = null,
) {
    val isDoorbell: Boolean get() = title == "Doorbell"

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(data: String): RelayAlert? = runCatching { json.decodeFromString(serializer(), data) }
            .getOrNull()?.takeIf { it.title.isNotBlank() && it.body.isNotBlank() }

        /** From a Google push data message, which carries the same fields as strings. */
        fun fromData(data: Map<String, String>): RelayAlert? {
            val title = data["title"]?.takeIf { it.isNotBlank() } ?: return null
            val body = data["body"]?.takeIf { it.isNotBlank() } ?: return null
            return RelayAlert(title, body, data["camera_id"]?.takeIf { it.isNotBlank() }, data["id"]?.takeIf { it.isNotBlank() })
        }
    }
}

/**
 * Reads a Server-Sent Events stream line by line. Comment lines (the relay's
 * heartbeat) are skipped; an event is complete at the blank line after it.
 */
internal class EventStreamParser {
    class Event(val type: String, val data: String)

    private var type = ""
    private val data = StringBuilder()

    /** Feeds one line, without its line break; returns an event when one is complete. */
    fun line(line: String): Event? {
        if (line.isEmpty()) {
            val event = if (data.isNotEmpty()) Event(type.ifEmpty { "message" }, data.toString()) else null
            type = ""
            data.clear()
            return event
        }
        if (line.startsWith(":")) return null
        val field = line.substringBefore(':')
        val value = if (':' in line) line.substringAfter(':').removePrefix(" ") else ""
        when (field) {
            "event" -> type = value
            "data" -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(value)
            }
        }
        return null
    }
}
