package io.github.ginettereno.ringoff.model

import androidx.compose.runtime.Immutable
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.math.abs
import kotlin.math.floor
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

@Immutable
@Serializable
data class AuthStatus(
    @SerialName("auth_required") val authRequired: Boolean,
    val authenticated: Boolean,
)

@Immutable
@Serializable
data class RingCamera(
    val id: String,
    val name: String,
    /** The go2rtc stream name, used by /ws/video and /stream. */
    val stream: String,
    /** Ring's device id. Null when Ring Off could not match the stream to a device. */
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("has_snapshot") val hasSnapshot: Boolean = false,
)

/** Battery and Wi-Fi readings from GET /api/devices. */
@Immutable
data class CameraStatus(
    val batteryPercent: Int?,
    val wifiDbm: Int?,
    /** When the camera last reported to Ring. A battery doorbell reports only when it wakes. */
    val updated: Instant?,
) {
    val hasReadings: Boolean get() = batteryPercent != null || wifiDbm != null

    companion object {
        /**
         * Ring Off passes ring-mqtt's values through, so a reading can be a number or text
         * such as "55%" or "-70 dBm". Anything unreadable or out of range is left out.
         */
        fun from(element: JsonElement): CameraStatus {
            val fields = element as? JsonObject
            return CameraStatus(
                batteryPercent = fields?.reading("battery_level", unit = "%", range = 0.0..100.0),
                wifiDbm = fields?.reading("wifi_signal", unit = "dbm", range = -127.0..-1.0),
                updated = (fields?.get("last_update") as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content?.let(::parseInstantOrNull),
            )
        }

        private fun JsonObject.reading(key: String, unit: String, range: ClosedFloatingPointRange<Double>): Int? {
            val value = get(key) as? JsonPrimitive ?: return null
            val number = if (value.isString) {
                value.content.trim().lowercase().removeSuffix(unit).trim().toDoubleOrNull()
            } else {
                if (value.booleanOrNull != null) null else value.doubleOrNull
            }
            if (number == null || !number.isFinite() || number !in range) return null
            // Half away from zero, as Swift's rounded() does.
            val rounded = floor(abs(number) + 0.5)
            return (if (number < 0) -rounded else rounded).toInt()
        }
    }
}

@Immutable
@Serializable
data class RingRecording(
    @SerialName("device_id") val deviceId: String,
    val filename: String,
    @Serializable(with = InstantSerializer::class) val created: Instant,
    /** "ding" for a doorbell press, "motion" otherwise. */
    val kind: String,
    val size: Long,
) {
    val id: String get() = "$deviceId/$filename"
    val isDoorbell: Boolean get() = kind == "ding"
    val eventTitle: String get() = if (isDoorbell) "Doorbell ring" else "Motion detected"
}

/**
 * The part of Ring Off's settings the app reads. The app never writes settings:
 * Ring Off replaces all of them at once on save.
 */
@Immutable
data class RingRecordingSettings(
    /** Ring Off removes clips older than this many days; 0 keeps them. */
    val retentionDays: Int?,
) {
    companion object {
        fun from(element: JsonElement): RingRecordingSettings =
            RingRecordingSettings((element as? JsonObject)?.get("retention_days")?.let { (it as? JsonPrimitive)?.intOrNull })
    }
}

class RingSnapshot(
    val data: ByteArray,
    /** From the Last-Modified header, when the server sends one. Ring Off does not. */
    val taken: Instant?,
)

/** Python's isoformat() leaves out the fraction on whole seconds; both forms parse. */
fun parseInstantOrNull(text: String): Instant? = try {
    OffsetDateTime.parse(text.trim(), DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
} catch (_: DateTimeParseException) {
    null
}

object InstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("RingOff.Instant", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): Instant {
        val text = decoder.decodeString()
        return parseInstantOrNull(text) ?: throw IllegalArgumentException("Not a date: $text")
    }

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeString(DateTimeFormatter.ISO_INSTANT.format(value))
    }
}
