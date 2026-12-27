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

    var pairedComputers: List<PairedComputer>
        get() {
            val stored = PairedComputerStore.decodeList(prefs.getString(KEY_PAIRED_COMPUTERS, "").orEmpty())
            if (stored.isNotEmpty()) {
                return stored
            }
            val legacyId = pairedHostId
            if (legacyId.isNotEmpty()) {
                val migrated = listOf(
                    PairedComputer(
                        hostId = legacyId,
                        name = pairedHostName.ifBlank { "micOwireless Desktop" },
                        lastKnownIp = targetIp,
                        port = port,
                        pairCode = pairCode,
                        secureMode = secureMode,
                    ),
                )
                prefs.edit()
                    .putString(KEY_PAIRED_COMPUTERS, PairedComputerStore.encodeList(migrated))
                    .remove(KEY_PAIRED_HOST_ID)
                    .remove(KEY_PAIRED_HOST_NAME)
                    .apply()
                return migrated
            }
            return emptyList()
        }
        set(value) {
            prefs.edit()
                .putString(KEY_PAIRED_COMPUTERS, PairedComputerStore.encodeList(value))
                .apply()
        }

    var preferredHostId: String
        get() = prefs.getString(KEY_PREFERRED_HOST_ID, "").orEmpty().trim().lowercase()
        set(value) = prefs.edit().putString(KEY_PREFERRED_HOST_ID, value.trim().lowercase()).apply()

    var manualModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_MANUAL_MODE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_MANUAL_MODE_ENABLED, value).apply()

    fun upsertPairedComputer(computer: PairedComputer) {
        val cleanId = computer.hostId.trim().lowercase()
        if (cleanId.isEmpty()) return
        val normalized = computer.copy(
            hostId = cleanId,
            name = computer.name.trim().take(64).ifBlank { "micOwireless Desktop" },
            lastKnownIp = computer.lastKnownIp.trim(),
            pairCode = computer.pairCode.trim(),
        )
        val current = pairedComputers.toMutableList()
        val idx = current.indexOfFirst { it.hostId == cleanId }
        if (idx >= 0) {
            current[idx] = normalized
        } else {
            current.add(0, normalized)
        }
        pairedComputers = current
    }

    fun removePairedComputer(hostId: String) {
        val cleanId = hostId.trim().lowercase()
        if (cleanId.isEmpty()) return
        val updated = pairedComputers.filterNot { it.hostId == cleanId }
        pairedComputers = updated
        if (preferredHostId == cleanId) {
            preferredHostId = ""
        }
    }

    fun updatePairedComputerAddress(
        hostId: String,
        ip: String,
        port: Int? = null,
        name: String? = null,
    ) {
        val cleanId = hostId.trim().lowercase()
        if (cleanId.isEmpty()) return
        val current = pairedComputers.toMutableList()
        val idx = current.indexOfFirst { it.hostId == cleanId }
        if (idx < 0) return
        val existing = current[idx]
        val next = existing.copy(
            lastKnownIp = ip.trim().ifBlank { existing.lastKnownIp },
            port = port?.takeIf { it in 1..65535 } ?: existing.port,
            name = name?.trim()?.take(64)?.ifBlank { existing.name } ?: existing.name,
        )
        if (next != existing) {
            current[idx] = next
            pairedComputers = current
        }
    }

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
        private const val KEY_PAIRED_COMPUTERS = "pairedComputers"
        private const val KEY_PREFERRED_HOST_ID = "preferredHostId"
        private const val KEY_MANUAL_MODE_ENABLED = "manualModeEnabled"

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
