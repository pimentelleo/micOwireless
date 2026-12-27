package dev.micowireless.micowireless_mobile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec

class Mow2ProtocolTest {

    @Test
    fun generatePairCode_producesValidLengthAndAlphabet() {
        val code = Mow2Protocol.generatePairCode(8)
        assertEquals(8, code.length)
        assertTrue(code.all { it in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" })
        assertThrows(IllegalArgumentException::class.java) {
            Mow2Protocol.generatePairCode(5)
        }
    }

    @Test
    fun derivePairingKey_rejectsShortCodeAndTrimsWhitespace() {
        assertThrows(IllegalArgumentException::class.java) {
            Mow2Protocol.derivePairingKey("12345")
        }
        val keyA = Mow2Protocol.derivePairingKey("ABCDEF12")
        val keyB = Mow2Protocol.derivePairingKey("  ABCDEF12  ")
        assertEquals(32, keyA.encoded.size)
        assertArrayEquals(keyA.encoded, keyB.encoded)
    }

    @Test
    fun buildAudioPacket_encodesUnencryptedHeaderAndPayload() {
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0xFE.toByte(), 0xFF.toByte())
        val sessionId = 0x0102030405060708L
        val packet = Mow2Protocol.buildAudioPacket(
            sequence = 7,
            sessionId = sessionId,
            sampleRate = 48_000,
            channels = 1,
            pcm16Payload = pcm,
            secureMode = false,
        )

        assertEquals(28 + pcm.size, packet.size)
        assertArrayEquals(Mow2Protocol.PROTOCOL_MAGIC, packet.copyOfRange(0, 4))

        val header = ByteBuffer.wrap(packet, 0, 28).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2.toByte(), header.get(4))
        assertEquals(0.toByte(), header.get(5))
        assertEquals(pcm.size.toShort(), header.getShort(6))
        assertEquals(7, header.getInt(8))
        assertEquals(sessionId, header.getLong(12))
        assertEquals(48_000, header.getInt(20))
        assertEquals(1.toShort(), header.getShort(24))
        assertEquals(1.toShort(), header.getShort(26))
        assertArrayEquals(pcm, packet.copyOfRange(28, packet.size))
    }

    @Test
    fun buildAudioPacket_encryptsAndAuthenticatesHeaderAsAad() {
        val key = Mow2Protocol.derivePairingKey("ABCDEF12")
        val pcm = byteArrayOf(0x10, 0x00, 0xF0.toByte(), 0xFF.toByte(), 0x34, 0x12)
        val sequence = 9
        val sessionId = 500L

        val packet = Mow2Protocol.buildAudioPacket(
            sequence = sequence,
            sessionId = sessionId,
            sampleRate = 48_000,
            channels = 2,
            pcm16Payload = pcm,
            secureMode = true,
            pairingKey = key,
        )

        assertEquals(28 + pcm.size + 16, packet.size)
        val header = packet.copyOfRange(0, 28)
        val encrypted = packet.copyOfRange(28, packet.size)
        val nonce = Mow2Protocol.buildNonce(sessionId, sequence)

        val cipher = Cipher.getInstance(Mow2Protocol.CIPHER_ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(nonce))
        cipher.updateAAD(header)
        assertArrayEquals(pcm, cipher.doFinal(encrypted))

        val tamperedHeader = header.copyOf()
        tamperedHeader[8] = (tamperedHeader[8].toInt() xor 0x01).toByte()
        val tamperCipher = Cipher.getInstance(Mow2Protocol.CIPHER_ALGORITHM)
        tamperCipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(nonce))
        tamperCipher.updateAAD(tamperedHeader)
        assertThrows(AEADBadTagException::class.java) {
            tamperCipher.doFinal(encrypted)
        }
    }

    @Test
    fun buildAudioPacket_supports60msStereoEncryptedPacket() {
        val key = Mow2Protocol.derivePairingKey("ABCDEF12")
        val pcm = ByteArray(11_520) { (it % 127).toByte() }
        val packet = Mow2Protocol.buildAudioPacket(
            sequence = 12,
            sessionId = 999L,
            sampleRate = 48_000,
            channels = 2,
            pcm16Payload = pcm,
            secureMode = true,
            pairingKey = key,
        )

        assertEquals(11_564, packet.size)
        val cipher = Cipher.getInstance(Mow2Protocol.CIPHER_ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(Mow2Protocol.buildNonce(999L, 12)))
        cipher.updateAAD(packet.copyOfRange(0, 28))
        assertArrayEquals(pcm, cipher.doFinal(packet.copyOfRange(28, packet.size)))
    }

    @Test
    fun buildAudioPacket_supportsOpusPayloadFormat() {
        val key = Mow2Protocol.derivePairingKey("OPUS9999")
        val opusBytes = ByteArray(120) { (it * 3).toByte() }
        val packet = Mow2Protocol.buildAudioPacket(
            sequence = 42,
            sessionId = 777L,
            sampleRate = 48_000,
            channels = 1,
            pcm16Payload = opusBytes,
            secureMode = true,
            pairingKey = key,
            payloadFormat = Mow2Protocol.PAYLOAD_FORMAT_OPUS,
        )
        val header = ByteBuffer.wrap(packet, 0, 28).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(Mow2Protocol.PAYLOAD_FORMAT_OPUS, header.getShort(26))
    }

    @Test
    fun computeDiscoveryProof_matchesRustVectorAndChecksConstantTime() {
        val proof = Mow2Protocol.computeDiscoveryProof(
            pairCode = "ABCDEF12",
            hostId = "0123456789abcdef0123456789abcdef",
            port = 49000,
            nonce = "deadbeefcafebabe",
        )
        assertEquals(
            "4ccbf2fde2a7dba33a94813fcd672e3908f7360ae40605ff3af9f0c2f4d69426",
            proof,
        )
        val wrong = Mow2Protocol.computeDiscoveryProof(
            pairCode = "WRONG123",
            hostId = "0123456789abcdef0123456789abcdef",
            port = 49000,
            nonce = "deadbeefcafebabe",
        )
        assertTrue(Mow2Protocol.constantTimeEquals(proof, proof))
        assertTrue(!Mow2Protocol.constantTimeEquals(proof, wrong))
        assertEquals(16, Mow2Protocol.generateNonceHex().length)
    }
}
