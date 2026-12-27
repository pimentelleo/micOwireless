package dev.micowireless.micowireless_mobile

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build

/**
 * Hardware/platform Opus encoder backed by Android's native MediaCodec (API 29+).
 * Keeps the APK free of native .so libraries while emitting raw RFC 6716 Opus packets.
 */
class OpusAudioEncoder(
    sampleRate: Int,
    channels: Int,
    bitrateBps: Int,
    maxInputSizeBytes: Int,
) {
    private val codec: MediaCodec
    private val bufferInfo = MediaCodec.BufferInfo()
    private var released = false

    init {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_OPUS,
            sampleRate,
            channels,
        ).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(maxInputSizeBytes, 8192))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_COMPLEXITY, 5)
            }
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
        } catch (error: Exception) {
            runCatching { encoder.release() }
            throw error
        }
        codec = encoder
    }

    fun encodeFrame(pcm16: ByteArray, presentationTimeUs: Long): List<ByteArray> {
        if (released) return emptyList()

        val inputIndex = codec.dequeueInputBuffer(10_000L)
        if (inputIndex >= 0) {
            val inputBuffer = codec.getInputBuffer(inputIndex)
            if (inputBuffer != null) {
                inputBuffer.clear()
                inputBuffer.put(pcm16)
                codec.queueInputBuffer(inputIndex, 0, pcm16.size, presentationTimeUs, 0)
            }
        }

        val packets = mutableListOf<ByteArray>()
        while (true) {
            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0L)
            if (outputIndex >= 0) {
                val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (!isConfig && bufferInfo.size > 0) {
                    val outputBuffer = codec.getOutputBuffer(outputIndex)
                    if (outputBuffer != null) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val bytes = ByteArray(bufferInfo.size)
                        outputBuffer.get(bytes)
                        packets.add(bytes)
                    }
                }
                codec.releaseOutputBuffer(outputIndex, false)
            } else {
                break
            }
        }
        return packets
    }

    fun release() {
        if (released) return
        released = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    companion object {
        fun isSupported(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                return false
            }
            return runCatching {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                list.codecInfos.any { info ->
                    info.isEncoder && info.supportedTypes.any {
                        it.equals(MediaFormat.MIMETYPE_AUDIO_OPUS, ignoreCase = true)
                    }
                }
            }.getOrDefault(false)
        }
    }
}
