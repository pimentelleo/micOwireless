package dev.micowireless.micowireless_mobile

import java.net.URI
import java.net.URLDecoder

object PairingQr {
    const val SCHEME = "micowireless"
    const val HOST = "pair"

    data class PairingPayload(
        val ip: String,
        val port: Int,
        val pairCode: String,
        val secureMode: Boolean,
        val hostId: String = "",
        val hostName: String = "",
    )

    fun parse(raw: String): PairingPayload? {
        val trimmed = raw.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST.equals(uri.host, ignoreCase = true)) return null

        val query = uri.rawQuery ?: return null
        val params = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val rawVal = if (idx >= 0) pair.substring(idx + 1) else ""
            val decodedKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrNull() ?: continue
            val decodedVal = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrNull() ?: continue
            params[decodedKey] = decodedVal
        }

        val hostId = params["id"]?.trim()?.lowercase().orEmpty()
        val hostName = params["name"]?.trim()?.take(64).orEmpty()
        val ip = params["ip"]?.trim().orEmpty()
        if (ip.isNotEmpty() && !StreamForegroundService.StreamConfig.isValidIpv4(ip)) return null
        if (hostId.isEmpty() && ip.isEmpty()) return null

        val port = params["port"]?.trim()?.toIntOrNull() ?: return null
        if (port !in 1..65534) return null

        val secureRaw = params["secure"]?.trim()?.lowercase()
        val secureMode = when (secureRaw) {
            "0", "false", "no" -> false
            "1", "true", "yes", null, "" -> true
            else -> return null
        }

        val code = params["code"]?.trim().orEmpty()
        if (secureMode && code.length < 6) return null

        return PairingPayload(
            ip = ip,
            port = port,
            pairCode = code,
            secureMode = secureMode,
            hostId = hostId,
            hostName = hostName,
        )
    }
}
