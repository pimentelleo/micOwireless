package dev.micowireless.micowireless_mobile

import android.content.Context

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var targetIp: String
        get() = prefs.getString(KEY_TARGET_IP, DEFAULT_TARGET_IP).orEmpty().ifBlank { DEFAULT_TARGET_IP }
        set(value) = prefs.edit().putString(KEY_TARGET_IP, value.trim()).apply()

    var port: Int
        get() = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_PORT, value).apply()

    var secureMode: Boolean
        get() = prefs.getBoolean(KEY_SECURE_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_SECURE_MODE, value).apply()

    var pairCode: String
        get() {
            val saved = prefs.getString(KEY_PAIR_CODE, null)?.trim()
            if (!saved.isNullOrEmpty() && saved.length >= 6) {
                return saved
            }
            val generated = Mow2Protocol.generatePairCode()
            prefs.edit().putString(KEY_PAIR_CODE, generated).apply()
            return generated
        }
        set(value) = prefs.edit().putString(KEY_PAIR_CODE, value.trim()).apply()

    var packetDurationMs: Int
        get() = prefs.getInt(KEY_PACKET_DURATION_MS, DEFAULT_PACKET_DURATION_MS)
        set(value) = prefs.edit().putInt(KEY_PACKET_DURATION_MS, value).apply()

    var channels: Int
        get() = prefs.getInt(KEY_CHANNELS, DEFAULT_CHANNELS)
        set(value) = prefs.edit().putInt(KEY_CHANNELS, value).apply()

    var autoGain: Boolean
        get() = prefs.getBoolean(KEY_AUTO_GAIN, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_GAIN, value).apply()

    var echoCancel: Boolean
        get() = prefs.getBoolean(KEY_ECHO_CANCEL, true)
        set(value) = prefs.edit().putBoolean(KEY_ECHO_CANCEL, value).apply()

    var noiseSuppress: Boolean
        get() = prefs.getBoolean(KEY_NOISE_SUPPRESS, true)
        set(value) = prefs.edit().putBoolean(KEY_NOISE_SUPPRESS, value).apply()

    var inputDeviceId: Int
        get() = prefs.getInt(KEY_INPUT_DEVICE_ID, AudioInputManager.AUTO_DEVICE_ID)
        set(value) = prefs.edit().putInt(KEY_INPUT_DEVICE_ID, value).apply()

    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, THEME_AUTO).orEmpty().ifBlank { THEME_AUTO }
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value).apply()

    var codec: String
        get() = prefs.getString(KEY_CODEC, CODEC_OPUS).orEmpty().ifBlank { CODEC_OPUS }
        set(value) = prefs.edit().putString(KEY_CODEC, value).apply()

    var opusBitrateKbps: Int
        get() = prefs.getInt(KEY_OPUS_BITRATE_KBPS, DEFAULT_OPUS_BITRATE_KBPS)
        set(value) = prefs.edit().putInt(KEY_OPUS_BITRATE_KBPS, value).apply()

    var pairedHostId: String
        get() = prefs.getString(KEY_PAIRED_HOST_ID, "").orEmpty().trim()
        set(value) = prefs.edit().putString(KEY_PAIRED_HOST_ID, value.trim().lowercase()).apply()

    var pairedHostName: String
        get() = prefs.getString(KEY_PAIRED_HOST_NAME, "").orEmpty().trim()
        set(value) = prefs.edit().putString(KEY_PAIRED_HOST_NAME, value.trim().take(64)).apply()

    fun clearPairing() {
        prefs.edit()
            .remove(KEY_PAIRED_HOST_ID)
            .remove(KEY_PAIRED_HOST_NAME)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "micowireless_prefs"
        private const val KEY_TARGET_IP = "targetIp"
        private const val KEY_PORT = "port"
        private const val KEY_SECURE_MODE = "secureMode"
        private const val KEY_PAIR_CODE = "pairCode"
        private const val KEY_PACKET_DURATION_MS = "packetDurationMs"
        private const val KEY_CHANNELS = "channels"
        private const val KEY_AUTO_GAIN = "autoGain"
        private const val KEY_ECHO_CANCEL = "echoCancel"
        private const val KEY_NOISE_SUPPRESS = "noiseSuppress"
        private const val KEY_INPUT_DEVICE_ID = "inputDeviceId"
        private const val KEY_THEME_MODE = "themeMode"
        private const val KEY_CODEC = "codec"
        private const val KEY_OPUS_BITRATE_KBPS = "opusBitrateKbps"
        private const val KEY_PAIRED_HOST_ID = "pairedHostId"
        private const val KEY_PAIRED_HOST_NAME = "pairedHostName"

        const val THEME_AUTO = "auto"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        const val CODEC_OPUS = "opus"
        const val CODEC_PCM16 = "pcm16"
        const val DEFAULT_OPUS_BITRATE_KBPS = 64

        const val DEFAULT_TARGET_IP = "192.168.1.100"
        const val DEFAULT_PORT = 49000
        const val DEFAULT_PACKET_DURATION_MS = 20
        const val DEFAULT_CHANNELS = 1
    }
}
