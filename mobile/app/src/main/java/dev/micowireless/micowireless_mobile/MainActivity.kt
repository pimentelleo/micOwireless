package dev.micowireless.micowireless_mobile

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), StreamForegroundService.StateListener {

    private lateinit var prefs: AppPrefs
    private val discoveryExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var mainScroll: NestedScrollView
    private lateinit var chipAppVersion: Chip
    private lateinit var chipGroupTheme: ChipGroup
    private lateinit var chipGroupLanguage: ChipGroup
    private lateinit var chipGroupTabs: ChipGroup
    private lateinit var containerHome: View
    private lateinit var containerAdvanced: View

    private lateinit var btnDiscover: MaterialButton
    private lateinit var btnScanQr: MaterialButton
    private lateinit var progressDiscover: ProgressBar
    private lateinit var layoutPairedPc: View
    private lateinit var tvPairedPcInfo: TextView
    private lateinit var btnUnpairPc: MaterialButton
    private lateinit var tilTargetIp: View
    private lateinit var etTargetIp: TextInputEditText
    private lateinit var etPort: TextInputEditText
    private lateinit var tvDiscoveredLabel: TextView
    private lateinit var chipGroupDesktops: ChipGroup

    private lateinit var swSecureMode: MaterialSwitch
    private lateinit var etPairCode: TextInputEditText
    private lateinit var btnRegenerateCode: MaterialButton
    private lateinit var tvSecurityHint: TextView

    private lateinit var tilMicInput: View
    private lateinit var dropdownMicInput: AutoCompleteTextView
    private lateinit var btnRefreshMics: MaterialButton
    private lateinit var btnToggleStream: MaterialButton
    private lateinit var btnToggleMute: MaterialButton
    private lateinit var tvMicLevelValue: TextView
    private lateinit var progressMicLevel: ProgressBar
    private lateinit var chipLiveState: Chip
    private lateinit var chipLatency: Chip
    private lateinit var chipPacketsSent: Chip
    private lateinit var chipStreamFormat: Chip
    private lateinit var chipUptime: Chip
    private lateinit var chipEncryption: Chip
    private lateinit var chipActiveMic: Chip
    private lateinit var chipActiveCodec: Chip
    private lateinit var tvPausedCall: TextView
    private lateinit var tvStatusMessage: TextView
    private lateinit var tvDesktopUnreachable: TextView
    private lateinit var tvSessionId: TextView
    private lateinit var tvErrorMessage: TextView
    private lateinit var btnBatteryOptimization: MaterialButton

    private lateinit var chipGroupCodec: ChipGroup
    private lateinit var tvOpusBitrateLabel: View
    private lateinit var chipGroupOpusBitrate: ChipGroup
    private lateinit var tvOpusHint: View
    private lateinit var chipGroupDuration: ChipGroup
    private lateinit var chipGroupChannels: ChipGroup
    private lateinit var swAutoGain: MaterialSwitch
    private lateinit var swEchoCancel: MaterialSwitch
    private lateinit var swNoiseSuppress: MaterialSwitch
    private lateinit var chipPacketsPerSec: Chip
    private lateinit var chipBitrate: Chip
    private lateinit var chipPayloadSize: Chip
    private lateinit var tvMtuWarning: TextView
    private lateinit var tvProtocolSummary: TextView

    private var currentStatus = StreamForegroundService.currentStatus()
    private var discovering = false
    private var autoProbing = false
    private var lastAutoProbeMs = 0L
    private var pendingStartConfig: StreamForegroundService.StreamConfig? = null
    private var hydrating = false
    private var micOptions: List<AudioInputManager.MicOption> = emptyList()
    private var audioManager: AudioManager? = null

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshMicrophoneList()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshMicrophoneList()
        }
    }

    private val uptimeRunnable = object : Runnable {
        override fun run() {
            if (currentStatus.isStreaming) {
                updateUptimeChip()
                mainHandler.postDelayed(this, 1_000L)
            }
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val config = pendingStartConfig
        pendingStartConfig = null
        if (!granted) {
            showError(getString(R.string.err_mic_permission))
            return@registerForActivityResult
        }
        if (config != null) {
            maybeRequestNotificationPermission()
            launchNativeStream(config)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        // Non-blocking: foreground service continues even if notification permission is denied.
    }

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        refreshMicrophoneList()
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents ?: return@registerForActivityResult
        val parsed = PairingQr.parse(contents)
        if (parsed == null) {
            showError(getString(R.string.qr_scan_invalid))
            return@registerForActivityResult
        }
        clearError()
        hydrating = true
        etTargetIp.setText(parsed.ip)
        etPort.setText(parsed.port.toString())
        swSecureMode.isChecked = parsed.secureMode
        if (parsed.pairCode.isNotEmpty()) {
            etPairCode.setText(parsed.pairCode)
            prefs.pairCode = parsed.pairCode
        }
        hydrating = false
        prefs.targetIp = parsed.ip
        prefs.port = parsed.port
        prefs.secureMode = parsed.secureMode
        if (parsed.hostId.isNotEmpty()) {
            prefs.pairedHostId = parsed.hostId
            prefs.pairedHostName = parsed.hostName
        } else {
            prefs.clearPairing()
        }
        updatePairedPcUi()
        updateSecurityHint()
        updateEncryptionChip(parsed.secureMode)
        tvStatusMessage.text = getString(R.string.qr_scan_success)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = AppPrefs(this)
        applyThemePreference(prefs.themeMode)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        bindViews()
        applyEdgeToEdgeInsets()
        bindVersionChip()
        hydrateFromPrefs()
        refreshMicrophoneList()
        setupListeners()
        applyStatus(StreamForegroundService.currentStatus())
        refreshBatteryOptimizationButton()
    }

    override fun onStart() {
        super.onStart()
        StreamForegroundService.addStateListener(this)
        audioManager?.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        refreshMicrophoneList()
        applyStatus(StreamForegroundService.currentStatus())
    }

    override fun onResume() {
        super.onResume()
        refreshBatteryOptimizationButton()
        updatePairedPcUi()
        maybeAutoLocatePairedDesktop()
    }

    override fun onStop() {
        audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
        StreamForegroundService.removeStateListener(this)
        mainHandler.removeCallbacks(uptimeRunnable)
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        discoveryExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onStreamStateChanged(status: StreamForegroundService.StreamStatus) {
        applyStatus(status)
    }

    private fun applyThemePreference(mode: String) {
        val desired = when (mode) {
            AppPrefs.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            AppPrefs.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != desired) {
            AppCompatDelegate.setDefaultNightMode(desired)
        }
    }

    private fun bindVersionChip() {
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull()
        chipAppVersion.text = if (!versionName.isNullOrBlank()) "v$versionName" else "v—"
    }

    private fun bindViews() {
        mainScroll = findViewById(R.id.mainScroll)
        chipAppVersion = findViewById(R.id.chipAppVersion)
        chipGroupTheme = findViewById(R.id.chipGroupTheme)
        chipGroupLanguage = findViewById(R.id.chipGroupLanguage)
        chipGroupTabs = findViewById(R.id.chipGroupTabs)
        containerHome = findViewById(R.id.containerHome)
        containerAdvanced = findViewById(R.id.containerAdvanced)

        btnDiscover = findViewById(R.id.btnDiscover)
        btnScanQr = findViewById(R.id.btnScanQr)
        progressDiscover = findViewById(R.id.progressDiscover)
        layoutPairedPc = findViewById(R.id.layoutPairedPc)
        tvPairedPcInfo = findViewById(R.id.tvPairedPcInfo)
        btnUnpairPc = findViewById(R.id.btnUnpairPc)
        tilTargetIp = findViewById(R.id.tilTargetIp)
        etTargetIp = findViewById(R.id.etTargetIp)
        etPort = findViewById(R.id.etPort)
        tvDiscoveredLabel = findViewById(R.id.tvDiscoveredLabel)
        chipGroupDesktops = findViewById(R.id.chipGroupDesktops)

        swSecureMode = findViewById(R.id.swSecureMode)
        etPairCode = findViewById(R.id.etPairCode)
        btnRegenerateCode = findViewById(R.id.btnRegenerateCode)
        tvSecurityHint = findViewById(R.id.tvSecurityHint)

        tilMicInput = findViewById(R.id.tilMicInput)
        dropdownMicInput = findViewById(R.id.dropdownMicInput)
        btnRefreshMics = findViewById(R.id.btnRefreshMics)
        btnToggleStream = findViewById(R.id.btnToggleStream)
        btnToggleMute = findViewById(R.id.btnToggleMute)
        tvMicLevelValue = findViewById(R.id.tvMicLevelValue)
        progressMicLevel = findViewById(R.id.progressMicLevel)
        chipLiveState = findViewById(R.id.chipLiveState)
        chipLatency = findViewById(R.id.chipLatency)
        chipPacketsSent = findViewById(R.id.chipPacketsSent)
        chipStreamFormat = findViewById(R.id.chipStreamFormat)
        chipUptime = findViewById(R.id.chipUptime)
        chipEncryption = findViewById(R.id.chipEncryption)
        chipActiveMic = findViewById(R.id.chipActiveMic)
        chipActiveCodec = findViewById(R.id.chipActiveCodec)
        tvPausedCall = findViewById(R.id.tvPausedCall)
        tvStatusMessage = findViewById(R.id.tvStatusMessage)
        tvDesktopUnreachable = findViewById(R.id.tvDesktopUnreachable)
        tvSessionId = findViewById(R.id.tvSessionId)
        tvErrorMessage = findViewById(R.id.tvErrorMessage)
        btnBatteryOptimization = findViewById(R.id.btnBatteryOptimization)

        chipGroupCodec = findViewById(R.id.chipGroupCodec)
        tvOpusBitrateLabel = findViewById(R.id.tvOpusBitrateLabel)
        chipGroupOpusBitrate = findViewById(R.id.chipGroupOpusBitrate)
        tvOpusHint = findViewById(R.id.tvOpusHint)
        chipGroupDuration = findViewById(R.id.chipGroupDuration)
        chipGroupChannels = findViewById(R.id.chipGroupChannels)
        swAutoGain = findViewById(R.id.swAutoGain)
        swEchoCancel = findViewById(R.id.swEchoCancel)
        swNoiseSuppress = findViewById(R.id.swNoiseSuppress)
        chipPacketsPerSec = findViewById(R.id.chipPacketsPerSec)
        chipBitrate = findViewById(R.id.chipBitrate)
        chipPayloadSize = findViewById(R.id.chipPayloadSize)
        tvMtuWarning = findViewById(R.id.tvMtuWarning)
        tvProtocolSummary = findViewById(R.id.tvProtocolSummary)
    }

    private fun applyEdgeToEdgeInsets() {
        val origLeft = mainScroll.paddingLeft
        val origTop = mainScroll.paddingTop
        val origRight = mainScroll.paddingRight
        val origBottom = mainScroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(mainScroll) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(
                origLeft + bars.left,
                origTop + bars.top,
                origRight + bars.right,
                origBottom + bars.bottom,
            )
            insets
        }
    }

    private fun hydrateFromPrefs() {
        hydrating = true
        val themeChipId = when (prefs.themeMode) {
            AppPrefs.THEME_LIGHT -> R.id.chipThemeLight
            AppPrefs.THEME_DARK -> R.id.chipThemeDark
            else -> R.id.chipThemeAuto
        }
        chipGroupTheme.check(themeChipId)
        syncLanguageChips()
        chipGroupCodec.check(
            if (prefs.codec == AppPrefs.CODEC_PCM16) R.id.chipCodecPcm16 else R.id.chipCodecOpus,
        )
        selectOpusBitrateChip(prefs.opusBitrateKbps)
        etTargetIp.setText(prefs.targetIp)
        etPort.setText(prefs.port.toString())
        swSecureMode.isChecked = prefs.secureMode
        etPairCode.setText(prefs.pairCode)
        selectDurationChip(prefs.packetDurationMs)
        chipGroupChannels.check(if (prefs.channels == 2) R.id.chipStereo else R.id.chipMono)
        swAutoGain.isChecked = prefs.autoGain
        swEchoCancel.isChecked = prefs.echoCancel
        swNoiseSuppress.isChecked = prefs.noiseSuppress
        hydrating = false
        updatePairedPcUi()
        updateCodecUi()
        updateSecurityHint()
        updateTuningPreview()
    }

    private fun syncLanguageChips() {
        val tags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        val targetId = when {
            tags.startsWith("pt", ignoreCase = true) -> R.id.chipLangPtBr
            tags.startsWith("en", ignoreCase = true) -> R.id.chipLangEn
            else -> R.id.chipLangAuto
        }
        if (chipGroupLanguage.checkedChipId != targetId) {
            chipGroupLanguage.check(targetId)
        }
    }

    private fun setupListeners() {
        chipGroupTabs.setOnCheckedStateChangeListener { _, _ ->
            val showAdvanced = chipGroupTabs.checkedChipId == R.id.chipTabAdvanced
            containerHome.visibility = if (showAdvanced) View.GONE else View.VISIBLE
            containerAdvanced.visibility = if (showAdvanced) View.VISIBLE else View.GONE
        }

        chipGroupTheme.setOnCheckedStateChangeListener { _, _ ->
            if (hydrating) return@setOnCheckedStateChangeListener
            val newMode = when (chipGroupTheme.checkedChipId) {
                R.id.chipThemeLight -> AppPrefs.THEME_LIGHT
                R.id.chipThemeDark -> AppPrefs.THEME_DARK
                else -> AppPrefs.THEME_AUTO
            }
            if (prefs.themeMode != newMode) {
                prefs.themeMode = newMode
                applyThemePreference(newMode)
            }
        }

        chipGroupLanguage.setOnCheckedStateChangeListener { _, _ ->
            if (hydrating) return@setOnCheckedStateChangeListener
            val newTags = when (chipGroupLanguage.checkedChipId) {
                R.id.chipLangPtBr -> "pt-BR"
                R.id.chipLangEn -> "en"
                else -> ""
            }
            val currentTags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
            if (!currentTags.equals(newTags, ignoreCase = true)) {
                val locales = if (newTags.isEmpty()) {
                    LocaleListCompat.getEmptyLocaleList()
                } else {
                    LocaleListCompat.forLanguageTags(newTags)
                }
                AppCompatDelegate.setApplicationLocales(locales)
            }
        }

        btnDiscover.setOnClickListener { discoverDesktops() }
        btnUnpairPc.setOnClickListener {
            prefs.clearPairing()
            updatePairedPcUi()
        }
        chipGroupCodec.setOnCheckedStateChangeListener { _, _ ->
            if (hydrating) return@setOnCheckedStateChangeListener
            prefs.codec = selectedCodec()
            updateCodecUi()
            updateTuningPreview()
        }
        chipGroupOpusBitrate.setOnCheckedStateChangeListener { _, _ ->
            if (hydrating) return@setOnCheckedStateChangeListener
            prefs.opusBitrateKbps = selectedOpusBitrateKbps()
            updateTuningPreview()
        }
        btnScanQr.setOnClickListener {
            val options = ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setPrompt(getString(R.string.qr_scan_prompt))
                setBeepEnabled(false)
                setOrientationLocked(true)
                setCaptureActivity(QrScanActivity::class.java)
            }
            qrScanLauncher.launch(options)
        }

        btnRefreshMics.setOnClickListener {
            maybeRequestBluetoothPermission()
            refreshMicrophoneList()
        }
        dropdownMicInput.setOnItemClickListener { _, _, position, _ ->
            val selected = micOptions.getOrNull(position) ?: return@setOnItemClickListener
            prefs.inputDeviceId = selected.id
            if (selected.isBluetooth) {
                maybeRequestBluetoothPermission()
            }
        }

        etTargetIp.addTextChangedListener(SimpleTextWatcher { value ->
            if (!hydrating) prefs.targetIp = value
        })
        etPort.addTextChangedListener(SimpleTextWatcher { value ->
            if (!hydrating) {
                value.trim().toIntOrNull()?.let { prefs.port = it }
            }
        })
        etPairCode.addTextChangedListener(SimpleTextWatcher { value ->
            if (!hydrating) prefs.pairCode = value
        })

        swSecureMode.setOnCheckedChangeListener { _, checked ->
            if (hydrating) return@setOnCheckedChangeListener
            prefs.secureMode = checked
            updateSecurityHint()
            updateEncryptionChip(checked)
        }

        btnRegenerateCode.setOnClickListener {
            val code = Mow2Protocol.generatePairCode()
            prefs.pairCode = code
            etPairCode.setText(code)
        }

        btnToggleStream.setOnClickListener {
            if (currentStatus.isStreaming) {
                StreamForegroundService.stopStream(this)
                tvStatusMessage.text = getString(R.string.status_stopping)
            } else {
                startStreaming()
            }
        }

        btnToggleMute.setOnClickListener {
            StreamForegroundService.toggleMute(this)
        }

        btnBatteryOptimization.setOnClickListener {
            openBatteryOptimizationSettings()
        }

        chipGroupDuration.setOnCheckedStateChangeListener { _, _ ->
            if (hydrating) return@setOnCheckedStateChangeListener
            prefs.packetDurationMs = selectedDurationMs()
            updateTuningPreview()
        }

        chipGroupChannels.setOnCheckedStateChangeListener { _, _ ->
            if (hydrating) return@setOnCheckedStateChangeListener
            prefs.channels = selectedChannels()
            updateTuningPreview()
        }

        swAutoGain.setOnCheckedChangeListener { _, checked ->
            if (!hydrating) prefs.autoGain = checked
        }
        swEchoCancel.setOnCheckedChangeListener { _, checked ->
            if (!hydrating) prefs.echoCancel = checked
        }
        swNoiseSuppress.setOnCheckedChangeListener { _, checked ->
            if (!hydrating) prefs.noiseSuppress = checked
        }
    }

    private fun readConfigFromUi(): StreamForegroundService.StreamConfig {
        val port = etPort.text?.toString()?.trim()?.toIntOrNull() ?: 0
        return StreamForegroundService.StreamConfig(
            targetIp = etTargetIp.text?.toString()?.trim().orEmpty(),
            port = port,
            secureMode = swSecureMode.isChecked,
            pairCode = etPairCode.text?.toString()?.trim().orEmpty(),
            packetDurationMs = selectedDurationMs(),
            channels = selectedChannels(),
            autoGain = swAutoGain.isChecked,
            echoCancel = swEchoCancel.isChecked,
            noiseSuppress = swNoiseSuppress.isChecked,
            inputDeviceId = prefs.inputDeviceId,
            codec = selectedCodec(),
            opusBitrateKbps = selectedOpusBitrateKbps(),
            pairedHostId = prefs.pairedHostId,
            pairedHostName = prefs.pairedHostName,
        )
    }

    private fun startStreaming() {
        val config = readConfigFromUi()
        val errorCode = config.validateErrorCode()
        if (errorCode != null) {
            showError(localizedValidationError(errorCode))
            return
        }

        clearError()
        prefs.targetIp = config.targetIp
        prefs.port = config.port
        prefs.secureMode = config.secureMode
        prefs.pairCode = config.pairCode
        prefs.packetDurationMs = config.packetDurationMs
        prefs.channels = config.channels
        prefs.autoGain = config.autoGain
        prefs.echoCancel = config.echoCancel
        prefs.noiseSuppress = config.noiseSuppress
        prefs.codec = config.codec
        prefs.opusBitrateKbps = config.opusBitrateKbps

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartConfig = config
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        maybeRequestNotificationPermission()
        launchNativeStream(config)
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun maybeRequestBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    private fun refreshMicrophoneList() {
        val options = AudioInputManager.listMicrophones(
            context = this,
            defaultLabel = getString(R.string.label_default_mic),
        )
        micOptions = options
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_dropdown_item_1line,
            options,
        )
        dropdownMicInput.setAdapter(adapter)

        val savedId = prefs.inputDeviceId
        val selected = options.firstOrNull { it.id == savedId } ?: options.first()
        if (selected.id != savedId && savedId != AudioInputManager.AUTO_DEVICE_ID) {
            prefs.inputDeviceId = selected.id
        }
        dropdownMicInput.setText(selected.label, false)
    }

    private fun friendlyDeviceName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isEmpty() -> manufacturer.ifEmpty { getString(R.string.generic_android_phone) }
            manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "${manufacturer.replaceFirstChar { it.uppercaseChar() }} $model"
        }
    }

    private fun launchNativeStream(config: StreamForegroundService.StreamConfig) {
        try {
            StreamForegroundService.startStream(this, config)
        } catch (error: Exception) {
            val message = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is ForegroundServiceStartNotAllowedException
            ) {
                getString(R.string.err_fgs_blocked)
            } else {
                getString(R.string.err_start_failed_fmt, error.message ?: getString(R.string.err_unknown))
            }
            showError(message)
        }
    }

    private fun discoverDesktops() {
        if (discovering) return
        val port = etPort.text?.toString()?.trim()?.toIntOrNull()
        if (port == null || port !in 1..65534) {
            showError(getString(R.string.err_invalid_port_range))
            return
        }

        clearError()
        discovering = true
        btnDiscover.isEnabled = false
        btnScanQr.isEnabled = false
        progressDiscover.visibility = View.VISIBLE
        tvDiscoveredLabel.visibility = View.GONE
        chipGroupDesktops.removeAllViews()
        tvStatusMessage.text = getString(R.string.status_scanning)

        val lastKnownIp = etTargetIp.text?.toString()?.trim()
        discoveryExecutor.execute {
            val result = runCatching {
                DesktopDiscovery.discoverOnLan(
                    audioPort = port,
                    deviceName = friendlyDeviceName(),
                    lastKnownIp = lastKnownIp,
                )
            }
            mainHandler.post {
                discovering = false
                btnDiscover.isEnabled = !currentStatus.isStreaming
                btnScanQr.isEnabled = !currentStatus.isStreaming
                progressDiscover.visibility = View.GONE
                result.onSuccess { desktops ->
                    renderDiscoveredDesktops(desktops)
                    tvStatusMessage.text = if (desktops.isEmpty()) {
                        getString(R.string.status_no_desktop)
                    } else {
                        getString(R.string.status_found_desktops_fmt, desktops.size)
                    }
                }.onFailure { err ->
                    showError(getString(R.string.err_discovery_failed_fmt, err.message ?: err.toString()))
                }
            }
        }
    }

    private fun renderDiscoveredDesktops(desktops: List<DesktopDiscovery.DiscoveredDesktop>) {
        chipGroupDesktops.removeAllViews()
        if (desktops.isEmpty()) {
            tvDiscoveredLabel.visibility = View.GONE
            return
        }
        tvDiscoveredLabel.visibility = View.VISIBLE
        for (desktop in desktops) {
            val chip = Chip(this).apply {
                text = "${desktop.name} (${desktop.ip}:${desktop.port})"
                isClickable = true
                setChipIconResource(R.drawable.ic_stat_mic)
                chipIconTint = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.brand_primary))
                setOnClickListener {
                    hydrating = true
                    etTargetIp.setText(desktop.ip)
                    etPort.setText(desktop.port.toString())
                    swSecureMode.isChecked = desktop.secureRequired
                    hydrating = false
                    prefs.targetIp = desktop.ip
                    prefs.port = desktop.port
                    prefs.secureMode = desktop.secureRequired
                    if (desktop.hostId.isNotEmpty()) {
                        prefs.pairedHostId = desktop.hostId
                        prefs.pairedHostName = desktop.name
                    }
                    updatePairedPcUi()
                    updateSecurityHint()
                    updateEncryptionChip(desktop.secureRequired)
                }
            }
            chipGroupDesktops.addView(chip)
        }
    }

    private fun applyStatus(status: StreamForegroundService.StreamStatus) {
        currentStatus = status
        val streaming = status.isStreaming
        val muted = status.isMuted
        val cfg = status.config

        if (streaming && cfg != null) {
            hydrating = true
            etTargetIp.setText(cfg.targetIp)
            etPort.setText(cfg.port.toString())
            swSecureMode.isChecked = cfg.secureMode
            selectDurationChip(cfg.packetDurationMs)
            chipGroupChannels.check(if (cfg.channels == 2) R.id.chipStereo else R.id.chipMono)
            swAutoGain.isChecked = cfg.autoGain
            swEchoCancel.isChecked = cfg.echoCancel
            swNoiseSuppress.isChecked = cfg.noiseSuppress
            hydrating = false
        }

        val editable = !streaming
        btnDiscover.isEnabled = editable && !discovering
        btnScanQr.isEnabled = editable && !discovering
        btnUnpairPc.isEnabled = editable
        setChipGroupEnabled(chipGroupCodec, editable)
        setChipGroupEnabled(chipGroupOpusBitrate, editable)
        tilMicInput.isEnabled = editable
        dropdownMicInput.isEnabled = editable
        btnRefreshMics.isEnabled = editable
        etTargetIp.isEnabled = editable
        etPort.isEnabled = editable
        swSecureMode.isEnabled = editable
        etPairCode.isEnabled = editable
        btnRegenerateCode.isEnabled = editable
        setChipGroupEnabled(chipGroupDuration, editable)
        setChipGroupEnabled(chipGroupChannels, editable)
        swAutoGain.isEnabled = editable
        swEchoCancel.isEnabled = editable
        swNoiseSuppress.isEnabled = editable

        btnToggleMute.isEnabled = streaming
        if (streaming && muted) {
            btnToggleMute.text = getString(R.string.action_unmute)
            btnToggleMute.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stop_bg))
            btnToggleMute.setTextColor(ContextCompat.getColor(this, R.color.stop_fg))
        } else {
            btnToggleMute.text = getString(R.string.action_mute)
            btnToggleMute.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.chip_neutral_bg))
            btnToggleMute.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }

        val levelMilli = if (streaming && !muted) {
            (status.audioLevel * 1000f).roundToInt().coerceIn(0, 1000)
        } else {
            0
        }
        progressMicLevel.progress = levelMilli
        progressMicLevel.alpha = if (muted) 0.45f else 1f
        tvMicLevelValue.text = if (streaming && muted) {
            getString(R.string.chip_muted)
        } else {
            "${levelMilli / 10}%"
        }

        if (streaming && status.latencyMs >= 0) {
            chipLatency.visibility = View.VISIBLE
            chipLatency.text = getString(R.string.chip_latency_fmt, status.latencyMs)
        } else {
            chipLatency.visibility = View.GONE
        }

        tvDesktopUnreachable.visibility =
            if (streaming && !status.desktopReachable) View.VISIBLE else View.GONE
        tvPausedCall.visibility =
            if (streaming && status.pausedByCall) View.VISIBLE else View.GONE

        if (streaming) {
            chipActiveCodec.visibility = View.VISIBLE
            chipActiveCodec.text = getString(
                if (status.activeCodec == AppPrefs.CODEC_OPUS) R.string.codec_opus else R.string.codec_pcm16,
            )

            btnToggleStream.text = getString(R.string.action_stop_streaming)
            btnToggleStream.setIconResource(android.R.drawable.ic_media_pause)
            btnToggleStream.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stop_bg))
            btnToggleStream.setTextColor(ContextCompat.getColor(this, R.color.stop_fg))
            btnToggleStream.iconTint =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stop_fg))

            if (muted) {
                chipLiveState.text = getString(R.string.chip_muted)
                chipLiveState.chipBackgroundColor =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.chip_warn_bg))
                chipLiveState.setTextColor(ContextCompat.getColor(this, R.color.chip_warn_fg))
            } else {
                chipLiveState.text = getString(R.string.chip_live)
                chipLiveState.chipBackgroundColor =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.live_chip_bg))
                chipLiveState.setTextColor(ContextCompat.getColor(this, R.color.live_chip_fg))
            }

            val channelLabel = getString(
                if ((cfg?.channels ?: selectedChannels()) == 1) R.string.label_mono else R.string.label_stereo,
            )
            val ms = cfg?.packetDurationMs ?: selectedDurationMs()
            val ip = status.activeTargetIp.ifBlank { cfg?.targetIp ?: etTargetIp.text?.toString().orEmpty() }
            val port = cfg?.port ?: prefs.port
            tvStatusMessage.text = if (muted) {
                getString(R.string.status_streaming_muted_fmt, ip, port, ms, channelLabel)
            } else {
                getString(R.string.status_streaming_fmt, ip, port, ms, channelLabel)
            }

            tvSessionId.visibility = if (status.sessionId != 0L) View.VISIBLE else View.GONE
            tvSessionId.text = getString(R.string.session_id_fmt, status.sessionId)

            if (!status.activeInputName.isNullOrBlank()) {
                chipActiveMic.visibility = View.VISIBLE
                chipActiveMic.text = getString(R.string.chip_active_mic_fmt, status.activeInputName)
            } else {
                chipActiveMic.visibility = View.GONE
            }

            mainHandler.removeCallbacks(uptimeRunnable)
            mainHandler.post(uptimeRunnable)
        } else {
            btnToggleStream.text = getString(R.string.action_start_streaming)
            btnToggleStream.setIconResource(R.drawable.ic_stat_mic)
            btnToggleStream.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.brand_primary))
            btnToggleStream.setTextColor(Color.WHITE)
            btnToggleStream.iconTint = ColorStateList.valueOf(Color.WHITE)

            chipLiveState.text = getString(R.string.chip_idle)
            chipLiveState.chipBackgroundColor =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.chip_neutral_bg))
            chipLiveState.setTextColor(ContextCompat.getColor(this, R.color.brand_primary))

            if (!discovering) {
                tvStatusMessage.text = getString(R.string.status_ready)
            }
            tvSessionId.visibility = View.GONE
            chipActiveMic.visibility = View.GONE
            chipActiveCodec.visibility = View.GONE
            mainHandler.removeCallbacks(uptimeRunnable)
            chipUptime.text = getString(R.string.chip_uptime_fmt, 0L)
        }

        chipPacketsSent.text = getString(R.string.chip_packets_fmt, status.packetsSent)
        updateEncryptionChip(swSecureMode.isChecked)
        updateSecurityHint()
        updateTuningPreview()

        if (!status.lastError.isNullOrBlank()) {
            showError(status.lastError)
        } else if (streaming) {
            clearError()
        }
    }

    private fun updateUptimeChip() {
        val started = currentStatus.startedAtMs
        val seconds = if (started > 0L) {
            ((System.currentTimeMillis() - started) / 1_000L).coerceAtLeast(0L)
        } else {
            0L
        }
        chipUptime.text = getString(R.string.chip_uptime_fmt, seconds)
    }

    private fun updateEncryptionChip(secure: Boolean) {
        chipEncryption.text = getString(
            if (secure) R.string.chip_encrypted else R.string.chip_unencrypted,
        )
        val bgRes = if (secure) R.color.chip_secure_bg else R.color.chip_warn_bg
        val fgRes = if (secure) R.color.chip_secure_fg else R.color.chip_warn_fg
        chipEncryption.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, bgRes))
        chipEncryption.setTextColor(ContextCompat.getColor(this, fgRes))
    }

    private fun updateSecurityHint() {
        tvSecurityHint.text = getString(
            if (swSecureMode.isChecked) R.string.hint_secure_on else R.string.hint_secure_off,
        )
    }

    private fun updateTuningPreview() {
        val ms = selectedDurationMs()
        val channels = selectedChannels()
        val codec = selectedCodec()
        val bitrate = selectedOpusBitrateKbps()
        val config = StreamForegroundService.StreamConfig(
            targetIp = "127.0.0.1",
            port = AppPrefs.DEFAULT_PORT,
            secureMode = swSecureMode.isChecked,
            pairCode = "ABCDEF12",
            packetDurationMs = ms,
            channels = channels,
            autoGain = swAutoGain.isChecked,
            echoCancel = swEchoCancel.isChecked,
            noiseSuppress = swNoiseSuppress.isChecked,
            codec = codec,
            opusBitrateKbps = bitrate,
        )
        val channelLabel = getString(
            if (channels == 1) R.string.label_mono else R.string.label_stereo,
        )
        val codecLabel = getString(
            if (codec == AppPrefs.CODEC_OPUS) R.string.codec_opus else R.string.codec_pcm16,
        )
        chipStreamFormat.text = getString(R.string.chip_stream_format_fmt, ms, "$channelLabel • $codecLabel")
        chipPacketsPerSec.text = getString(R.string.chip_packets_per_sec_fmt, config.packetsPerSecond)
        chipBitrate.text = getString(R.string.chip_bitrate_fmt, config.estimatedBitrateKbps)
        chipPayloadSize.text = getString(
            R.string.chip_payload_size_fmt,
            if (codec == AppPrefs.CODEC_OPUS) config.estimatedUdpBytes else config.packetBytes,
        )

        if (config.estimatedUdpBytes > StreamForegroundService.StreamConfig.MTU_SAFE_BYTES) {
            tvMtuWarning.visibility = View.VISIBLE
            tvMtuWarning.text = getString(R.string.mtu_warning_fmt, config.estimatedUdpBytes)
        } else {
            tvMtuWarning.visibility = View.GONE
        }

        tvProtocolSummary.text = getString(
            R.string.protocol_summary_fmt,
            DesktopDiscovery.PROTOCOL_NAME,
            StreamForegroundService.StreamConfig.SAMPLE_RATE,
            "$channelLabel • $codecLabel",
        )
    }

    private fun updatePairedPcUi(foundIp: String? = null) {
        val hostId = prefs.pairedHostId
        if (hostId.isBlank()) {
            layoutPairedPc.visibility = View.GONE
            return
        }
        val name = prefs.pairedHostName.ifBlank { "micOwireless Desktop" }
        val ip = foundIp ?: prefs.targetIp
        layoutPairedPc.visibility = View.VISIBLE
        tvPairedPcInfo.text = if (foundIp != null) {
            getString(R.string.paired_pc_found_fmt, name, ip)
        } else {
            getString(R.string.paired_pc_fmt, name, ip)
        }
    }

    private fun maybeAutoLocatePairedDesktop() {
        if (currentStatus.isStreaming || discovering || autoProbing) return
        val hostId = prefs.pairedHostId
        if (hostId.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        if (lastAutoProbeMs != 0L && now - lastAutoProbeMs < 4_000L) return
        lastAutoProbeMs = now

        val port = prefs.port
        val pairCode = prefs.pairCode
        val secure = prefs.secureMode
        val lastIp = prefs.targetIp
        val deviceName = friendlyDeviceName()
        autoProbing = true
        discoveryExecutor.execute {
            val found = runCatching {
                DesktopDiscovery.findPairedDesktop(
                    audioPort = port,
                    pairedHostId = hostId,
                    pairCode = pairCode,
                    secureMode = secure,
                    lastKnownIp = lastIp,
                    deviceName = deviceName,
                    timeoutMs = 900,
                )
            }.getOrNull()
            mainHandler.post {
                autoProbing = false
                if (found != null && !currentStatus.isStreaming && prefs.pairedHostId == hostId) {
                    prefs.targetIp = found.ip
                    prefs.port = found.port
                    hydrating = true
                    etTargetIp.setText(found.ip)
                    etPort.setText(found.port.toString())
                    hydrating = false
                    updatePairedPcUi(found.ip)
                }
            }
        }
    }

    private fun updateCodecUi() {
        val isOpus = selectedCodec() == AppPrefs.CODEC_OPUS
        val vis = if (isOpus) View.VISIBLE else View.GONE
        tvOpusBitrateLabel.visibility = vis
        chipGroupOpusBitrate.visibility = vis
        tvOpusHint.visibility = vis
    }

    private fun localizedValidationError(code: String): String = when (code) {
        StreamForegroundService.StreamConfig.ERR_IP -> getString(R.string.err_val_ip)
        StreamForegroundService.StreamConfig.ERR_PORT -> getString(R.string.err_val_port)
        StreamForegroundService.StreamConfig.ERR_PAIR_CODE -> getString(R.string.err_val_pair_code)
        StreamForegroundService.StreamConfig.ERR_DURATION -> getString(R.string.err_val_duration)
        StreamForegroundService.StreamConfig.ERR_CHANNELS -> getString(R.string.err_val_channels)
        else -> getString(R.string.err_invalid_config)
    }

    private fun selectedCodec(): String =
        if (chipGroupCodec.checkedChipId == R.id.chipCodecPcm16) AppPrefs.CODEC_PCM16 else AppPrefs.CODEC_OPUS

    private fun selectedOpusBitrateKbps(): Int = when (chipGroupOpusBitrate.checkedChipId) {
        R.id.chipBr32 -> 32
        R.id.chipBr96 -> 96
        R.id.chipBr128 -> 128
        else -> 64
    }

    private fun selectOpusBitrateChip(kbps: Int) {
        val id = when (kbps) {
            32 -> R.id.chipBr32
            96 -> R.id.chipBr96
            128 -> R.id.chipBr128
            else -> R.id.chipBr64
        }
        chipGroupOpusBitrate.check(id)
    }

    private fun refreshBatteryOptimizationButton() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
        btnBatteryOptimization.visibility = if (ignoring) View.GONE else View.VISIBLE
    }

    private fun openBatteryOptimizationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            runCatching { startActivity(fallback) }
        }
    }

    private fun selectedDurationMs(): Int = when (chipGroupDuration.checkedChipId) {
        R.id.chipDur10 -> 10
        R.id.chipDur20 -> 20
        R.id.chipDur30 -> 30
        R.id.chipDur40 -> 40
        R.id.chipDur60 -> 60
        else -> 20
    }

    private fun selectDurationChip(ms: Int) {
        val id = when (ms) {
            10 -> R.id.chipDur10
            30 -> R.id.chipDur30
            40 -> R.id.chipDur40
            60 -> R.id.chipDur60
            else -> R.id.chipDur20
        }
        chipGroupDuration.check(id)
    }

    private fun selectedChannels(): Int =
        if (chipGroupChannels.checkedChipId == R.id.chipStereo) 2 else 1

    private fun setChipGroupEnabled(group: ChipGroup, enabled: Boolean) {
        for (i in 0 until group.childCount) {
            group.getChildAt(i).isEnabled = enabled
        }
    }

    private fun showError(message: String) {
        tvErrorMessage.text = message
        tvErrorMessage.visibility = View.VISIBLE
    }

    private fun clearError() {
        tvErrorMessage.text = ""
        tvErrorMessage.visibility = View.GONE
    }

    private class SimpleTextWatcher(private val onChanged: (String) -> Unit) : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            onChanged(s?.toString().orEmpty())
        }
    }
}
