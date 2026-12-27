package dev.micowireless.micowireless_mobile

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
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
        val hostId: String = "",
        val name: String,
        val ip: String,
        val port: Int,
        val secureRequired: Boolean,
        val proof: String = "",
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

    fun buildRequestPayload(
        deviceName: String? = null,
        targetHostId: String? = null,
        nonce: String? = null,
    ): ByteArray {
        val sb = StringBuilder(96)
        sb.append("""{"kind":"$DISCOVERY_REQUEST_KIND","protocol":"$PROTOCOL_NAME"""")
        val cleanName = deviceName?.trim()?.take(64).orEmpty()
        if (cleanName.isNotEmpty()) {
            sb.append(""","deviceName":"${escapeJsonString(cleanName)}"""")
        }
        val cleanTarget = targetHostId?.trim()?.lowercase().orEmpty()
        if (cleanTarget.isNotEmpty()) {
            sb.append(""","targetHostId":"${escapeJsonString(cleanTarget)}"""")
        }
        val cleanNonce = nonce?.trim().orEmpty()
        if (cleanNonce.isNotEmpty()) {
            sb.append(""","nonce":"${escapeJsonString(cleanNonce)}"""")
        }
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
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

        val hostId = extractJsonString(trimmed, "hostId")?.trim()?.lowercase().orEmpty()
        val name = extractJsonString(trimmed, "name")
            ?.takeIf { it.isNotBlank() }
            ?: "micOwireless Desktop"
        val secureRequired = extractJsonBoolean(trimmed, "secureRequired") ?: false
        val preferredIp = extractJsonString(trimmed, "preferredIp")?.trim()
        val effectiveIp = preferredIp
            ?.takeIf { StreamForegroundService.StreamConfig.isValidIpv4(it) }
            ?: sourceIp
        val proof = extractJsonString(trimmed, "proof")?.trim()?.lowercase().orEmpty()

        return DiscoveredDesktop(
            hostId = hostId,
            name = name,
            ip = effectiveIp,
            port = port,
            secureRequired = secureRequired,
            proof = proof,
        )
    }

    internal fun computeDirectedBroadcast(ip: ByteArray, prefixLength: Int): ByteArray? {
        if (ip.size != 4 || prefixLength !in 1..30) return null
        val mask = (-1) shl (32 - prefixLength)
        val ipInt = ((ip[0].toInt() and 0xFF) shl 24) or
            ((ip[1].toInt() and 0xFF) shl 16) or
            ((ip[2].toInt() and 0xFF) shl 8) or
            (ip[3].toInt() and 0xFF)
        val bcast = ipInt or mask.inv()
        return byteArrayOf(
            ((bcast ushr 24) and 0xFF).toByte(),
            ((bcast ushr 16) and 0xFF).toByte(),
            ((bcast ushr 8) and 0xFF).toByte(),
            (bcast and 0xFF).toByte(),
        )
    }

    fun collectProbeTargets(lastKnownIp: String? = null): List<InetAddress> {
        val targets = LinkedHashMap<String, InetAddress>()
        val trimmedLast = lastKnownIp?.trim().orEmpty()
        if (trimmedLast.isNotEmpty() && StreamForegroundService.StreamConfig.isValidIpv4(trimmedLast)) {
            runCatching { InetAddress.getByName(trimmedLast) }.getOrNull()?.let { addr ->
                addr.hostAddress?.let { targets[it] = addr }
            }
        }

        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ifAddr in iface.interfaceAddresses) {
                    val addr = ifAddr.address
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val bcast = ifAddr.broadcast
                        ?: computeDirectedBroadcast(addr.address, ifAddr.networkPrefixLength.toInt())
                            ?.let { runCatching { InetAddress.getByAddress(it) }.getOrNull() }
                    val key = bcast?.hostAddress ?: continue
                    if (!targets.containsKey(key)) {
                        targets[key] = bcast
                    }
                }
            }
        }

        runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()?.let { addr ->
            addr.hostAddress?.let { key ->
                if (!targets.containsKey(key)) {
                    targets[key] = addr
                }
            }
        }

        return targets.values.toList()
    }

    fun discoverOnLan(
        audioPort: Int,
        timeoutMs: Int = 1800,
        deviceName: String? = null,
        lastKnownIp: String? = null,
    ): List<DiscoveredDesktop> {
        require(audioPort in 1..65534) {
            "Use a valid port between 1 and 65534."
        }

        val discovered = LinkedHashMap<String, DiscoveredDesktop>()
        val discoveryPort = audioPort + DISCOVERY_PORT_OFFSET
        val targets = collectProbeTargets(lastKnownIp)
        val socket = DatagramSocket()
        try {
            socket.broadcast = true
            socket.soTimeout = 200

            val request = buildRequestPayload(deviceName)
            for (target in targets) {
                runCatching {
                    socket.send(DatagramPacket(request, request.size, target, discoveryPort))
                }
            }

            val buffer = ByteArray(MAX_RESPONSE_BYTES)
            val startNs = System.nanoTime()
            val deadlineNs = startNs + timeoutMs * 1_000_000L
            var resent = false
            while (System.nanoTime() < deadlineNs) {
                if (!resent && System.nanoTime() - startNs >= 450_000_000L) {
                    resent = true
                    for (target in targets) {
                        runCatching {
                            socket.send(DatagramPacket(request, request.size, target, discoveryPort))
                        }
                    }
                }
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val sourceIp = packet.address?.hostAddress ?: continue
                    val desktop = parseResponse(text, sourceIp) ?: continue
                    val key = desktop.hostId.ifEmpty { "${desktop.ip}:${desktop.port}" }
                    discovered[key] = desktop
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline.
                }
            }
        } finally {
            socket.close()
        }

        return discovered.values.sortedBy { it.name.lowercase() }
    }

    fun findPairedDesktop(
        audioPort: Int,
        pairedHostId: String,
        pairCode: String,
        secureMode: Boolean,
        lastKnownIp: String? = null,
        deviceName: String? = null,
        timeoutMs: Int = 1200,
    ): DiscoveredDesktop? {
        val normalizedHostId = pairedHostId.trim().lowercase()
        if (normalizedHostId.isEmpty() || audioPort !in 1..65534) {
            return null
        }

        val trimmedCode = pairCode.trim()
        val requireProof = secureMode
        val nonce = Mow2Protocol.generateNonceHex()
        val request = buildRequestPayload(
            deviceName = deviceName,
            targetHostId = normalizedHostId,
            nonce = nonce,
        )
        val discoveryPort = audioPort + DISCOVERY_PORT_OFFSET
        val targets = collectProbeTargets(lastKnownIp)
        val socket = DatagramSocket()
        try {
            socket.broadcast = true
            socket.soTimeout = 180

            for (target in targets) {
                runCatching {
                    socket.send(DatagramPacket(request, request.size, target, discoveryPort))
                }
            }

            val buffer = ByteArray(MAX_RESPONSE_BYTES)
            val startNs = System.nanoTime()
            val deadlineNs = startNs + timeoutMs * 1_000_000L
            var resent = false
            while (System.nanoTime() < deadlineNs) {
                if (!resent && System.nanoTime() - startNs >= 350_000_000L) {
                    resent = true
                    for (target in targets) {
                        runCatching {
                            socket.send(DatagramPacket(request, request.size, target, discoveryPort))
                        }
                    }
                }
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val sourceIp = packet.address?.hostAddress ?: continue
                    val desktop = parseResponse(text, sourceIp) ?: continue
                    if (desktop.hostId != normalizedHostId) continue
                    if (requireProof) {
                        if (trimmedCode.length < 6 || desktop.proof.isEmpty()) continue
                        val expected = Mow2Protocol.computeDiscoveryProof(
                            pairCode = trimmedCode,
                            hostId = desktop.hostId,
                            port = desktop.port,
                            nonce = nonce,
                        )
                        if (!Mow2Protocol.constantTimeEquals(desktop.proof, expected)) continue
                    }
                    return desktop
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline.
                }
            }
        } finally {
            socket.close()
        }

        return null
    }

    fun probePairedDesktops(
        computers: List<PairedComputer>,
        deviceName: String? = null,
        timeoutMs: Int = 900,
    ): Map<String, DiscoveredDesktop> {
        if (computers.isEmpty()) {
            return emptyMap()
        }
        val byHostId = LinkedHashMap<String, PairedComputer>()
        for (pc in computers) {
            val id = pc.hostId.trim().lowercase()
            if (id.isNotEmpty() && pc.port in 1..65534) {
                byHostId[id] = pc.copy(hostId = id)
            }
        }
        if (byHostId.isEmpty()) {
            return emptyMap()
        }

        val discoveryPorts = byHostId.values
            .map { it.port + DISCOVERY_PORT_OFFSET }
            .distinct()
        val targets = LinkedHashMap<String, InetAddress>()
        for (pc in byHostId.values) {
            val ip = pc.lastKnownIp.trim()
            if (ip.isNotEmpty() && StreamForegroundService.StreamConfig.isValidIpv4(ip)) {
                runCatching { InetAddress.getByName(ip) }.getOrNull()?.let { addr ->
                    addr.hostAddress?.let { targets[it] = addr }
                }
            }
        }
        for (addr in collectProbeTargets(null)) {
            addr.hostAddress?.let { key ->
                if (!targets.containsKey(key)) {
                    targets[key] = addr
                }
            }
        }

        val nonce = Mow2Protocol.generateNonceHex()
        val request = buildRequestPayload(
            deviceName = deviceName,
            targetHostId = null,
            nonce = nonce,
        )
        val online = LinkedHashMap<String, DiscoveredDesktop>()
        val socket = DatagramSocket()
        try {
            socket.broadcast = true
            socket.soTimeout = 150

            fun sendAll() {
                for (target in targets.values) {
                    for (dPort in discoveryPorts) {
                        runCatching {
                            socket.send(DatagramPacket(request, request.size, target, dPort))
                        }
                    }
                }
            }

            sendAll()
            val buffer = ByteArray(MAX_RESPONSE_BYTES)
            val startNs = System.nanoTime()
            val deadlineNs = startNs + timeoutMs * 1_000_000L
            var resent = false
            while (System.nanoTime() < deadlineNs && online.size < byHostId.size) {
                if (!resent && System.nanoTime() - startNs >= 300_000_000L) {
                    resent = true
                    sendAll()
                }
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val sourceIp = packet.address?.hostAddress ?: continue
                    val desktop = parseResponse(text, sourceIp) ?: continue
                    val pc = byHostId[desktop.hostId] ?: continue
                    if (pc.secureMode) {
                        val trimmedCode = pc.pairCode.trim()
                        if (trimmedCode.length < 6 || desktop.proof.isEmpty()) continue
                        val expected = Mow2Protocol.computeDiscoveryProof(
                            pairCode = trimmedCode,
                            hostId = pc.hostId,
                            port = desktop.port,
                            nonce = nonce,
                        )
                        if (!Mow2Protocol.constantTimeEquals(desktop.proof, expected)) continue
                    }
                    online[pc.hostId] = desktop
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline.
                }
            }
        } finally {
            socket.close()
        }
        return online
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
