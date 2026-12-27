package dev.micowireless.micowireless_mobile

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.sqrt

object Mow2Protocol {
    val PROTOCOL_MAGIC: ByteArray = byteArrayOf(0x4D, 0x4F, 0x57, 0x32) // "MOW2"
    const val PROTOCOL_VERSION: Byte = 2
    const val PROTOCOL_FLAG_ENCRYPTED: Byte = 0x01
    const val PAYLOAD_FORMAT_PCM16: Short = 1
    const val PAYLOAD_FORMAT_OPUS: Short = 2
    const val HEADER_LEN: Int = 28
    const val POLY1305_TAG_LEN: Int = 16
    const val NONCE_LEN: Int = 12
    const val MAX_PAYLOAD_LEN: Int = 0xFFFF
    const val CIPHER_ALGORITHM: String = "ChaCha20-Poly1305"
    private const val PAIR_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val secureRandom = SecureRandom()

    fun generatePairCode(length: Int = 8): String {
        require(length >= 6) { "Pair code length must be at least 6 characters." }
        return buildString(length) {
            repeat(length) {
                append(PAIR_CODE_ALPHABET[secureRandom.nextInt(PAIR_CODE_ALPHABET.length)])
            }
        }
    }

    fun derivePairingKey(pairCode: String): SecretKeySpec {
        val normalized = pairCode.trim()
        require(normalized.length >= 6) {
            "Pair code must contain at least 6 characters."
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return SecretKeySpec(digest, "ChaCha20")
    }

    fun buildNonce(sessionId: Long, sequence: Int): ByteArray =
        ByteBuffer.allocate(NONCE_LEN)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(sessionId)
            .putInt(sequence)
            .array()

    fun buildHeader(
        encrypted: Boolean,
        payloadLength: Int,
        sequence: Int,
        sessionId: Long,
        sampleRate: Int,
        channels: Int,
        payloadFormat: Short = PAYLOAD_FORMAT_PCM16,
    ): ByteArray {
        require(payloadLength in 0..MAX_PAYLOAD_LEN) {
            "Payload too large for protocol frame: $payloadLength"
        }
        val buffer = ByteBuffer.allocate(HEADER_LEN).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(PROTOCOL_MAGIC)
        buffer.put(PROTOCOL_VERSION)
        buffer.put(if (encrypted) PROTOCOL_FLAG_ENCRYPTED else 0)
        buffer.putShort(payloadLength.toShort())
        buffer.putInt(sequence)
        buffer.putLong(sessionId)
        buffer.putInt(sampleRate)
        buffer.putShort(channels.toShort())
        buffer.putShort(payloadFormat)
        return buffer.array()
    }

    fun buildAudioPacket(
        sequence: Int,
        sessionId: Long,
        sampleRate: Int,
        channels: Int,
        pcm16Payload: ByteArray,
        secureMode: Boolean,
        pairingKey: SecretKeySpec? = null,
        reusableCipher: Cipher? = null,
        payloadFormat: Short = PAYLOAD_FORMAT_PCM16,
    ): ByteArray {
        val payloadLength = if (secureMode) {
            pcm16Payload.size + POLY1305_TAG_LEN
        } else {
            pcm16Payload.size
        }
        require(payloadLength <= MAX_PAYLOAD_LEN) {
            "Payload too large for protocol frame: $payloadLength"
        }

        val header = buildHeader(
            encrypted = secureMode,
            payloadLength = payloadLength,
            sequence = sequence,
            sessionId = sessionId,
            sampleRate = sampleRate,
            channels = channels,
            payloadFormat = payloadFormat,
        )

        val payload = if (secureMode) {
            require(pairingKey != null) { "Secure mode requires a pairing key." }
            val cipher = reusableCipher ?: Cipher.getInstance(CIPHER_ALGORITHM)
            val nonce = IvParameterSpec(buildNonce(sessionId, sequence))
            cipher.init(Cipher.ENCRYPT_MODE, pairingKey, nonce)
            cipher.updateAAD(header)
            cipher.doFinal(pcm16Payload)
        } else {
            pcm16Payload
        }

        val packet = ByteArray(HEADER_LEN + payload.size)
        System.arraycopy(header, 0, packet, 0, HEADER_LEN)
        System.arraycopy(payload, 0, packet, HEADER_LEN, payload.size)
        return packet
    }

    fun generateNonceHex(bytes: Int = 8): String {
        val raw = ByteArray(bytes.coerceIn(8, 32))
        secureRandom.nextBytes(raw)
        return toHexLower(raw)
    }

    fun computeDiscoveryProof(
        pairCode: String,
        hostId: String,
        port: Int,
        nonce: String,
    ): String {
        val keyBytes = pairCode.trim().toByteArray(Charsets.UTF_8)
        val message = "mow2-discover-v1|$hostId|$port|$nonce".toByteArray(Charsets.UTF_8)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        return toHexLower(mac.doFinal(message))
    }

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(
            a.toByteArray(Charsets.UTF_8),
            b.toByteArray(Charsets.UTF_8),
        )

    private fun toHexLower(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    fun computePcm16Level(pcmBytes: ByteArray): Float {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount <= 0) return 0f
        var sumSq = 0.0
        var peak = 0f
        var i = 0
        while (i + 1 < pcmBytes.size) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt() shl 8
            val sample = (hi or lo).toShort().toFloat() / 32767f
            val absSample = abs(sample)
            if (absSample > peak) peak = absSample
            sumSq += (sample * sample).toDouble()
            i += 2
        }
        val rms = sqrt(sumSq / sampleCount).toFloat()
        return maxOf(rms * 1.8f, peak * 0.85f).coerceIn(0f, 1f)
    }
}
