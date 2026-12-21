package io.github.ginettereno.ringoff.talk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntercomWireTest {
    private fun failure(text: String): String? = try {
        IntercomWire.readControl(text)
        null
    } catch (e: IntercomFailure) {
        e.message
    }

    @Test
    fun readsTheBridgesControlMessages() {
        assertEquals(null, failure("{\"type\":\"ready\"}"))
        assertEquals("The doorbell is busy.", failure("{\"type\":\"error\",\"message\":\"  The doorbell is busy. \"}"))
        assertEquals("The doorbell ended the call.", failure("{\"type\":\"error\"}"))
        assertEquals(240, failure("{\"type\":\"error\",\"message\":\"" + "x".repeat(300) + "\"}")!!.length)
        assertEquals("The intercom sent audio in an unexpected format.", failure("{\"type\":\"hello\"}"))
        assertEquals("The intercom sent audio in an unexpected format.", failure("ready"))
        assertEquals("The intercom sent audio in an unexpected format.", failure("{\"type\":\"ready\",\"pad\":\"" + "x".repeat(5000) + "\"}"))
    }

    @Test
    fun acceptsWholeSamplesUpToTheLimit() {
        assertTrue(IntercomWire.isValidAudio(640))
        assertTrue(IntercomWire.isValidAudio(4096))
        assertFalse(IntercomWire.isValidAudio(0))
        assertFalse(IntercomWire.isValidAudio(641))
        assertFalse(IntercomWire.isValidAudio(4098))
    }
}
