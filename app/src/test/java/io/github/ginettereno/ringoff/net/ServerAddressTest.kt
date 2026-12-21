package io.github.ginettereno.ringoff.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    private fun address(input: String) = RingApi.displayAddress(RingApi.serverUrl(input))

    @Test
    fun anAddressWithoutSchemeIsHttps() {
        assertEquals("https://ring-off.example.org", address("ring-off.example.org"))
        assertEquals("https://ring-off.local:8080", address("  Ring-Off.LOCAL:8080 "))
    }

    @Test
    fun trailingSlashesGoAndPathsStay() {
        assertEquals("http://192.168.1.20:8080", address("http://192.168.1.20:8080/"))
        assertEquals("https://example.org/ringoff", address("https://example.org/ringoff//"))
        assertEquals("https://example.org", address("HTTPS://example.org:443/"))
    }

    @Test
    fun plainHttpOnlyForLocalAddresses() {
        assertEquals("http://192.168.1.20:8080", address("http://192.168.1.20:8080"))
        assertEquals("http://nas.local", address("http://nas.local"))
        assertThrows(RingApiException.CleartextNotAllowed::class.java) { address("http://ring-off.example.org") }
        assertThrows(RingApiException.CleartextNotAllowed::class.java) { address("http://8.8.8.8") }
    }

    @Test
    fun malformedAddressesAreRefused() {
        for (input in listOf("", "   ", "ftp://example.org", "https://user:secret@example.org", "https://example.org/?a=1",
            "https://example.org/#top", "https://exa mple.org", "https://example.org:70000")) {
            assertThrows(input, RingApiException.InvalidServerUrl::class.java) { RingApi.serverUrl(input) }
        }
    }

    @Test
    fun socketAddresses() {
        fun socket(address: String) = RingApi.socketAddress(RingApi.serverUrl(address).newBuilder().addPathSegment("ws").build())
        assertEquals("wss://ring-off.example.org/ringoff/ws", socket("https://ring-off.example.org/ringoff"))
        assertEquals("ws://192.168.1.20:8080/ws", socket("http://192.168.1.20:8080"))
        assertEquals("wss://ring-off.example.org:8443/ws", socket("ring-off.example.org:8443"))
        val query = RingApi.serverUrl("http://nas.local").newBuilder().addPathSegments("ws/video").addQueryParameter("src", "front_door").build()
        assertEquals("ws://nas.local/ws/video?src=front_door", RingApi.socketAddress(query))
        // A Request built from it is accepted, and OkHttp carries it as http(s) with the same host and path.
        val request = okhttp3.Request.Builder().url(RingApi.socketAddress(query)!!).build()
        assertEquals("http://nas.local/ws/video?src=front_door", request.url.toString())
        assertEquals(null, RingApi.socketAddress(okhttp3.HttpUrl.Builder().scheme("http").host("example.org").build()))
    }

    @Test
    fun localHosts() {
        for (host in listOf("localhost", "LOCALHOST", "ring-off.local", "127.0.0.1", "127.8.9.10", "10.1.2.3", "172.16.0.1",
            "172.31.255.255", "192.168.0.10", "169.254.1.1", "::1", "[::1]", "fe80::1", "fd12:3456::1", "fc00::1")) {
            assertTrue(host, RingApi.isLocalHost(host))
        }
    }

    @Test
    fun publicHosts() {
        for (host in listOf("example.org", "local", "ring-off.local.example.org", "172.15.0.1", "172.32.0.1", "192.169.0.1",
            "11.0.0.1", "8.8.8.8", "2001:db8::1", "[2606:4700::1]", "192.168.1.300", "10.0.0", "localhost.example.org")) {
            assertFalse(host, RingApi.isLocalHost(host))
        }
    }
}
