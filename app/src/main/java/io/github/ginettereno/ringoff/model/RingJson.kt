package io.github.ginettereno.ringoff.model

import java.text.Collator
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Reads Ring Off's JSON. Each function throws IllegalArgumentException on a shape it can't use. */
internal object RingJson {
    val format = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    private val cameraList = ListSerializer(RingCamera.serializer())
    private val recordingList = ListSerializer(RingRecording.serializer())

    fun authStatus(element: JsonElement): AuthStatus = format.decodeFromJsonElement(AuthStatus.serializer(), element)

    /** Sorted by name the way a person expects. */
    fun cameras(element: JsonElement): List<RingCamera> =
        format.decodeFromJsonElement(cameraList, element).sortedWith(compareBy(NaturalOrder) { it.name })

    /** Newest first. */
    fun recordings(element: JsonElement): List<RingRecording> =
        format.decodeFromJsonElement(recordingList, element).sortedByDescending { it.created }

    /**
     * Readings by lower-case device id, only for devices that report any. When two keys
     * differ only in case, the one already in lower case wins.
     */
    fun statuses(element: JsonElement): Map<String, CameraStatus> {
        val devices = element as? JsonObject ?: throw IllegalArgumentException("Not an object")
        val statuses = mutableMapOf<String, CameraStatus>()
        for ((deviceId, value) in devices) {
            val status = CameraStatus.from(value)
            if (!status.hasReadings) continue
            val key = deviceId.lowercase()
            if (key !in statuses || key == deviceId) statuses[key] = status
        }
        return statuses
    }
}

/** Names in the order a person expects: "Camera 2" before "Camera 10", case aside. */
internal object NaturalOrder : Comparator<String> {
    private val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
    private val chunk = Regex("\\d+|\\D+")

    override fun compare(a: String, b: String): Int {
        val left = chunk.findAll(a).map { it.value }.toList()
        val right = chunk.findAll(b).map { it.value }.toList()
        for (i in 0 until minOf(left.size, right.size)) {
            val x = left[i]
            val y = right[i]
            val order = if (x[0].isDigit() && y[0].isDigit()) {
                val m = x.trimStart('0')
                val n = y.trimStart('0')
                m.length.compareTo(n.length).takeIf { it != 0 } ?: m.compareTo(n)
            } else {
                collator.compare(x, y)
            }
            if (order != 0) return order
        }
        return left.size.compareTo(right.size)
    }
}
