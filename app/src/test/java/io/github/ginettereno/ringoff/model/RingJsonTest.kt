package io.github.ginettereno.ringoff.model

import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RingJsonTest {
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun camerasDecodeWithMissingAndNullDeviceIds() {
        val cameras = RingJson.cameras(
            json(
                """
                [
                  {"id": "front_door", "name": "Front Door", "stream": "front_door", "device_id": "a1b2c3d4e5f6", "has_snapshot": true},
                  {"id": "garage", "name": "Garage", "stream": "garage", "device_id": null, "has_snapshot": false, "extra": 1},
                  {"id": "back_yard", "name": "back yard", "stream": "back_yard"}
                ]
                """,
            ),
        )
        assertEquals(listOf("back yard", "Front Door", "Garage"), cameras.map { it.name })
        assertEquals("a1b2c3d4e5f6", cameras[1].deviceId)
        assertTrue(cameras[1].hasSnapshot)
        assertNull(cameras[2].deviceId)
        assertNull(cameras[0].deviceId)
        assertFalse(cameras[0].hasSnapshot)
    }

    @Test
    fun camerasSortNumbersNaturally() {
        val cameras = RingJson.cameras(
            json("""[{"id":"b","name":"Camera 10","stream":"b"},{"id":"a","name":"Camera 2","stream":"a"}]"""),
        )
        assertEquals(listOf("Camera 2", "Camera 10"), cameras.map { it.name })
    }

    @Test
    fun recordingsDecodePythonDatesNewestFirst() {
        val clips = RingJson.recordings(
            json(
                """
                [
                  {"device_id": "a1b2c3d4e5f6", "filename": "20261220_231300_motion.mp4", "path": "x", "size": 33671071,
                   "created": "2026-12-20T23:13:00+00:00", "kind": "motion"},
                  {"device_id": "a1b2c3d4e5f6", "filename": "20261220_234300_ding.mp4", "size": 812345,
                   "created": "2026-12-20T23:43:00.123456+00:00", "kind": "ding"},
                  {"device_id": "a1b2c3d4e5f6", "filename": "20261219_080000_motion.mp4", "size": 1,
                   "created": "2026-12-19T09:00:00+01:00", "kind": "motion"}
                ]
                """,
            ),
        )
        assertEquals(
            listOf("20261220_234300_ding.mp4", "20261220_231300_motion.mp4", "20261219_080000_motion.mp4"),
            clips.map { it.filename },
        )
        assertEquals(Instant.parse("2026-12-20T23:43:00.123456Z"), clips[0].created)
        assertEquals(Instant.parse("2026-12-19T08:00:00Z"), clips[2].created)
        assertTrue(clips[0].isDoorbell)
        assertEquals("Doorbell ring", clips[0].eventTitle)
        assertEquals("Motion detected", clips[1].eventTitle)
        assertEquals("a1b2c3d4e5f6/20261220_231300_motion.mp4", clips[1].id)
        assertEquals(33671071L, clips[1].size)
    }

    @Test
    fun recordingWithoutTimeZoneIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            RingJson.recordings(json("""[{"device_id":"a","filename":"b.mp4","size":1,"kind":"motion","created":"2026-12-20T23:13:00"}]"""))
        }
    }

    @Test
    fun readingsAsNumbersAndAsText() {
        val statuses = RingJson.statuses(
            json(
                """
                {
                  "a1b2c3d4e5f6": {"battery_level": 61, "wifi_signal": -60, "last_update": "2026-12-20T23:08:00Z"},
                  "0F1E2D3C4B5A": {"battery_level": "55%", "wifi_signal": "-70 dBm", "last_update": "2026-12-20T23:08:00.5+00:00"},
                  "abcdef": {"battery_level": " 12 % ", "wifi_signal": "n/a", "last_update": null},
                  "unknown": {"battery_level": null, "wifi_signal": null},
                  "chime": "not an object"
                }
                """,
            ),
        )
        assertEquals(setOf("a1b2c3d4e5f6", "0f1e2d3c4b5a", "abcdef"), statuses.keys)
        assertEquals(CameraStatus(61, -60, Instant.parse("2026-12-20T23:08:00Z")), statuses["a1b2c3d4e5f6"])
        assertEquals(CameraStatus(55, -70, Instant.parse("2026-12-20T23:08:00.5Z")), statuses["0f1e2d3c4b5a"])
        assertEquals(CameraStatus(12, null, null), statuses["abcdef"])
    }

    @Test
    fun lowerCaseKeyWinsOverMixedCase() {
        val statuses = RingJson.statuses(
            json("""{"ABC": {"battery_level": 10}, "abc": {"battery_level": 20}}"""),
        )
        assertEquals(20, statuses["abc"]?.batteryPercent)
        val reversed = RingJson.statuses(
            json("""{"abc": {"battery_level": 20}, "ABC": {"battery_level": 10}}"""),
        )
        assertEquals(20, reversed["abc"]?.batteryPercent)
    }

    @Test
    fun readingsOutOfRangeOrOddAreLeftOut() {
        fun status(battery: String, wifi: String) =
            CameraStatus.from(json("""{"battery_level": $battery, "wifi_signal": $wifi, "last_update": 1766271000}"""))
        assertEquals(CameraStatus(null, null, null), status("150", "0"))
        assertEquals(CameraStatus(null, null, null), status("-1", "-128"))
        assertEquals(CameraStatus(null, null, null), status("true", "\"strong\""))
        assertEquals(CameraStatus(null, null, null), status("\"NaN\"", "\"Infinity dBm\""))
        // Half away from zero, as the iPhone app rounds.
        assertEquals(CameraStatus(100, -71, null), status("99.5", "-70.5"))
        assertEquals(CameraStatus(0, -1, null), status("0.4", "\"-1.2dBm\""))
    }

    @Test
    fun settingsReadRetentionOnly() {
        assertEquals(30, RingRecordingSettings.from(json("""{"record_duration": 60, "retention_days": 30, "notify_url": "x"}""")).retentionDays)
        assertEquals(0, RingRecordingSettings.from(json("""{"retention_days": 0}""")).retentionDays)
        assertNull(RingRecordingSettings.from(json("""{"record_duration": 60}""")).retentionDays)
        assertNull(RingRecordingSettings.from(json("""{"retention_days": null}""")).retentionDays)
        assertNull(RingRecordingSettings.from(json("""{"retention_days": "forever"}""")).retentionDays)
        assertNull(RingRecordingSettings.from(json("""[]""")).retentionDays)
    }

    @Test
    fun authStatus() {
        val status = RingJson.authStatus(json("""{"auth_required": true, "authenticated": false}"""))
        assertTrue(status.authRequired)
        assertFalse(status.authenticated)
    }
}
