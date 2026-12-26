package dev.micowireless.micowireless_mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamConfigTest {

    private fun validConfig(
        targetIp: String = "192.168.1.100",
        port: Int = 49000,
        secureMode: Boolean = true,
        pairCode: String = "ABCDEF12",
        packetDurationMs: Int = 20,
        channels: Int = 1,
    ) = StreamForegroundService.StreamConfig(
        targetIp = targetIp,
        port = port,
        secureMode = secureMode,
        pairCode = pairCode,
        packetDurationMs = packetDurationMs,
        channels = channels,
        autoGain = true,
        echoCancel = true,
        noiseSuppress = true,
    )

    @Test
    fun packetMetrics_match48kHzPcm16Calculations() {
        val mono10 = validConfig(packetDurationMs = 10, channels = 1)
        assertEquals(960, mono10.packetBytes)
        assertEquals(1004, mono10.estimatedUdpBytes)
        assertTrue(mono10.estimatedUdpBytes <= StreamForegroundService.StreamConfig.MTU_SAFE_BYTES)
        assertEquals(768.0, mono10.estimatedBitrateKbps, 0.01)
        assertEquals(100.0, mono10.packetsPerSecond, 0.01)

        val mono20 = validConfig(packetDurationMs = 20, channels = 1)
        assertEquals(1920, mono20.packetBytes)
        assertEquals(1964, mono20.estimatedUdpBytes)
        assertTrue(mono20.estimatedUdpBytes > StreamForegroundService.StreamConfig.MTU_SAFE_BYTES)

        val stereo60 = validConfig(packetDurationMs = 60, channels = 2)
        assertEquals(11520, stereo60.packetBytes)
        assertEquals(11564, stereo60.estimatedUdpBytes)
        assertEquals(1536.0, stereo60.estimatedBitrateKbps, 0.01)
    }

    @Test
    fun validateError_acceptsValidAndRejectsInvalidInputs() {
        assertNull(validConfig().validateError())
        assertNull(validConfig(secureMode = false, pairCode = "").validateError())

        assertNotNull(validConfig(targetIp = "999.1.1.1").validateError())
        assertNotNull(validConfig(targetIp = "not-an-ip").validateError())
        assertNotNull(validConfig(port = 0).validateError())
        assertNotNull(validConfig(port = 65536).validateError())
        assertNotNull(validConfig(secureMode = true, pairCode = "12345").validateError())
        assertNotNull(validConfig(packetDurationMs = 5).validateError())
        assertNotNull(validConfig(packetDurationMs = 80).validateError())
        assertNotNull(validConfig(channels = 3).validateError())

        assertTrue(StreamForegroundService.StreamConfig.isValidIpv4("127.0.0.1"))
        assertFalse(StreamForegroundService.StreamConfig.isValidIpv4("127.0.0"))
    }
}
