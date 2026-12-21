package io.github.ginettereno.ringoff.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlertStreamTest {
    private fun events(vararg lines: String): List<EventStreamParser.Event> {
        val parser = EventStreamParser()
        return lines.mapNotNull(parser::line)
    }

    @Test
    fun readsTheRelaysAlertsAndSkipsHeartbeats() {
        val found = events(
            ": listening", "",
            ": keepalive", "",
            "event: alert",
            "data: {\"title\":\"Doorbell\",\"body\":\"Doorbell rang at Front Door\",\"camera_id\":\"a1b2c3d4e5f6\"}",
            "",
            "event: alert",
            "data: {\"title\":\"Ring Off\",\"body\":\"Test notification — alerts are working.\"}",
            "",
        )
        assertEquals(listOf("alert", "alert"), found.map { it.type })
        val ring = RelayAlert.parse(found[0].data)!!
        assertEquals(RelayAlert("Doorbell", "Doorbell rang at Front Door", "a1b2c3d4e5f6"), ring)
        assertEquals(true, ring.isDoorbell)
        val test = RelayAlert.parse(found[1].data)!!
        assertNull(test.cameraId)
        assertEquals(false, test.isDoorbell)
    }

    @Test
    fun joinsDataLinesAndDefaultsTheEventType() {
        val found = events("data: one", "data:two", "", "event", "data", "", "id: 7", "retry: 1000", "")
        assertEquals(1, found.size)
        assertEquals("message", found[0].type)
        assertEquals("one\ntwo", found[0].data)
    }

    @Test
    fun ignoresAlertsItCannotShow() {
        assertNull(RelayAlert.parse("not json"))
        assertNull(RelayAlert.parse("{\"title\":\"Doorbell\"}"))
        assertNull(RelayAlert.parse("{\"title\":\" \",\"body\":\"x\"}"))
        assertEquals("x", RelayAlert.parse("{\"title\":\"t\",\"body\":\"x\",\"extra\":1}")?.body)
    }
}
