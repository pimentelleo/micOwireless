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
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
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
import javax.crypto.Cipher

/**
 * ForegroundService (microphone) that owns the entire audio capture, ChaCha20-Poly1305
 * framing, and UDP sending lifecycle in native Kotlin so streaming survives screen-off,
 * backgrounding, and swiping the Activity out of Recents.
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
    ) {
        val sampleRate: Int get() = SAMPLE_RATE
        val packetSamples: Int
            get() = ((SAMPLE_RATE * packetDurationMs) / 1000).coerceAtLeast(1) * channels
        val packetBytes: Int get() = packetSamples * 2
        val estimatedUdpBytes: Int
            get() = packetBytes + Mow2Protocol.HEADER_LEN + Mow2Protocol.POLY1305_TAG_LEN
        val packetsPerSecond: Double get() = 1000.0 / packetDurationMs
        val estimatedBitrateKbps: Double get() = (SAMPLE_RATE * channels * 16) / 1000.0

        fun validateError(): String? {
            if (!isValidIpv4(targetIp.trim())) {
                return "Enter a valid desktop IPv4 address."
            }
            if (port !in 1..65535) {
                return "Port must be between 1 and 65535."
            }
            if (secureMode && pairCode.trim().length < 6) {
                return "Pair code must have at least 6 characters."
            }
            if (packetDurationMs !in 10..60) {
                return "Packet duration must be between 10 and 60 ms."
            }
            if (channels !in 1..2) {
                return "Channel count must be mono or stereo."
            }
            return null
        }

        companion object {
            const val SAMPLE_RATE = 48_000
            const val MTU_SAFE_BYTES = 1400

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
        val audioLevel: Float,
        val latencyMs: Int,
        val desktopReachable: Boolean,
        val packetsSent: Long,
        val sessionId: Long,
        val startedAtMs: Long,
        val config: StreamConfig?,
        val activeInputName: String?,
        val lastError: String?,
    )

    private val workerRunning = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var heartbeatThread: Thread? = null
    @Volatile
    private var heartbeatSocket: DatagramSocket? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var activeConfig: StreamConfig? = null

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
                val cfg = activeConfig
                if (isStreaming.get() && cfg != null) {
                    val manager = getSystemService(NotificationManager::class.java)
                    manager?.notify(NOTIFICATION_ID, buildNotification(cfg))
                }
                StreamTileService.requestRefresh(this)
                notifyStateChanged()
                return if (isStreaming.get()) START_STICKY else START_NOT_STICKY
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
                // START_STICKY recreation after OS killed the process mid-stream.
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
        audioLevelMilli.set(0)
        latencyMs.set(-1)
        desktopReachable.set(true)
        sessionId = generatePositiveSessionId()
        startedAtMs = System.currentTimeMillis()
        isStreaming.set(true)

        savePersistedConfig(this, config)
        promoteForeground(config)
        acquireWakeLock()
        acquireWifiLock()
        StreamTileService.requestRefresh(this)
        notifyStateChanged()
        startWorker(config)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Keep the native microphone stream alive when the user swipes the app from Recents.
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
        stopWorker()
        releaseWakeLock()
        releaseWifiLock()
        audioLevelMilli.set(0)
        latencyMs.set(-1)
        desktopReachable.set(true)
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

    private fun promoteForeground(config: StreamConfig) {
        val foregroundServiceType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(config),
            foregroundServiceType,
        )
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
                runHeartbeatLoop(config)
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
                thread.join(1_500L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun runHeartbeatLoop(config: StreamConfig) {
        val targetAddress = runCatching { InetAddress.getByName(config.targetIp) }.getOrNull() ?: return
        val discoveryPort = config.port + DesktopDiscovery.DISCOVERY_PORT_OFFSET
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val deviceName = when {
            model.isEmpty() -> manufacturer.ifEmpty { "Android phone" }
            manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "${manufacturer.replaceFirstChar { it.uppercaseChar() }} $model"
        }

        val socket = runCatching { DatagramSocket() }.getOrNull() ?: return
        heartbeatSocket = socket
        var missedPings = 0
        val recvBuffer = ByteArray(1024)

        try {
            socket.soTimeout = 1_000
            while (workerRunning.get() && !Thread.currentThread().isInterrupted) {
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
        var audioRecord: AudioRecord? = null
        var echoCanceler: AcousticEchoCanceler? = null
        var noiseSuppressor: NoiseSuppressor? = null
        var gainControl: AutomaticGainControl? = null
        var socket: DatagramSocket? = null
        var audioManager: AudioManager? = null
        var previousAudioMode: Int? = null
        var usedCommunicationDevice = false
        var startedBluetoothSco = false
        var fatalError: String? = null

        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

            val pairingKey = if (config.secureMode) {
                Mow2Protocol.derivePairingKey(config.pairCode)
            } else {
                null
            }
            val reusableCipher = if (config.secureMode) {
                Cipher.getInstance(Mow2Protocol.CIPHER_ALGORITHM)
            } else {
                null
            }
            val targetAddress = InetAddress.getByName(config.targetIp)
            socket = DatagramSocket()

            audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val selectedDevice = AudioInputManager.findDeviceById(audioManager, config.inputDeviceId)
            val wantsBluetoothRoute = selectedDevice != null &&
                AudioInputManager.isBluetoothInputType(selectedDevice.type)

            val useVoiceProcessing = config.echoCancel || config.noiseSuppress || wantsBluetoothRoute
            if (useVoiceProcessing) {
                previousAudioMode = try {
                    audioManager?.mode
                } catch (_: Exception) {
                    null
                }
                try {
                    audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
                } catch (_: Exception) {
                }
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
            val bufferSize = maxOf(minBufferSize * 2, config.packetBytes * 4)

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

            val pcmBuffer = ByteArray(config.packetBytes)
            var sequence = 0
            var lastNotifyMs = 0L

            while (workerRunning.get() && !Thread.currentThread().isInterrupted) {
                var offset = 0
                while (offset < pcmBuffer.size && workerRunning.get() && !Thread.currentThread().isInterrupted) {
                    val read = audioRecord.read(
                        pcmBuffer,
                        offset,
                        pcmBuffer.size - offset,
                        AudioRecord.READ_BLOCKING,
                    )
                    if (read > 0) {
                        offset += read
                    } else if (read < 0) {
                        if (!workerRunning.get()) break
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

                val packet = Mow2Protocol.buildAudioPacket(
                    sequence = sequence,
                    sessionId = streamSessionId,
                    sampleRate = config.sampleRate,
                    channels = config.channels,
                    pcm16Payload = pcmBuffer,
                    secureMode = config.secureMode,
                    pairingKey = pairingKey,
                    reusableCipher = reusableCipher,
                )
                sequence += 1

                socket.send(DatagramPacket(packet, packet.size, targetAddress, config.port))
                packetsSent.incrementAndGet()
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastNotifyMs >= 100L) {
                    lastNotifyMs = nowMs
                    notifyStateChanged()
                }
            }
        } catch (error: Exception) {
            if (workerRunning.get()) {
                fatalError = error.message ?: "Streaming failed unexpectedly."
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
            runCatching { socket?.close() }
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
        stopWorker()
        releaseWakeLock()
        releaseWifiLock()
        isStreaming.set(false)
        isMuted.set(false)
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
        val securityLabel = getString(
            if (config.secureMode) R.string.chip_encrypted else R.string.chip_unencrypted,
        )
        val channelLabel = getString(
            if (config.channels == 1) R.string.label_mono else R.string.label_stereo,
        )
        val title = getString(
            if (mutedNow) R.string.notif_title_muted else R.string.notif_title_streaming,
        )
        val muteActionLabel = getString(
            if (mutedNow) R.string.notif_action_unmute else R.string.notif_action_mute,
        )

        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(title)
            .setContentText(
                getString(
                    R.string.notif_content_fmt,
                    config.targetIp,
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
        const val ACTION_STOP_STREAM = "dev.micowireless.micowireless_mobile.ACTION_STOP_STREAM"
        const val ACTION_TOGGLE_MUTE = "dev.micowireless.micowireless_mobile.ACTION_TOGGLE_MUTE"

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
        private const val PREF_WANT_STREAMING = "wantStreaming"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val secureRandom = SecureRandom()
        private val listeners = CopyOnWriteArraySet<StateListener>()

        private val isStreaming = AtomicBoolean(false)
        private val isMuted = AtomicBoolean(false)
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
        private var lastError: String? = null

        fun addStateListener(listener: StateListener) {
            listeners.add(listener)
        }

        fun removeStateListener(listener: StateListener) {
            listeners.remove(listener)
        }

        fun currentStatus(): StreamStatus {
            val streaming = isStreaming.get()
            val muted = isMuted.get()
            val level = if (streaming && !muted) audioLevelMilli.get() / 1000f else 0f
            val rtt = if (streaming) latencyMs.get() else -1
            val reachable = if (streaming) desktopReachable.get() else true
            return StreamStatus(
                isStreaming = streaming,
                isMuted = muted,
                audioLevel = level,
                latencyMs = rtt,
                desktopReachable = reachable,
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
