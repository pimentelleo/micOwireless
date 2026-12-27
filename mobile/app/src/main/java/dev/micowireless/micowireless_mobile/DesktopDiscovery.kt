package dev.micowireless.micowireless_mobile

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

object DesktopDiscovery {
    const val PROTOCOL_NAME = "mow2"
    const val DISCOVERY_REQUEST_KIND = "discover"
    const val DISCOVERY_RESPONSE_KIND = "discover_response"
    const val PING_KIND = "ping"
    const val PONG_KIND = "pong"
    const val DISCOVERY_PORT_OFFSET = 1
    private const val MAX_RESPONSE_BYTES = 4096

    data class DiscoveredDesktop(
        val name: String,
        val ip: String,
        val port: Int,
        val secureRequired: Boolean,
    )

    data class PongResponse(
        val sentAtMs: Long,
        val running: Boolean,
        val muted: Boolean,
    )

    fun buildPingPayload(
        sentAtMs: Long,
        lastRttMs: Int?,
        deviceName: String? = null,
    ): ByteArray {
        val sb = StringBuilder(96)
        sb.append("""{"kind":"$PING_KIND","protocol":"$PROTOCOL_NAME","sentAtMs":$sentAtMs""")
        if (lastRttMs != null && lastRttMs >= 0) {
            sb.append(""","lastRttMs":$lastRttMs""")
        }
        val cleanName = deviceName?.trim()?.take(64).orEmpty()
        if (cleanName.isNotEmpty()) {
            sb.append(""","deviceName":"${escapeJsonString(cleanName)}"""")
        }
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun parsePongPayload(jsonText: String): PongResponse? {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return null
        }
        val kind = extractJsonString(trimmed, "kind") ?: return null
        val protocol = extractJsonString(trimmed, "protocol") ?: return null
        if (kind != PONG_KIND || protocol != PROTOCOL_NAME) {
            return null
        }
        val sentAtMs = extractJsonLong(trimmed, "sentAtMs") ?: return null
        val running = extractJsonBoolean(trimmed, "running") ?: true
        val muted = extractJsonBoolean(trimmed, "muted") ?: false
        return PongResponse(sentAtMs = sentAtMs, running = running, muted = muted)
    }

    fun buildRequestPayload(deviceName: String? = null): ByteArray {
        val cleanName = deviceName?.trim()?.take(64).orEmpty()
        val json = if (cleanName.isNotEmpty()) {
            """{"kind":"$DISCOVERY_REQUEST_KIND","protocol":"$PROTOCOL_NAME","deviceName":"${escapeJsonString(cleanName)}"}"""
        } else {
            """{"kind":"$DISCOVERY_REQUEST_KIND","protocol":"$PROTOCOL_NAME"}"""
        }
        return json.toByteArray(Charsets.UTF_8)
    }

    fun parseResponse(jsonText: String, sourceIp: String): DiscoveredDesktop? {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return null
        }

        val kind = extractJsonString(trimmed, "kind") ?: return null
        val protocol = extractJsonString(trimmed, "protocol") ?: return null
        if (kind != DISCOVERY_RESPONSE_KIND || protocol != PROTOCOL_NAME) {
            return null
        }

        val port = extractJsonInt(trimmed, "port") ?: return null
        if (port !in 1..65535) {
            return null
        }

        val name = extractJsonString(trimmed, "name")
            ?.takeIf { it.isNotBlank() }
            ?: "micOwireless Desktop"
        val secureRequired = extractJsonBoolean(trimmed, "secureRequired") ?: false

        return DiscoveredDesktop(
            name = name,
            ip = sourceIp,
            port = port,
            secureRequired = secureRequired,
        )
    }

    fun discoverOnLan(
        audioPort: Int,
        timeoutMs: Int = 1800,
        deviceName: String? = null,
    ): List<DiscoveredDesktop> {
        require(audioPort in 1..65534) {
            "Use a valid port between 1 and 65534."
        }

        val discovered = LinkedHashMap<String, DiscoveredDesktop>()
        val socket = DatagramSocket()
        try {
            socket.broadcast = true
            socket.soTimeout = 250

            val request = buildRequestPayload(deviceName)
            val broadcastAddr = InetAddress.getByName("255.255.255.255")
            socket.send(DatagramPacket(request, request.size, broadcastAddr, audioPort + DISCOVERY_PORT_OFFSET))

            val buffer = ByteArray(MAX_RESPONSE_BYTES)
            val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
            while (System.nanoTime() < deadlineNs) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val sourceIp = packet.address?.hostAddress ?: continue
                    val desktop = parseResponse(text, sourceIp) ?: continue
                    discovered["${desktop.ip}:${desktop.port}"] = desktop
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline.
                }
            }
        } finally {
            socket.close()
        }

        return discovered.values.sortedBy { it.name.lowercase() }
    }

    private fun extractJsonString(json: String, key: String): String? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val raw = pattern.find(json)?.groupValues?.get(1) ?: return null
        return unescapeJsonString(raw)
    }

    private fun extractJsonInt(json: String, key: String): Int? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+)\b""")
        return pattern.find(json)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun extractJsonLong(json: String, key: String): Long? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+)\b""")
        return pattern.find(json)?.groupValues?.get(1)?.toLongOrNull()
    }

    private fun extractJsonBoolean(json: String, key: String): Boolean? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(true|false)\b""")
        return pattern.find(json)?.groupValues?.get(1)?.toBooleanStrictOrNull()
    }

    private fun escapeJsonString(raw: String): String = buildString(raw.length) {
        for (c in raw) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) {
                    append(String.format("\\u%04x", c.code))
                } else {
                    append(c)
                }
            }
        }
    }

    private fun unescapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    '"', '\\', '/' -> sb.append(next)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 5 < raw.length) {
                            val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            }
                        }
                    }
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(c)
                i += 1
            }
        }
        return sb.toString()
    }
}
