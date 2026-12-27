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
        codec: String = AppPrefs.CODEC_PCM16,
        opusBitrateKbps: Int = AppPrefs.DEFAULT_OPUS_BITRATE_KBPS,
        pairedHostId: String = "",
        pairedHostName: String = "",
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
        codec = codec,
        opusBitrateKbps = opusBitrateKbps,
        pairedHostId = pairedHostId,
        pairedHostName = pairedHostName,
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

    @Test
    fun computePcm16Level_handlesSilenceMidAndFullScale() {
        val silence = ByteArray(960)
        assertEquals(0f, Mow2Protocol.computePcm16Level(silence), 0.0001f)
        assertEquals(0f, Mow2Protocol.computePcm16Level(ByteArray(0)), 0.0001f)

        val fullScale = ByteArray(200)
        for (i in 0 until 100) {
            val v: Short = if (i % 2 == 0) 32767 else -32767
            fullScale[i * 2] = (v.toInt() and 0xFF).toByte()
            fullScale[i * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
        }
        assertTrue(Mow2Protocol.computePcm16Level(fullScale) >= 0.99f)

        val midScale = ByteArray(200)
        for (i in 0 until 100) {
            val v: Short = if (i % 2 == 0) 8000 else -8000
            midScale[i * 2] = (v.toInt() and 0xFF).toByte()
            midScale[i * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
        }
        val midLevel = Mow2Protocol.computePcm16Level(midScale)
        assertTrue("expected midLevel in (0.1, 0.9), got $midLevel", midLevel in 0.1f..0.9f)
    }

    @Test
    fun opusMetricsAndPairingIdentity_workAsExpected() {
        val opus20 = validConfig(
            packetDurationMs = 20,
            channels = 1,
            codec = AppPrefs.CODEC_OPUS,
            opusBitrateKbps = 64,
            pairedHostId = "0123456789abcdef0123456789abcdef",
            pairedHostName = "Studio-PC",
        )
        assertEquals(64.0, opus20.estimatedBitrateKbps, 0.01)
        assertTrue(opus20.estimatedUdpBytes < StreamForegroundService.StreamConfig.MTU_SAFE_BYTES)
        assertEquals("0123456789abcdef0123456789abcdef", opus20.pairedHostId)
        assertEquals("Studio-PC", opus20.pairedHostName)
        assertNull(opus20.validateErrorCode())
    }
}
