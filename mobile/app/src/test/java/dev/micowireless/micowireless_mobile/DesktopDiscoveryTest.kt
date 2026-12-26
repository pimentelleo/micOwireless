package dev.micowireless.micowireless_mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopDiscoveryTest {

    @Test
    fun buildRequestPayload_matchesProtocolJson() {
        val text = String(DesktopDiscovery.buildRequestPayload(), Charsets.UTF_8)
        assertEquals("""{"kind":"discover","protocol":"mow2"}""", text)

        val named = String(DesktopDiscovery.buildRequestPayload("""Pixel "9""""), Charsets.UTF_8)
        assertEquals("""{"kind":"discover","protocol":"mow2","deviceName":"Pixel \"9\""}""", named)
    }

    @Test
    fun parseResponse_acceptsValidEncryptedAndUnencryptedReplies() {
        val encrypted = DesktopDiscovery.parseResponse(
            """{"kind":"discover_response","protocol":"mow2","name":"micOwireless Desktop","port":49000,"secureRequired":true,"ips":["192.168.1.50"]}""",
            "192.168.1.50",
        )
        assertNotNull(encrypted)
        assertEquals("micOwireless Desktop", encrypted!!.name)
        assertEquals("192.168.1.50", encrypted.ip)
        assertEquals(49000, encrypted.port)
        assertTrue(encrypted.secureRequired)

        val unencrypted = DesktopDiscovery.parseResponse(
            """{"kind":"discover_response","protocol":"mow2","name":"Studio \"PC\"","port":50000,"secureRequired":false}""",
            "10.0.0.5",
        )
        assertNotNull(unencrypted)
        assertEquals("""Studio "PC"""", unencrypted!!.name)
        assertEquals(50000, unencrypted.port)
        assertFalse(unencrypted.secureRequired)
    }

    @Test
    fun parseResponse_rejectsInvalidOrForeignPayloads() {
        assertNull(DesktopDiscovery.parseResponse("not json", "192.168.1.1"))
        assertNull(
            DesktopDiscovery.parseResponse(
                """{"kind":"discover","protocol":"mow2","port":49000}""",
                "192.168.1.1",
            ),
        )
        assertNull(
            DesktopDiscovery.parseResponse(
                """{"kind":"discover_response","protocol":"mow1","port":49000}""",
                "192.168.1.1",
            ),
        )
        assertNull(
            DesktopDiscovery.parseResponse(
                """{"kind":"discover_response","protocol":"mow2","port":70000}""",
                "192.168.1.1",
            ),
        )
    }
}
