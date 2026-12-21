package io.github.ginettereno.ringoff.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GooglePushTest {
    private val config = PushConfig(
        projectId = "ringoff-example",
        applicationId = "1:123456789012:android:0123456789abcdef",
        apiKey = "AIzaSyMadeUpKeyForTests000000000000000",
        senderId = "123456789012",
    )

    @Test
    fun readsTheRelaysPushConfig() {
        val relay = """{"project_id":"ringoff-example","application_id":"1:123456789012:android:0123456789abcdef",""" +
            """"api_key":"AIzaSyMadeUpKeyForTests000000000000000","sender_id":"123456789012","later":"ignored"}"""
        assertEquals(config, PushConfig.parse(relay))
        assertNull(PushConfig.parse("Google push is off on this relay"))
        assertNull(PushConfig.parse("<html>not found</html>"))
        assertNull(PushConfig.parse("""{"project_id":"ringoff-example"}"""))
        assertNull(PushConfig.parse(relay.replace("123456789012\",\"later", "\",\"later")))
    }

    @Test
    fun usesGooglePushOnlyWhenOfferedAndPossible() {
        val offered = PushOffer.Offered(config)
        for (current in AlertWay.entries) {
            assertEquals(AlertWay.Push, chooseWay(offered, playServices = true, current))
            // No Google Play services, or out of date: the stream, without fuss.
            assertEquals(AlertWay.Stream, chooseWay(offered, playServices = false, current))
            assertEquals(AlertWay.Stream, chooseWay(PushOffer.NotOffered, playServices = true, current))
            assertEquals(AlertWay.Stream, chooseWay(PushOffer.SignedOut, playServices = true, current))
            // Offline: whatever works now keeps working.
            assertEquals(current, chooseWay(PushOffer.Unknown, playServices = true, current))
        }
    }

    @Test
    fun pushedAlertsBecomeTheSameNotificationAsStreamedOnes() {
        val pushed = RelayAlert.fromData(
            mapOf("id" to "0123456789abcdef", "title" to "Doorbell", "body" to "Doorbell rang at Front Door", "camera_id" to "a1b2c3d4e5f6")
        )!!
        val streamed = RelayAlert.parse(
            """{"id":"0123456789abcdef","title":"Doorbell","body":"Doorbell rang at Front Door","camera_id":"a1b2c3d4e5f6"}"""
        )!!
        assertEquals(streamed, pushed)
        assertEquals(
            AlertContent(Alerts.CHANNEL_DOORBELL, "Doorbell", "Doorbell rang at Front Door", highPriority = true, cameraId = "a1b2c3d4e5f6"),
            AlertContent.of(pushed),
        )
        val motion = RelayAlert.fromData(mapOf("title" to "Motion Detected", "body" to "Motion detected at Front Door"))!!
        assertEquals(
            AlertContent(Alerts.CHANNEL_ALERTS, "Motion Detected", "Motion detected at Front Door", highPriority = false, cameraId = null),
            AlertContent.of(motion),
        )
        assertNull(motion.id)
        assertNull(RelayAlert.fromData(mapOf("title" to "Doorbell")))
        assertNull(RelayAlert.fromData(mapOf("title" to " ", "body" to "x")))
        assertNull(RelayAlert.fromData(mapOf("title" to "t", "body" to "x", "camera_id" to ""))!!.cameraId)
    }

    @Test
    fun anAlertThatArrivesBothWaysIsShownOnce() {
        val recent = RecentAlerts(capacity = 3)
        assertTrue(recent.firstTime("a"))
        assertFalse(recent.firstTime("a"))
        assertTrue(recent.firstTime(null))
        assertTrue(recent.firstTime(null))
        for (id in listOf("b", "c", "d")) assertTrue(recent.firstTime(id))
        // Only the latest few are remembered.
        assertTrue(recent.firstTime("a"))
        assertFalse(recent.firstTime("d"))
    }
}
