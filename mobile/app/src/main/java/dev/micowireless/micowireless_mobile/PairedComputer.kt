package dev.micowireless.micowireless_mobile

data class PairedComputer(
    val hostId: String,
    val name: String,
    val lastKnownIp: String,
    val port: Int,
    val pairCode: String,
    val secureMode: Boolean,
)

sealed class TargetResolution {
    data class Resolved(val computer: PairedComputer, val liveIp: String) : TargetResolution()
    data class MultipleOnlineNoPreferred(val online: List<PairedComputer>) : TargetResolution()
    data object NoneOnline : TargetResolution()
    data object NoPairedComputers : TargetResolution()
}

object PairedComputerStore {

    fun resolveTarget(
        paired: List<PairedComputer>,
        onlineByHostId: Map<String, DesktopDiscovery.DiscoveredDesktop>,
        preferredHostId: String,
        explicitHostId: String = "",
    ): TargetResolution {
        if (paired.isEmpty()) {
            return TargetResolution.NoPairedComputers
        }

        val normalizedOnline = HashMap<String, DesktopDiscovery.DiscoveredDesktop>(onlineByHostId.size)
        for ((key, value) in onlineByHostId) {
            normalizedOnline[key.trim().lowercase()] = value
        }

        val explicit = explicitHostId.trim().lowercase()
        if (explicit.isNotEmpty()) {
            val explicitPc = paired.firstOrNull { it.hostId.trim().lowercase() == explicit }
            val explicitOnline = normalizedOnline[explicit]
            if (explicitPc != null && explicitOnline != null) {
                return TargetResolution.Resolved(explicitPc, explicitOnline.ip)
            }
        }

        val onlinePaired = paired.filter { normalizedOnline.containsKey(it.hostId.trim().lowercase()) }
        if (onlinePaired.isEmpty()) {
            return TargetResolution.NoneOnline
        }
        if (onlinePaired.size == 1) {
            val only = onlinePaired[0]
            val liveIp = normalizedOnline[only.hostId.trim().lowercase()]!!.ip
            return TargetResolution.Resolved(only, liveIp)
        }

        val preferred = preferredHostId.trim().lowercase()
        if (preferred.isNotEmpty()) {
            val prefPc = onlinePaired.firstOrNull { it.hostId.trim().lowercase() == preferred }
            if (prefPc != null) {
                val liveIp = normalizedOnline[prefPc.hostId.trim().lowercase()]!!.ip
                return TargetResolution.Resolved(prefPc, liveIp)
            }
        }

        return TargetResolution.MultipleOnlineNoPreferred(onlinePaired)
    }

    fun encodeList(computers: List<PairedComputer>): String {
        val sb = StringBuilder(computers.size * 128 + 2)
        sb.append('[')
        var first = true
        for (pc in computers) {
            val cleanId = pc.hostId.trim().lowercase()
            if (cleanId.isEmpty() || pc.port !in 1..65535) continue
            if (!first) sb.append(',')
            first = false
            sb.append('{')
            sb.append("\"hostId\":\"").append(escapeJson(cleanId)).append('"')
            sb.append(",\"name\":\"").append(escapeJson(pc.name.trim().take(64).ifBlank { "micOwireless Desktop" })).append('"')
            sb.append(",\"lastKnownIp\":\"").append(escapeJson(pc.lastKnownIp.trim())).append('"')
            sb.append(",\"port\":").append(pc.port)
            sb.append(",\"pairCode\":\"").append(escapeJson(pc.pairCode.trim())).append('"')
            sb.append(",\"secureMode\":").append(pc.secureMode)
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    fun decodeList(raw: String): List<PairedComputer> {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            return emptyList()
        }

        val result = LinkedHashMap<String, PairedComputer>()
        for (obj in splitTopLevelObjects(trimmed)) {
            val hostId = extractJsonString(obj, "hostId")?.trim()?.lowercase().orEmpty()
            if (hostId.isEmpty()) continue
            val port = extractJsonInt(obj, "port") ?: continue
            if (port !in 1..65535) continue
            val name = extractJsonString(obj, "name")
                ?.trim()
                ?.take(64)
                ?.ifBlank { "micOwireless Desktop" }
                ?: "micOwireless Desktop"
            val lastKnownIp = extractJsonString(obj, "lastKnownIp")?.trim().orEmpty()
            val pairCode = extractJsonString(obj, "pairCode")?.trim().orEmpty()
            val secureMode = extractJsonBoolean(obj, "secureMode") ?: true
            result[hostId] = PairedComputer(
                hostId = hostId,
                name = name,
                lastKnownIp = lastKnownIp,
                port = port,
                pairCode = pairCode,
                secureMode = secureMode,
            )
        }
        return result.values.toList()
    }

    private fun splitTopLevelObjects(arrayJson: String): List<String> {
        val objects = ArrayList<String>()
        var inString = false
        var escaped = false
        var depth = 0
        var objStart = -1

        for (i in arrayJson.indices) {
            val c = arrayJson[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) objStart = i
                    depth += 1
                }
                '}' -> {
                    depth -= 1
                    if (depth == 0 && objStart >= 0) {
                        objects.add(arrayJson.substring(objStart, i + 1))
                        objStart = -1
                    }
                }
            }
        }
        return objects
    }

    private fun extractJsonString(json: String, key: String): String? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val raw = pattern.find(json)?.groupValues?.get(1) ?: return null
        return unescapeJson(raw)
    }

    private fun extractJsonInt(json: String, key: String): Int? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+)\b""")
        return pattern.find(json)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun extractJsonBoolean(json: String, key: String): Boolean? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(true|false)\b""")
        return pattern.find(json)?.groupValues?.get(1)?.toBooleanStrictOrNull()
    }

    private fun escapeJson(raw: String): String = buildString(raw.length) {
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

    private fun unescapeJson(raw: String): String {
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
