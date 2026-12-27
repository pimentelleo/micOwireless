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

        val targeted = String(
            DesktopDiscovery.buildRequestPayload(
                deviceName = "Pixel 9",
                targetHostId = "0123456789ABCDEF",
                nonce = "deadbeefcafebabe",
            ),
            Charsets.UTF_8,
        )
        assertEquals(
            """{"kind":"discover","protocol":"mow2","deviceName":"Pixel 9","targetHostId":"0123456789abcdef","nonce":"deadbeefcafebabe"}""",
            targeted,
        )
    }

    @Test
    fun parseResponse_acceptsValidEncryptedAndUnencryptedReplies() {
        val encrypted = DesktopDiscovery.parseResponse(
            """{"kind":"discover_response","protocol":"mow2","hostId":"0123456789ABCDEF","name":"micOwireless Desktop","port":49000,"secureRequired":true,"preferredIp":"192.168.42.50","ips":["192.168.42.50"],"proof":"AABBCC"}""",
            "192.168.1.50",
        )
        assertNotNull(encrypted)
        assertEquals("0123456789abcdef", encrypted!!.hostId)
        assertEquals("micOwireless Desktop", encrypted.name)
        assertEquals("192.168.42.50", encrypted.ip)
        assertEquals(49000, encrypted.port)
        assertTrue(encrypted.secureRequired)
        assertEquals("aabbcc", encrypted.proof)

        val unencrypted = DesktopDiscovery.parseResponse(
            """{"kind":"discover_response","protocol":"mow2","name":"Studio \"PC\"","port":50000,"secureRequired":false}""",
            "10.0.0.5",
        )
        assertNotNull(unencrypted)
        assertEquals("""Studio "PC"""", unencrypted!!.name)
        assertEquals("10.0.0.5", unencrypted.ip)
        assertEquals(50000, unencrypted.port)
        assertFalse(unencrypted.secureRequired)
    }

    @Test
    fun computeDirectedBroadcast_andCollectProbeTargets() {
        val bcast = DesktopDiscovery.computeDirectedBroadcast(
            byteArrayOf(192.toByte(), 168.toByte(), 42, 129.toByte()),
            24,
        )
        assertNotNull(bcast)
        assertEquals(192, bcast!![0].toInt() and 0xFF)
        assertEquals(168, bcast[1].toInt() and 0xFF)
        assertEquals(42, bcast[2].toInt() and 0xFF)
        assertEquals(255, bcast[3].toInt() and 0xFF)

        val targets = DesktopDiscovery.collectProbeTargets("192.168.1.100")
        assertTrue(targets.isNotEmpty())
        assertEquals("192.168.1.100", targets.first().hostAddress)
        assertTrue(targets.any { it.hostAddress == "255.255.255.255" })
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

    @Test
    fun pingPong_roundtripSerializationAndParsing() {
        val pingNoRtt = String(DesktopDiscovery.buildPingPayload(1001L, null), Charsets.UTF_8)
        assertEquals("""{"kind":"ping","protocol":"mow2","sentAtMs":1001}""", pingNoRtt)

        val pingFull = String(
            DesktopDiscovery.buildPingPayload(2020L, 14, """Pixel "9""""),
            Charsets.UTF_8,
        )
        assertEquals(
            """{"kind":"ping","protocol":"mow2","sentAtMs":2020,"lastRttMs":14,"deviceName":"Pixel \"9\""}""",
            pingFull,
        )

        val pong = DesktopDiscovery.parsePongPayload(
            """{"kind":"pong","protocol":"mow2","sentAtMs":2020,"running":true,"muted":true}""",
        )
        assertNotNull(pong)
        assertEquals(2020L, pong!!.sentAtMs)
        assertTrue(pong.running)
        assertTrue(pong.muted)

        assertNull(DesktopDiscovery.parsePongPayload("""{"kind":"discover_response","protocol":"mow2","port":49000}"""))
        assertNull(DesktopDiscovery.parsePongPayload("""{"kind":"pong","protocol":"mow1","sentAtMs":2020}"""))
        assertNull(DesktopDiscovery.parsePongPayload("invalid"))
    }
}
