package dev.micowireless.micowireless_mobile

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * ForegroundService (microphone) owning audio capture, optional native Opus encoding,
 * ChaCha20-Poly1305 framing, multi-interface auto-rediscovery for paired desktops,
 * AudioFocus call pause-resume, and bidirectional heartbeat latency monitoring.
 */
class StreamForegroundService : Service() {

    interface StateListener {
        fun onStreamStateChanged(status: StreamStatus)
    }

    data class StreamConfig(
        val targetIp: String,
        val port: Int,
        val secureMode: Boolean,
        val pairCode: String,
        val packetDurationMs: Int,
        val channels: Int,
        val autoGain: Boolean,
        val echoCancel: Boolean,
        val noiseSuppress: Boolean,
        val inputDeviceId: Int = AudioInputManager.AUTO_DEVICE_ID,
        val codec: String = AppPrefs.CODEC_OPUS,
        val opusBitrateKbps: Int = AppPrefs.DEFAULT_OPUS_BITRATE_KBPS,
        val pairedHostId: String = "",
        val pairedHostName: String = "",
    ) {
        val sampleRate: Int get() = SAMPLE_RATE
        val packetSamples: Int
            get() = ((SAMPLE_RATE * packetDurationMs) / 1000).coerceAtLeast(1) * channels
        val packetBytes: Int get() = packetSamples * 2
        val estimatedUdpBytes: Int
            get() = if (codec == AppPrefs.CODEC_OPUS) {
                ((opusBitrateKbps * 1000 / 8) * packetDurationMs / 1000) +
                    Mow2Protocol.HEADER_LEN + Mow2Protocol.POLY1305_TAG_LEN
            } else {
                packetBytes + Mow2Protocol.HEADER_LEN + Mow2Protocol.POLY1305_TAG_LEN
            }
        val packetsPerSecond: Double get() = 1000.0 / packetDurationMs
        val estimatedBitrateKbps: Double
            get() = if (codec == AppPrefs.CODEC_OPUS) {
                opusBitrateKbps.toDouble()
            } else {
                (SAMPLE_RATE * channels * 16) / 1000.0
            }

        fun validateErrorCode(): String? {
            if (!isValidIpv4(targetIp.trim())) {
                return ERR_IP
            }
            if (port !in 1..65535) {
                return ERR_PORT
            }
            if (secureMode && pairCode.trim().length < 6) {
                return ERR_PAIR_CODE
            }
            if (packetDurationMs !in 10..60) {
                return ERR_DURATION
            }
            if (channels !in 1..2) {
                return ERR_CHANNELS
            }
            return null
        }

        fun validateError(): String? = when (validateErrorCode()) {
            ERR_IP -> "Enter a valid desktop IPv4 address."
            ERR_PORT -> "Port must be between 1 and 65535."
            ERR_PAIR_CODE -> "Pair code must have at least 6 characters."
            ERR_DURATION -> "Packet duration must be between 10 and 60 ms."
            ERR_CHANNELS -> "Channel count must be mono or stereo."
            else -> null
        }

        companion object {
            const val SAMPLE_RATE = 48_000
            const val MTU_SAFE_BYTES = 1400
            const val ERR_IP = "invalid_ip"
            const val ERR_PORT = "invalid_port"
            const val ERR_PAIR_CODE = "invalid_pair_code"
            const val ERR_DURATION = "invalid_duration"
            const val ERR_CHANNELS = "invalid_channels"

            fun isValidIpv4(value: String): Boolean {
                val parts = value.split('.')
                if (parts.size != 4) return false
                for (part in parts) {
                    if (part.isEmpty() || part.length > 3) return false
                    if (!part.all { it in '0'..'9' }) return false
                    val num = part.toIntOrNull() ?: return false
                    if (num !in 0..255) return false
                }
                return true
            }
        }
    }

    data class StreamStatus(
        val isStreaming: Boolean,
        val isMuted: Boolean,
        val pausedByCall: Boolean,
        val audioLevel: Float,
        val latencyMs: Int,
        val desktopReachable: Boolean,
        val activeCodec: String,
        val activeTargetIp: String,
        val targetName: String,
        val resolvingTarget: Boolean,
        val packetsSent: Long,
        val sessionId: Long,
        val startedAtMs: Long,
        val config: StreamConfig?,
        val activeInputName: String?,
        val lastError: String?,
    )

    private val workerRunning = AtomicBoolean(false)
    private val focusPaused = AtomicBoolean(false)
    private val networkChangedFlag = AtomicBoolean(false)
    private val udpSocketResetNeeded = AtomicBoolean(false)
    private val liveTargetAddress = AtomicReference<InetAddress?>(null)
    private var workerThread: Thread? = null
    private var heartbeatThread: Thread? = null
    @Volatile
    private var heartbeatSocket: DatagramSocket? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var activeConfig: StreamConfig? = null

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            AudioManager.AUDIOFOCUS_LOSS,
            -> {
                if (isStreaming.get() && !focusPaused.getAndSet(true)) {
                    pausedByCall.set(true)
                    audioLevelMilli.set(0)
                    activeConfig?.let { updateNotification(it) }
                    notifyStateChanged()
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                if (isStreaming.get() && focusPaused.getAndSet(false)) {
                    pausedByCall.set(false)
                    activeConfig?.let { updateNotification(it) }
                    notifyStateChanged()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_STREAM -> {
                stopStreamingAndSelf(clearPrefs = true, stopId = startId)
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_MUTE -> {
                val nextMuted = !isMuted.get()
                isMuted.set(nextMuted)
                if (nextMuted) {
                    audioLevelMilli.set(0)
                }
                activeConfig?.let { updateNotification(it) }
                StreamTileService.requestRefresh(this)
                notifyStateChanged()
                return if (isStreaming.get()) START_STICKY else START_NOT_STICKY
            }

            ACTION_START_AUTO_PAIRED -> {
                val explicitHostId = intent.getStringExtra(EXTRA_EXPLICIT_HOST_ID)?.trim().orEmpty()
                return beginAutoPairedStream(explicitHostId, startId)
            }

            ACTION_START_STREAM -> {
                val config = readConfigFromIntent(intent)
                val error = config?.validateError() ?: getString(R.string.err_invalid_config)
                if (config == null || config.validateError() != null) {
                    lastError = error
                    clearPersistedState(this)
                    notifyStateChanged()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                return beginStream(config, startId)
            }

            null -> {
                val saved = loadPersistedConfig(this)
                if (saved == null) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                return beginStream(saved, startId)
            }

            else -> {
                if (isStreaming.get()) {
                    return START_STICKY
                }
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
    }

    private fun beginStream(config: StreamConfig, startId: Int): Int {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            lastError = getString(R.string.err_mic_permission)
            clearPersistedState(this)
            notifyStateChanged()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        stopWorker()
        activeConfig = config
        lastError = null
        activeInputName = null
        currentConfig = config
        packetsSent.set(0L)
        isMuted.set(false)
        focusPaused.set(false)
        pausedByCall.set(false)
        audioLevelMilli.set(0)
        latencyMs.set(-1)
        desktopReachable.set(true)
        activeCodec = if (config.codec == AppPrefs.CODEC_OPUS && OpusAudioEncoder.isSupported()) {
            AppPrefs.CODEC_OPUS
        } else {
            AppPrefs.CODEC_PCM16
        }
        activeTargetIp = config.targetIp.trim()
        activeTargetName = config.pairedHostName.ifBlank { config.targetIp.trim() }
        resolvingTarget.set(false)
        networkChangedFlag.set(false)
        udpSocketResetNeeded.set(false)
        liveTargetAddress.set(runCatching { InetAddress.getByName(config.targetIp.trim()) }.getOrNull())
        sessionId = generatePositiveSessionId()
        startedAtMs = System.currentTimeMillis()
        isStreaming.set(true)

        savePersistedConfig(this, config)
        if (!tryPromoteForegroundNotification(buildNotification(config))) {
            isStreaming.set(false)
            activeConfig = null
            currentConfig = null
            activeTargetIp = ""
            activeTargetName = ""
            clearPersistedState(this)
            lastError = getString(R.string.err_fgs_blocked)
            StreamTileService.requestRefresh(this)
            notifyStateChanged()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        acquireWakeLock()
        acquireWifiLock()
        registerNetworkCallback()
        requestAudioFocus()
        StreamTileService.requestRefresh(this)
        notifyStateChanged()
        startWorker(config)
        return START_STICKY
    }

    private fun beginAutoPairedStream(explicitHostId: String, startId: Int): Int {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            lastError = getString(R.string.err_mic_permission)
            clearPersistedState(this)
            notifyStateChanged()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        stopWorker()
        activeConfig = null
        currentConfig = null
        lastError = null
        activeInputName = null
        packetsSent.set(0L)
        isMuted.set(false)
        focusPaused.set(false)
        pausedByCall.set(false)
        audioLevelMilli.set(0)
        latencyMs.set(-1)
        desktopReachable.set(true)
        activeTargetIp = ""
        activeTargetName = ""
        resolvingTarget.set(true)
        sessionId = 0L
        startedAtMs = 0L
        isStreaming.set(true)

        if (!tryPromoteForegroundNotification(buildConnectingNotification())) {
            isStreaming.set(false)
            resolvingTarget.set(false)
            lastError = getString(R.string.err_fgs_blocked)
            StreamTileService.requestRefresh(this)
            notifyStateChanged()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        StreamTileService.requestRefresh(this)
        notifyStateChanged()

        workerRunning.set(true)
        val thread = Thread({
            resolveAndLaunchAutoPaired(explicitHostId, startId)
        }, "MicOWirelessResolveThread")
        workerThread = thread
        thread.start()
        return START_NOT_STICKY
    }

    private fun resolveAndLaunchAutoPaired(explicitHostId: String, startId: Int) {
        val prefs = AppPrefs(this)
        val paired = prefs.pairedComputers

        fun buildManualFallback(): StreamConfig? {
            if (!prefs.manualModeEnabled) return null
            val candidate = StreamConfig(
                targetIp = prefs.targetIp,
                port = prefs.port,
                secureMode = prefs.secureMode,
                pairCode = prefs.pairCode,
                packetDurationMs = prefs.packetDurationMs,
                channels = prefs.channels,
                autoGain = prefs.autoGain,
                echoCancel = prefs.echoCancel,
                noiseSuppress = prefs.noiseSuppress,
                inputDeviceId = prefs.inputDeviceId,
                codec = prefs.codec,
                opusBitrateKbps = prefs.opusBitrateKbps,
            )
            return if (candidate.validateError() == null) candidate else null
        }

        fun failResolve(message: String) {
            if (!workerRunning.get()) return
            mainHandler.post {
                lastError = message
                stopStreamingAndSelf(clearPrefs = true, stopId = startId)
            }
        }

        if (paired.isEmpty()) {
            val manual = buildManualFallback()
            if (manual != null) {
                mainHandler.post {
                    if (workerRunning.get()) {
                        beginStream(manual, startId)
                    }
                }
            } else {
                failResolve(getString(R.string.err_no_paired_computers))
            }
            return
        }

        val online = runCatching {
            DesktopDiscovery.probePairedDesktops(
                computers = paired,
                deviceName = friendlyDeviceName(),
                timeoutMs = 1_000,
            )
        }.getOrDefault(emptyMap())

        if (!workerRunning.get()) return

        for ((hostId, desktop) in online) {
            prefs.updatePairedComputerAddress(hostId, desktop.ip, desktop.port, desktop.name)
        }

        when (
            val resolution = PairedComputerStore.resolveTarget(
                paired = prefs.pairedComputers,
                onlineByHostId = online,
                preferredHostId = prefs.preferredHostId,
                explicitHostId = explicitHostId,
            )
        ) {
            is TargetResolution.Resolved -> {
                val pc = resolution.computer
                val resolvedConfig = StreamConfig(
                    targetIp = resolution.liveIp,
                    port = pc.port,
                    secureMode = pc.secureMode,
                    pairCode = pc.pairCode,
                    packetDurationMs = prefs.packetDurationMs,
                    channels = prefs.channels,
                    autoGain = prefs.autoGain,
                    echoCancel = prefs.echoCancel,
                    noiseSuppress = prefs.noiseSuppress,
                    inputDeviceId = prefs.inputDeviceId,
                    codec = prefs.codec,
                    opusBitrateKbps = prefs.opusBitrateKbps,
                    pairedHostId = pc.hostId,
                    pairedHostName = pc.name,
                )
                mainHandler.post {
                    if (workerRunning.get()) {
                        beginStream(resolvedConfig, startId)
                    }
                }
            }

            is TargetResolution.MultipleOnlineNoPreferred -> {
                failResolve(getString(R.string.err_multiple_pcs_online_fmt, resolution.online.size))
            }

            TargetResolution.NoneOnline -> {
                val manual = buildManualFallback()
                if (manual != null) {
                    mainHandler.post {
                        if (workerRunning.get()) {
                            beginStream(manual, startId)
                        }
                    }
                } else {
                    failResolve(getString(R.string.err_no_paired_online))
                }
            }

            TargetResolution.NoPairedComputers -> {
                failResolve(getString(R.string.err_no_paired_computers))
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val config = activeConfig
        if (isStreaming.get() && config != null) {
            promoteForeground(config)
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        lastError = getString(R.string.err_service_timeout)
        stopStreamingAndSelf(clearPrefs = true, stopId = startId)
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        stopWorker()
        abandonAudioFocus()
        releaseWakeLock()
        releaseWifiLock()
        audioLevelMilli.set(0)
        latencyMs.set(-1)
        desktopReachable.set(true)
        pausedByCall.set(false)
        focusPaused.set(false)
        networkChangedFlag.set(false)
        udpSocketResetNeeded.set(false)
        liveTargetAddress.set(null)
        activeTargetIp = ""
        activeTargetName = ""
        resolvingTarget.set(false)
        isMuted.set(false)
        if (isStreaming.getAndSet(false)) {
            sessionId = 0L
            startedAtMs = 0L
            activeInputName = null
            StreamTileService.requestRefresh(this)
            notifyStateChanged()
        }
        super.onDestroy()
    }

    private fun registerNetworkCallback() {
        unregisterNetworkCallback()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networkChangedFlag.set(true)
                udpSocketResetNeeded.set(true)
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: android.net.LinkProperties,
            ) {
                networkChangedFlag.set(true)
            }
        }
        networkCallback = callback
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun requestAudioFocus() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
            .build()
        audioFocusRequest = req
        runCatching { am.requestAudioFocus(req) }
    }

    private fun abandonAudioFocus() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioFocusRequest?.let { req ->
            runCatching { am.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
    }

    private fun updateNotification(config: StreamConfig) {
        if (isStreaming.get()) {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, buildNotification(config))
        }
    }

    private fun promoteForeground(config: StreamConfig) {
        tryPromoteForegroundNotification(buildNotification(config))
    }

    private fun tryPromoteForegroundNotification(notification: Notification): Boolean {
        val foregroundServiceType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                foregroundServiceType,
            )
            true
        } catch (_: SecurityException) {
            false
        } catch (error: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is android.app.ForegroundServiceStartNotAllowedException
            ) {
                false
            } else {
                false
            }
        }
    }

    private fun buildConnectingNotification(): Notification {
        createChannelIfNeeded()
        val launchIntent =
            packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent(this, MainActivity::class.java)
        val pendingIntentFlags =
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent =
            PendingIntent.getActivity(this, 0, launchIntent, pendingIntentFlags)
        val stopIntent =
            Intent(this, StreamForegroundService::class.java).apply {
                action = ACTION_STOP_STREAM
            }
        val stopPendingIntent =
            PendingIntent.getService(this, 1, stopIntent, pendingIntentFlags)

        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(getString(R.string.notif_title_connecting))
            .setContentText(getString(R.string.notif_content_connecting))
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun startWorker(config: StreamConfig) {
        workerRunning.set(true)
        val capturedSessionId = sessionId
        val thread = Thread({
            runAudioStreamLoop(config, capturedSessionId)
        }, "MicOWirelessAudioThread")
        workerThread = thread
        thread.start()

        if (config.port in 1..65534) {
            val hbThread = Thread({
                runUdpHeartbeatLoop(config)
            }, "MicOWirelessHeartbeatThread")
            heartbeatThread = hbThread
            hbThread.start()
        }
    }

    private fun stopWorker() {
        workerRunning.set(false)
        runCatching { heartbeatSocket?.close() }
        heartbeatSocket = null

        val hbThread = heartbeatThread
        heartbeatThread = null
        if (hbThread != null && hbThread !== Thread.currentThread()) {
            hbThread.interrupt()
            try {
                hbThread.join(1_000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        val thread = workerThread
        workerThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            thread.interrupt()
            try {
                thread.join(1_800L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun friendlyDeviceName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isEmpty() -> manufacturer.ifEmpty { "Android phone" }
            manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "${manufacturer.replaceFirstChar { it.uppercaseChar() }} $model"
        }
    }

    private fun runUdpHeartbeatLoop(config: StreamConfig) {
        val discoveryPort = config.port + DesktopDiscovery.DISCOVERY_PORT_OFFSET
        val deviceName = friendlyDeviceName()

        var socket = runCatching { DatagramSocket() }.getOrNull() ?: return
        heartbeatSocket = socket
        var missedPings = 0
        var lastRediscoverMs = 0L
        val recvBuffer = ByteArray(1024)

        try {
            socket.soTimeout = 1_000
            while (workerRunning.get() && !Thread.currentThread().isInterrupted) {
                val netChanged = networkChangedFlag.getAndSet(false)
                if (netChanged) {
                    runCatching { socket.close() }
                    socket = runCatching { DatagramSocket().apply { soTimeout = 1_000 } }.getOrNull()
                        ?: break
                    heartbeatSocket = socket
                }

                val nowMs = SystemClock.elapsedRealtime()
                val shouldRediscover = config.pairedHostId.isNotBlank() &&
                    (netChanged || missedPings >= 2) &&
                    (nowMs - lastRediscoverMs >= 2_500L)
                if (shouldRediscover) {
                    lastRediscoverMs = nowMs
                    val found = DesktopDiscovery.findPairedDesktop(
                        audioPort = config.port,
                        pairedHostId = config.pairedHostId,
                        pairCode = config.pairCode,
                        secureMode = config.secureMode,
                        lastKnownIp = activeTargetIp.ifBlank { config.targetIp },
                        deviceName = deviceName,
                        timeoutMs = 900,
                    )
                    if (found != null && workerRunning.get()) {
                        val resolvedAddr = runCatching { InetAddress.getByName(found.ip) }.getOrNull()
                        if (resolvedAddr != null) {
                            val ipChanged = activeTargetIp != found.ip
                            liveTargetAddress.set(resolvedAddr)
                            activeTargetIp = found.ip
                            if (ipChanged) {
                                udpSocketResetNeeded.set(true)
                                val appPrefs = AppPrefs(this)
                                appPrefs.targetIp = found.ip
                                appPrefs.updatePairedComputerAddress(config.pairedHostId, found.ip, found.port, found.name)
                                activeConfig = activeConfig?.copy(targetIp = found.ip)
                                activeConfig?.let {
                                    savePersistedConfig(this, it)
                                    updateNotification(it)
                                }
                            }
                            missedPings = 0
                            desktopReachable.set(true)
                            notifyStateChanged()
                        }
                    }
                }

                val targetAddress = liveTargetAddress.get()
                    ?: runCatching { InetAddress.getByName(activeTargetIp.ifBlank { config.targetIp }) }.getOrNull()
                if (targetAddress != null) {
                    val sentAt = SystemClock.elapsedRealtime()
                    val lastRtt = latencyMs.get().takeIf { it >= 0 }
                    val payload = DesktopDiscovery.buildPingPayload(sentAt, lastRtt, deviceName)
                    runCatching {
                        socket.send(DatagramPacket(payload, payload.size, targetAddress, discoveryPort))
                    }

                    val packet = DatagramPacket(recvBuffer, recvBuffer.size)
                    val gotPong = try {
                        socket.receive(packet)
                        val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                        val pong = DesktopDiscovery.parsePongPayload(text)
                        pong != null && pong.sentAtMs == sentAt
                    } catch (_: Exception) {
                        false
                    }

                    if (!workerRunning.get()) break

                    if (gotPong) {
                        val rtt = (SystemClock.elapsedRealtime() - sentAt).coerceIn(0L, 9_999L).toInt()
                        missedPings = 0
                        latencyMs.set(rtt)
                        desktopReachable.set(true)
                        notifyStateChanged()
                    } else {
                        missedPings += 1
                        if (missedPings >= 3) {
                            val changed = desktopReachable.getAndSet(false) || latencyMs.get() >= 0
                            latencyMs.set(-1)
                            if (changed) {
                                notifyStateChanged()
                            }
                        }
                    }
                }

                try {
                    Thread.sleep(1_500L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        } finally {
            runCatching { socket.close() }
            if (heartbeatSocket === socket) {
                heartbeatSocket = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun runAudioStreamLoop(
        config: StreamConfig,
        streamSessionId: Long,
    ) {
        var fatalError: String? = null
        val deviceName = friendlyDeviceName()

        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

            var initialIp = config.targetIp.trim()
            if (config.pairedHostId.isNotBlank()) {
                val found = DesktopDiscovery.findPairedDesktop(
                    audioPort = config.port,
                    pairedHostId = config.pairedHostId,
                    pairCode = config.pairCode,
                    secureMode = config.secureMode,
                    lastKnownIp = initialIp,
                    deviceName = deviceName,
                    timeoutMs = 800,
                )
                if (found != null && workerRunning.get()) {
                    initialIp = found.ip
                    val appPrefs = AppPrefs(this)
                    appPrefs.targetIp = found.ip
                    appPrefs.updatePairedComputerAddress(config.pairedHostId, found.ip, found.port, found.name)
                    activeConfig = activeConfig?.copy(targetIp = found.ip)
                    activeConfig?.let {
                        savePersistedConfig(this, it)
                        updateNotification(it)
                    }
                }
            }
            activeTargetIp = initialIp
            val fallbackAddress = InetAddress.getByName(initialIp)
            liveTargetAddress.set(fallbackAddress)
            notifyStateChanged()

            val pairingKey: SecretKeySpec? = if (config.secureMode) {
                Mow2Protocol.derivePairingKey(config.pairCode)
            } else {
                null
            }
            val reusableCipher = if (config.secureMode) {
                Cipher.getInstance(Mow2Protocol.CIPHER_ALGORITHM)
            } else {
                null
            }

            // Initialize Opus encoder if requested & supported, otherwise fall back to PCM16.
            val captureDurationMs = if (config.codec == AppPrefs.CODEC_OPUS && config.packetDurationMs == 30) {
                20
            } else {
                config.packetDurationMs
            }
            val captureBytes = ((config.sampleRate * captureDurationMs) / 1000).coerceAtLeast(1) *
                config.channels * 2
            var opusEncoder: OpusAudioEncoder? = null
            if (config.codec == AppPrefs.CODEC_OPUS && OpusAudioEncoder.isSupported()) {
                opusEncoder = runCatching {
                    OpusAudioEncoder(
                        sampleRate = config.sampleRate,
                        channels = config.channels,
                        bitrateBps = config.opusBitrateKbps.coerceIn(32, 128) * 1000,
                        maxInputSizeBytes = captureBytes * 2,
                    )
                }.getOrNull()
            }
            val payloadFormat = if (opusEncoder != null) {
                activeCodec = AppPrefs.CODEC_OPUS
                Mow2Protocol.PAYLOAD_FORMAT_OPUS
            } else {
                activeCodec = AppPrefs.CODEC_PCM16
                Mow2Protocol.PAYLOAD_FORMAT_PCM16
            }
            notifyStateChanged()

            var udpSocket: DatagramSocket? = DatagramSocket()
            var udpErrors = 0

            val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            var sequence = 0
            var lastNotifyMs = 0L
            val pcmBuffer = ByteArray(captureBytes)
            val startUs = SystemClock.elapsedRealtime() * 1000L
            var sampleCursor = 0L

            try {
                while (workerRunning.get() && !Thread.currentThread().isInterrupted) {
                    // Pause microphone hardware capture cleanly during phone calls / audio focus loss.
                    if (focusPaused.get()) {
                        audioLevelMilli.set(0)
                        try {
                            Thread.sleep(200L)
                        } catch (_: InterruptedException) {
                            break
                        }
                        continue
                    }

                    // Acquire & configure AudioRecord (re-opened automatically after a call ends).
                    var audioRecord: AudioRecord? = null
                    var echoCanceler: AcousticEchoCanceler? = null
                    var noiseSuppressor: NoiseSuppressor? = null
                    var gainControl: AutomaticGainControl? = null
                    var previousAudioMode: Int? = null
                    var usedCommunicationDevice = false
                    var startedBluetoothSco = false

                    try {
                        val selectedDevice = AudioInputManager.findDeviceById(audioManager, config.inputDeviceId)
                        val wantsBluetoothRoute = selectedDevice != null &&
                            AudioInputManager.isBluetoothInputType(selectedDevice.type)

                        val useVoiceProcessing = config.echoCancel || config.noiseSuppress || wantsBluetoothRoute
                        if (useVoiceProcessing) {
                            previousAudioMode = runCatching { audioManager?.mode }.getOrNull()
                            runCatching { audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION }
                        }

                        if (wantsBluetoothRoute && audioManager != null) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                usedCommunicationDevice = runCatching {
                                    audioManager.setCommunicationDevice(selectedDevice)
                                }.getOrDefault(false)
                            } else {
                                @Suppress("DEPRECATION")
                                runCatching {
                                    audioManager.startBluetoothSco()
                                    audioManager.isBluetoothScoOn = true
                                    startedBluetoothSco = true
                                }
                            }
                        }

                        val channelMask = if (config.channels == 2) {
                            AudioFormat.CHANNEL_IN_STEREO
                        } else {
                            AudioFormat.CHANNEL_IN_MONO
                        }
                        val audioFormat = AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(config.sampleRate)
                            .setChannelMask(channelMask)
                            .build()

                        val minBufferSize = AudioRecord.getMinBufferSize(
                            config.sampleRate,
                            channelMask,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                        if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
                            throw IllegalStateException("Audio configuration is not supported by this device.")
                        }
                        val bufferSize = maxOf(minBufferSize * 2, captureBytes * 4)
                        val audioSource = if (useVoiceProcessing) {
                            MediaRecorder.AudioSource.VOICE_COMMUNICATION
                        } else {
                            MediaRecorder.AudioSource.MIC
                        }

                        audioRecord = AudioRecord.Builder()
                            .setAudioSource(audioSource)
                            .setAudioFormat(audioFormat)
                            .setBufferSizeInBytes(bufferSize)
                            .build()
                        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                            throw IllegalStateException("Could not initialize microphone capture.")
                        }
                        if (selectedDevice != null) {
                            audioRecord.setPreferredDevice(selectedDevice)
                        }

                        val audioSessionId = audioRecord.audioSessionId
                        if (config.echoCancel && AcousticEchoCanceler.isAvailable()) {
                            echoCanceler = runCatching {
                                AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
                            }.getOrNull()
                        }
                        if (config.noiseSuppress && NoiseSuppressor.isAvailable()) {
                            noiseSuppressor = runCatching {
                                NoiseSuppressor.create(audioSessionId)?.apply { enabled = true }
                            }.getOrNull()
                        }
                        if (config.autoGain && AutomaticGainControl.isAvailable()) {
                            gainControl = runCatching {
                                AutomaticGainControl.create(audioSessionId)?.apply { enabled = true }
                            }.getOrNull()
                        }

                        audioRecord.startRecording()
                        if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                            throw IllegalStateException("Microphone could not enter recording state.")
                        }

                        activeInputName = AudioInputManager.describeDevice(audioRecord.routedDevice)
                            ?: AudioInputManager.describeDevice(selectedDevice)
                        notifyStateChanged()

                        while (workerRunning.get() && !focusPaused.get() && !Thread.currentThread().isInterrupted) {
                            var offset = 0
                            while (offset < pcmBuffer.size && workerRunning.get() && !focusPaused.get() && !Thread.currentThread().isInterrupted) {
                                val read = audioRecord.read(
                                    pcmBuffer,
                                    offset,
                                    pcmBuffer.size - offset,
                                    AudioRecord.READ_BLOCKING,
                                )
                                if (read > 0) {
                                    offset += read
                                } else if (read < 0) {
                                    if (!workerRunning.get() || focusPaused.get()) break
                                    throw IllegalStateException("AudioRecord read failed with code $read.")
                                }
                            }
                            if (offset < pcmBuffer.size) {
                                break
                            }

                            if (isMuted.get()) {
                                pcmBuffer.fill(0)
                                audioLevelMilli.set(0)
                            } else {
                                val level = Mow2Protocol.computePcm16Level(pcmBuffer)
                                audioLevelMilli.set((level * 1000f).toInt().coerceIn(0, 1000))
                            }

                            val payloads: List<ByteArray> = if (opusEncoder != null) {
                                val ptsUs = startUs + (sampleCursor * 1_000_000L) / config.sampleRate
                                sampleCursor += captureBytes / (config.channels * 2)
                                opusEncoder.encodeFrame(pcmBuffer, ptsUs)
                            } else {
                                listOf(pcmBuffer)
                            }

                            val targetAddress = liveTargetAddress.get() ?: fallbackAddress
                            if (udpSocketResetNeeded.getAndSet(false)) {
                                runCatching { udpSocket?.close() }
                                udpSocket = runCatching { DatagramSocket() }.getOrNull()
                                udpErrors = 0
                            }

                            for (audioPayload in payloads) {
                                val packet = Mow2Protocol.buildAudioPacket(
                                    sequence = sequence,
                                    sessionId = streamSessionId,
                                    sampleRate = config.sampleRate,
                                    channels = config.channels,
                                    pcm16Payload = audioPayload,
                                    secureMode = config.secureMode,
                                    pairingKey = pairingKey,
                                    reusableCipher = reusableCipher,
                                    payloadFormat = payloadFormat,
                                )
                                sequence += 1

                                val sock = udpSocket ?: runCatching { DatagramSocket() }.getOrNull().also { udpSocket = it }
                                if (sock != null) {
                                    val sent = runCatching {
                                        sock.send(DatagramPacket(packet, packet.size, targetAddress, config.port))
                                    }.isSuccess
                                    if (sent) {
                                        udpErrors = 0
                                        packetsSent.incrementAndGet()
                                    } else {
                                        udpErrors += 1
                                        if (udpErrors >= 5) {
                                            runCatching { sock.close() }
                                            udpSocket = runCatching { DatagramSocket() }.getOrNull()
                                            udpErrors = 0
                                        }
                                    }
                                }
                            }

                            val nowMs = SystemClock.elapsedRealtime()
                            if (nowMs - lastNotifyMs >= 100L) {
                                lastNotifyMs = nowMs
                                notifyStateChanged()
                            }
                        }
                    } finally {
                        runCatching { echoCanceler?.release() }
                        runCatching { noiseSuppressor?.release() }
                        runCatching { gainControl?.release() }
                        runCatching {
                            audioRecord?.let {
                                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                                    it.stop()
                                }
                                it.release()
                            }
                        }
                        if (usedCommunicationDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching { audioManager?.clearCommunicationDevice() }
                        }
                        if (startedBluetoothSco) {
                            @Suppress("DEPRECATION")
                            runCatching {
                                audioManager?.isBluetoothScoOn = false
                                audioManager?.stopBluetoothSco()
                            }
                        }
                        if (audioManager != null && previousAudioMode != null) {
                            runCatching { audioManager.mode = previousAudioMode }
                        }
                    }
                }
            } finally {
                runCatching { opusEncoder?.release() }
                runCatching { udpSocket?.close() }
            }
        } catch (error: Exception) {
            if (workerRunning.get()) {
                fatalError = error.message ?: "Streaming failed unexpectedly."
            }
        }

        if (fatalError != null) {
            mainHandler.post {
                lastError = fatalError
                stopStreamingAndSelf(clearPrefs = true)
            }
        }
    }

    private fun stopStreamingAndSelf(clearPrefs: Boolean, stopId: Int? = null) {
        if (clearPrefs) {
            clearPersistedState(this)
        }
        unregisterNetworkCallback()
        stopWorker()
        abandonAudioFocus()
        releaseWakeLock()
        releaseWifiLock()
        isStreaming.set(false)
        isMuted.set(false)
        focusPaused.set(false)
        pausedByCall.set(false)
        networkChangedFlag.set(false)
        udpSocketResetNeeded.set(false)
        liveTargetAddress.set(null)
        activeTargetIp = ""
        activeTargetName = ""
        resolvingTarget.set(false)
        audioLevelMilli.set(0)
        latencyMs.set(-1)
        desktopReachable.set(true)
        sessionId = 0L
        startedAtMs = 0L
        activeInputName = null
        activeConfig = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        StreamTileService.requestRefresh(this)
        notifyStateChanged()
        if (stopId != null) {
            stopSelf(stopId)
        } else {
            stopSelf()
        }
    }

    private fun buildNotification(config: StreamConfig): Notification {
        createChannelIfNeeded()
        val launchIntent =
            packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent(this, MainActivity::class.java)
        val pendingIntentFlags =
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent =
            PendingIntent.getActivity(this, 0, launchIntent, pendingIntentFlags)

        val stopIntent =
            Intent(this, StreamForegroundService::class.java).apply {
                action = ACTION_STOP_STREAM
            }
        val stopPendingIntent =
            PendingIntent.getService(this, 1, stopIntent, pendingIntentFlags)

        val muteIntent =
            Intent(this, StreamForegroundService::class.java).apply {
                action = ACTION_TOGGLE_MUTE
            }
        val mutePendingIntent =
            PendingIntent.getService(this, 2, muteIntent, pendingIntentFlags)

        val mutedNow = isMuted.get()
        val pausedNow = pausedByCall.get()
        val securityLabel = getString(
            if (config.secureMode) R.string.chip_encrypted else R.string.chip_unencrypted,
        )
        val channelLabel = getString(
            if (config.channels == 1) R.string.label_mono else R.string.label_stereo,
        )
        val title = getString(
            when {
                pausedNow -> R.string.notif_title_paused_call
                mutedNow -> R.string.notif_title_muted
                else -> R.string.notif_title_streaming
            },
        )
        val muteActionLabel = getString(
            if (mutedNow) R.string.notif_action_unmute else R.string.notif_action_mute,
        )

        val displayTarget = config.pairedHostName.ifBlank { activeTargetIp.ifBlank { config.targetIp } }
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(title)
            .setContentText(
                getString(
                    R.string.notif_content_fmt,
                    displayTarget,
                    config.port,
                    securityLabel,
                    config.packetDurationMs,
                    channelLabel,
                ),
            )
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, muteActionLabel, mutePendingIntent)
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun createChannelIfNeeded() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) {
            return
        }
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                description = getString(R.string.notif_channel_desc)
            }
        manager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        val manager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (wakeLock?.isHeld == true) return
        wakeLock = manager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:StreamWakeLock",
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    private fun acquireWifiLock() {
        val manager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        if (wifiLock?.isHeld == true) return
        val lockMode =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
        wifiLock = manager.createWifiLock(lockMode, "$packageName:StreamWifiLock").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWifiLock() {
        wifiLock?.let {
            if (it.isHeld) it.release()
        }
        wifiLock = null
    }

    companion object {
        private const val CHANNEL_ID = "micowireless_streaming"
        private const val NOTIFICATION_ID = 49000
        private const val PREFS_NAME = "micowireless_stream_state"

        const val ACTION_START_STREAM = "dev.micowireless.micowireless_mobile.ACTION_START_STREAM"
        const val ACTION_START_AUTO_PAIRED = "dev.micowireless.micowireless_mobile.ACTION_START_AUTO_PAIRED"
        const val ACTION_STOP_STREAM = "dev.micowireless.micowireless_mobile.ACTION_STOP_STREAM"
        const val ACTION_TOGGLE_MUTE = "dev.micowireless.micowireless_mobile.ACTION_TOGGLE_MUTE"

        private const val EXTRA_EXPLICIT_HOST_ID = "explicitHostId"

        private const val EXTRA_TARGET_IP = "targetIp"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_SECURE_MODE = "secureMode"
        private const val EXTRA_PAIR_CODE = "pairCode"
        private const val EXTRA_PACKET_DURATION_MS = "packetDurationMs"
        private const val EXTRA_CHANNELS = "channels"
        private const val EXTRA_AUTO_GAIN = "autoGain"
        private const val EXTRA_ECHO_CANCEL = "echoCancel"
        private const val EXTRA_NOISE_SUPPRESS = "noiseSuppress"
        private const val EXTRA_INPUT_DEVICE_ID = "inputDeviceId"
        private const val EXTRA_CODEC = "codec"
        private const val EXTRA_OPUS_BITRATE = "opusBitrateKbps"
        private const val EXTRA_PAIRED_HOST_ID = "pairedHostId"
        private const val EXTRA_PAIRED_HOST_NAME = "pairedHostName"
        private const val PREF_WANT_STREAMING = "wantStreaming"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val secureRandom = SecureRandom()
        private val listeners = CopyOnWriteArraySet<StateListener>()

        private val isStreaming = AtomicBoolean(false)
        private val resolvingTarget = AtomicBoolean(false)
        private val isMuted = AtomicBoolean(false)
        private val pausedByCall = AtomicBoolean(false)
        private val audioLevelMilli = AtomicInteger(0)
        private val latencyMs = AtomicInteger(-1)
        private val desktopReachable = AtomicBoolean(true)
        private val packetsSent = AtomicLong(0L)

        @Volatile
        private var sessionId: Long = 0L

        @Volatile
        private var startedAtMs: Long = 0L

        @Volatile
        private var currentConfig: StreamConfig? = null

        @Volatile
        private var activeInputName: String? = null

        @Volatile
        private var activeCodec: String = AppPrefs.CODEC_PCM16

        @Volatile
        private var activeTargetIp: String = ""

        @Volatile
        private var activeTargetName: String = ""

        @Volatile
        private var lastError: String? = null

        fun addStateListener(listener: StateListener) {
            listeners.add(listener)
        }

        fun removeStateListener(listener: StateListener) {
            listeners.remove(listener)
        }

        fun currentStatus(): StreamStatus {
            val streaming = isStreaming.get()
            val resolving = streaming && resolvingTarget.get()
            val muted = isMuted.get()
            val paused = pausedByCall.get()
            val level = if (streaming && !resolving && !muted && !paused) audioLevelMilli.get() / 1000f else 0f
            val rtt = if (streaming && !resolving) latencyMs.get() else -1
            val reachable = if (streaming && !resolving) desktopReachable.get() else true
            val resolvedIp = if (streaming) activeTargetIp.ifBlank { currentConfig?.targetIp.orEmpty() } else ""
            val resolvedName = if (streaming) activeTargetName.ifBlank { resolvedIp } else ""
            return StreamStatus(
                isStreaming = streaming,
                isMuted = muted,
                pausedByCall = paused,
                audioLevel = level,
                latencyMs = rtt,
                desktopReachable = reachable,
                activeCodec = activeCodec,
                activeTargetIp = resolvedIp,
                targetName = resolvedName,
                resolvingTarget = resolving,
                packetsSent = packetsSent.get(),
                sessionId = sessionId,
                startedAtMs = startedAtMs,
                config = currentConfig,
                activeInputName = activeInputName,
                lastError = lastError,
            )
        }

        fun toggleMute(context: Context) {
            if (isStreaming.get()) {
                val intent = Intent(context, StreamForegroundService::class.java).apply {
                    action = ACTION_TOGGLE_MUTE
                }
                context.startService(intent)
            }
        }

        private fun generatePositiveSessionId(): Long {
            val value = secureRandom.nextLong() and Long.MAX_VALUE
            return if (value == 0L) 1L else value
        }

        private fun notifyStateChanged() {
            val snapshot = currentStatus()
            mainHandler.post {
                for (listener in listeners) {
                    listener.onStreamStateChanged(snapshot)
                }
            }
        }

        fun startAutoPairedStream(context: Context, explicitHostId: String = "") {
            val intent = Intent(context, StreamForegroundService::class.java).apply {
                action = ACTION_START_AUTO_PAIRED
                putExtra(EXTRA_EXPLICIT_HOST_ID, explicitHostId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startStream(context: Context, config: StreamConfig) {
            val intent = Intent(context, StreamForegroundService::class.java).apply {
                action = ACTION_START_STREAM
                putExtra(EXTRA_TARGET_IP, config.targetIp)
                putExtra(EXTRA_PORT, config.port)
                putExtra(EXTRA_SECURE_MODE, config.secureMode)
                putExtra(EXTRA_PAIR_CODE, config.pairCode)
                putExtra(EXTRA_PACKET_DURATION_MS, config.packetDurationMs)
                putExtra(EXTRA_CHANNELS, config.channels)
                putExtra(EXTRA_AUTO_GAIN, config.autoGain)
                putExtra(EXTRA_ECHO_CANCEL, config.echoCancel)
                putExtra(EXTRA_NOISE_SUPPRESS, config.noiseSuppress)
                putExtra(EXTRA_INPUT_DEVICE_ID, config.inputDeviceId)
                putExtra(EXTRA_CODEC, config.codec)
                putExtra(EXTRA_OPUS_BITRATE, config.opusBitrateKbps)
                putExtra(EXTRA_PAIRED_HOST_ID, config.pairedHostId)
                putExtra(EXTRA_PAIRED_HOST_NAME, config.pairedHostName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopStream(context: Context) {
            clearPersistedState(context)
            lastError = null
            if (isStreaming.get()) {
                val intent = Intent(context, StreamForegroundService::class.java).apply {
                    action = ACTION_STOP_STREAM
                }
                context.startService(intent)
            } else {
                context.stopService(Intent(context, StreamForegroundService::class.java))
                notifyStateChanged()
            }
        }

        private fun readConfigFromIntent(intent: Intent): StreamConfig? {
            val config = StreamConfig(
                targetIp = intent.getStringExtra(EXTRA_TARGET_IP)?.trim().orEmpty(),
                port = intent.getIntExtra(EXTRA_PORT, 0),
                secureMode = intent.getBooleanExtra(EXTRA_SECURE_MODE, true),
                pairCode = intent.getStringExtra(EXTRA_PAIR_CODE)?.trim().orEmpty(),
                packetDurationMs = intent.getIntExtra(EXTRA_PACKET_DURATION_MS, 20),
                channels = intent.getIntExtra(EXTRA_CHANNELS, 1),
                autoGain = intent.getBooleanExtra(EXTRA_AUTO_GAIN, true),
                echoCancel = intent.getBooleanExtra(EXTRA_ECHO_CANCEL, true),
                noiseSuppress = intent.getBooleanExtra(EXTRA_NOISE_SUPPRESS, true),
                inputDeviceId = intent.getIntExtra(EXTRA_INPUT_DEVICE_ID, AudioInputManager.AUTO_DEVICE_ID),
                codec = intent.getStringExtra(EXTRA_CODEC)?.ifBlank { AppPrefs.CODEC_OPUS } ?: AppPrefs.CODEC_OPUS,
                opusBitrateKbps = intent.getIntExtra(EXTRA_OPUS_BITRATE, AppPrefs.DEFAULT_OPUS_BITRATE_KBPS),
                pairedHostId = intent.getStringExtra(EXTRA_PAIRED_HOST_ID)?.trim().orEmpty(),
                pairedHostName = intent.getStringExtra(EXTRA_PAIRED_HOST_NAME)?.trim().orEmpty(),
            )
            return if (config.validateError() == null) config else null
        }

        private fun savePersistedConfig(context: Context, config: StreamConfig) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_WANT_STREAMING, true)
                .putString(EXTRA_TARGET_IP, config.targetIp)
                .putInt(EXTRA_PORT, config.port)
                .putBoolean(EXTRA_SECURE_MODE, config.secureMode)
                .putString(EXTRA_PAIR_CODE, if (config.secureMode) config.pairCode else "")
                .putInt(EXTRA_PACKET_DURATION_MS, config.packetDurationMs)
                .putInt(EXTRA_CHANNELS, config.channels)
                .putBoolean(EXTRA_AUTO_GAIN, config.autoGain)
                .putBoolean(EXTRA_ECHO_CANCEL, config.echoCancel)
                .putBoolean(EXTRA_NOISE_SUPPRESS, config.noiseSuppress)
                .putInt(EXTRA_INPUT_DEVICE_ID, config.inputDeviceId)
                .putString(EXTRA_CODEC, config.codec)
                .putInt(EXTRA_OPUS_BITRATE, config.opusBitrateKbps)
                .putString(EXTRA_PAIRED_HOST_ID, config.pairedHostId)
                .putString(EXTRA_PAIRED_HOST_NAME, config.pairedHostName)
                .apply()
        }

        private fun loadPersistedConfig(context: Context): StreamConfig? {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(PREF_WANT_STREAMING, false)) return null
            val config = StreamConfig(
                targetIp = prefs.getString(EXTRA_TARGET_IP, "")?.trim().orEmpty(),
                port = prefs.getInt(EXTRA_PORT, 0),
                secureMode = prefs.getBoolean(EXTRA_SECURE_MODE, true),
                pairCode = prefs.getString(EXTRA_PAIR_CODE, "")?.trim().orEmpty(),
                packetDurationMs = prefs.getInt(EXTRA_PACKET_DURATION_MS, 20),
                channels = prefs.getInt(EXTRA_CHANNELS, 1),
                autoGain = prefs.getBoolean(EXTRA_AUTO_GAIN, true),
                echoCancel = prefs.getBoolean(EXTRA_ECHO_CANCEL, true),
                noiseSuppress = prefs.getBoolean(EXTRA_NOISE_SUPPRESS, true),
                inputDeviceId = prefs.getInt(EXTRA_INPUT_DEVICE_ID, AudioInputManager.AUTO_DEVICE_ID),
                codec = prefs.getString(EXTRA_CODEC, AppPrefs.CODEC_OPUS)?.ifBlank { AppPrefs.CODEC_OPUS } ?: AppPrefs.CODEC_OPUS,
                opusBitrateKbps = prefs.getInt(EXTRA_OPUS_BITRATE, AppPrefs.DEFAULT_OPUS_BITRATE_KBPS),
                pairedHostId = prefs.getString(EXTRA_PAIRED_HOST_ID, "")?.trim().orEmpty(),
                pairedHostName = prefs.getString(EXTRA_PAIRED_HOST_NAME, "")?.trim().orEmpty(),
            )
            return if (config.validateError() == null) config else null
        }

        private fun clearPersistedState(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_WANT_STREAMING, false)
                .remove(EXTRA_PAIR_CODE)
                .apply()
        }
    }
}
