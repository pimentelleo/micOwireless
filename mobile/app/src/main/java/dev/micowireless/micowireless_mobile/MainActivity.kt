package dev.micowireless.micowireless_mobile

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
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
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: View
    private lateinit var homeHeader: View
    private lateinit var settingsHeader: View
    private lateinit var btnOpenSettings: ImageButton
    private lateinit var btnBackHome: ImageButton
    private lateinit var studioFooter: View
    private lateinit var tvFooterMic: TextView
    private lateinit var tvFooterCodec: TextView
    private lateinit var mainScroll: NestedScrollView
    private lateinit var chipAppVersion: Chip
    private lateinit var chipGroupTheme: ChipGroup
    private lateinit var chipGroupLanguage: ChipGroup
    private lateinit var containerHome: View
    private lateinit var containerAdvanced: View

    private lateinit var btnScanQr: MaterialButton
    private lateinit var progressDiscover: ProgressBar
    private lateinit var tvManualModeBanner: TextView
    private lateinit var tvNoPairedComputers: TextView
    private lateinit var containerPairedComputers: LinearLayout

    private lateinit var swManualMode: MaterialSwitch
    private lateinit var layoutManualFields: View
    private lateinit var tilTargetIp: View
    private lateinit var etTargetIp: TextInputEditText
    private lateinit var etPort: TextInputEditText
    private lateinit var swSecureMode: MaterialSwitch
    private lateinit var etPairCode: TextInputEditText
    private lateinit var btnRegenerateCode: MaterialButton
    private lateinit var tvSecurityHint: TextView

    private lateinit var tilMicInput: View
    private lateinit var dropdownMicInput: AutoCompleteTextView
    private lateinit var btnRefreshMics: MaterialButton
    private lateinit var btnToggleStream: MaterialButton
    private lateinit var btnToggleMute: MaterialButton
    private lateinit var tvHeroTarget: TextView
    private lateinit var ledVuMeter: LedVuMeterView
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
    private var autoProbing = false
    private var lastAutoProbeMs = 0L
    private var onlineDesktops: Map<String, DesktopDiscovery.DiscoveredDesktop> = emptyMap()
    private var selectedHostId: String = ""
    private var pendingStartConfig: StreamForegroundService.StreamConfig? = null
    private var pendingAutoStartExplicitId: String? = null
    private var hydrating = false
    private var micOptions: List<AudioInputManager.MicOption> = emptyList()
    private var audioManager: AudioManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var showingSettings = false

    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            showSettings(false)
        }
    }

    private val probeRunnable = object : Runnable {
        override fun run() {
            if (!currentStatus.isStreaming && !prefs.manualModeEnabled && prefs.pairedComputers.isNotEmpty()) {
                probePairedComputers(force = false)
                mainHandler.postDelayed(this, 4_500L)
            }
        }
    }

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
        val autoExplicitId = pendingAutoStartExplicitId
        pendingStartConfig = null
        pendingAutoStartExplicitId = null
        if (!granted) {
            showError(getString(R.string.err_mic_permission))
            return@registerForActivityResult
        }
        if (config != null) {
            maybeRequestNotificationPermission()
            launchNativeStream(config)
        } else if (autoExplicitId != null) {
            maybeRequestNotificationPermission()
            launchAutoPairedStream(autoExplicitId)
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
        if (parsed.hostId.isNotEmpty()) {
            val computer = PairedComputer(
                hostId = parsed.hostId,
                name = parsed.hostName.ifBlank { "micOwireless Desktop" },
                lastKnownIp = parsed.ip,
                port = parsed.port,
                pairCode = parsed.pairCode,
                secureMode = parsed.secureMode,
            )
            prefs.upsertPairedComputer(computer)
            prefs.manualModeEnabled = false
            hydrating = true
            swManualMode.isChecked = false
            hydrating = false
            updateManualModeUi()
            selectedHostId = computer.hostId
            renderPairedComputers()
            probePairedComputers(force = true)
            tvStatusMessage.text = getString(R.string.qr_scan_success)
        } else {
            // Backward compatibility for legacy QR codes without hostId.
            hydrating = true
            etTargetIp.setText(parsed.ip)
            etPort.setText(parsed.port.toString())
            swSecureMode.isChecked = parsed.secureMode
            if (parsed.pairCode.isNotEmpty()) {
                etPairCode.setText(parsed.pairCode)
                prefs.pairCode = parsed.pairCode
            }
            swManualMode.isChecked = true
            hydrating = false
            prefs.targetIp = parsed.ip
            prefs.port = parsed.port
            prefs.secureMode = parsed.secureMode
            prefs.manualModeEnabled = true
            updateManualModeUi()
            updateSecurityHint()
            updateEncryptionChip(parsed.secureMode)
            tvStatusMessage.text = getString(R.string.qr_scan_success)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = AppPrefs(this)
        applyThemePreference(prefs.themeMode)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        bindViews()
        applyEdgeToEdgeInsets()
        bindVersionChip()
        onBackPressedDispatcher.addCallback(this, backPressedCallback)
        hydrateFromPrefs()
        refreshMicrophoneList()
        setupListeners()
        applyStatus(StreamForegroundService.currentStatus())
        refreshBatteryOptimizationButton()
        handleTileLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTileLaunchIntent(intent)
    }

    private fun handleTileLaunchIntent(intent: Intent?) {
        if (intent?.action != ACTION_START_FROM_TILE) return
        intent.action = null
        showSettings(false)
        if (!StreamForegroundService.currentStatus().isStreaming) {
            mainHandler.post { startStreaming() }
        }
    }

    override fun onStart() {
        super.onStart()
        StreamForegroundService.addStateListener(this)
        audioManager?.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        registerUiNetworkCallback()
        refreshMicrophoneList()
        applyStatus(StreamForegroundService.currentStatus())
    }

    override fun onResume() {
        super.onResume()
        refreshBatteryOptimizationButton()
        updateManualModeUi()
        renderPairedComputers()
        if (!currentStatus.isStreaming && !prefs.manualModeEnabled && prefs.pairedComputers.isNotEmpty()) {
            probePairedComputers(force = true)
            mainHandler.removeCallbacks(probeRunnable)
            mainHandler.postDelayed(probeRunnable, 4_500L)
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(probeRunnable)
        super.onPause()
    }

    override fun onStop() {
        unregisterUiNetworkCallback()
        audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
        StreamForegroundService.removeStateListener(this)
        mainHandler.removeCallbacks(uptimeRunnable)
        mainHandler.removeCallbacks(probeRunnable)
        super.onStop()
    }

    private fun registerUiNetworkCallback() {
        unregisterUiNetworkCallback()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                mainHandler.post {
                    if (!currentStatus.isStreaming && !prefs.manualModeEnabled && prefs.pairedComputers.isNotEmpty()) {
                        probePairedComputers(force = true)
                    }
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb) }
    }

    private fun unregisterUiNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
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
        rootLayout = findViewById(R.id.rootLayout)
        topBar = findViewById(R.id.topBar)
        homeHeader = findViewById(R.id.homeHeader)
        settingsHeader = findViewById(R.id.settingsHeader)
        btnOpenSettings = findViewById(R.id.btnOpenSettings)
        btnBackHome = findViewById(R.id.btnBackHome)
        studioFooter = findViewById(R.id.studioFooter)
        tvFooterMic = findViewById(R.id.tvFooterMic)
        tvFooterCodec = findViewById(R.id.tvFooterCodec)
        mainScroll = findViewById(R.id.mainScroll)
        chipAppVersion = findViewById(R.id.chipAppVersion)
        chipGroupTheme = findViewById(R.id.chipGroupTheme)
        chipGroupLanguage = findViewById(R.id.chipGroupLanguage)
        containerHome = findViewById(R.id.containerHome)
        containerAdvanced = findViewById(R.id.containerAdvanced)

        btnScanQr = findViewById(R.id.btnScanQr)
        progressDiscover = findViewById(R.id.progressDiscover)
        tvManualModeBanner = findViewById(R.id.tvManualModeBanner)
        tvNoPairedComputers = findViewById(R.id.tvNoPairedComputers)
        containerPairedComputers = findViewById(R.id.containerPairedComputers)

        swManualMode = findViewById(R.id.swManualMode)
        layoutManualFields = findViewById(R.id.layoutManualFields)
        tilTargetIp = findViewById(R.id.tilTargetIp)
        etTargetIp = findViewById(R.id.etTargetIp)
        etPort = findViewById(R.id.etPort)
        swSecureMode = findViewById(R.id.swSecureMode)
        etPairCode = findViewById(R.id.etPairCode)
        btnRegenerateCode = findViewById(R.id.btnRegenerateCode)
        tvSecurityHint = findViewById(R.id.tvSecurityHint)

        tilMicInput = findViewById(R.id.tilMicInput)
        dropdownMicInput = findViewById(R.id.dropdownMicInput)
        btnRefreshMics = findViewById(R.id.btnRefreshMics)
        btnToggleStream = findViewById(R.id.btnToggleStream)
        btnToggleMute = findViewById(R.id.btnToggleMute)
        tvHeroTarget = findViewById(R.id.tvHeroTarget)
        ledVuMeter = findViewById(R.id.ledVuMeter)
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
        val topOrigTop = topBar.paddingTop
        val footerOrigBottom = studioFooter.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            rootLayout.setPadding(bars.left, 0, bars.right, 0)
            topBar.setPadding(
                topBar.paddingLeft,
                topOrigTop + bars.top,
                topBar.paddingRight,
                topBar.paddingBottom,
            )
            studioFooter.setPadding(
                studioFooter.paddingLeft,
                studioFooter.paddingTop,
                studioFooter.paddingRight,
                footerOrigBottom + bars.bottom,
            )
            insets
        }
    }

    private fun showSettings(show: Boolean) {
        showingSettings = show
        homeHeader.visibility = if (show) View.GONE else View.VISIBLE
        settingsHeader.visibility = if (show) View.VISIBLE else View.GONE
        containerHome.visibility = if (show) View.GONE else View.VISIBLE
        containerAdvanced.visibility = if (show) View.VISIBLE else View.GONE
        backPressedCallback.isEnabled = show
        mainScroll.scrollTo(0, 0)
    }

    private fun showMicPickerDialog() {
        if (currentStatus.isStreaming) return
        if (micOptions.isEmpty()) refreshMicrophoneList()
        val labels = micOptions.map { it.label }.toTypedArray()
        val checkedIndex = micOptions.indexOfFirst { it.id == prefs.inputDeviceId }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.title_select_mic)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val selected = micOptions.getOrNull(which)
                if (selected != null) {
                    prefs.inputDeviceId = selected.id
                    dropdownMicInput.setText(selected.label, false)
                    updateFooterUi()
                    if (selected.isBluetooth) {
                        maybeRequestBluetoothPermission()
                    }
                }
                dialog.dismiss()
            }
            .setNeutralButton(R.string.action_refresh_mics) { _, _ ->
                maybeRequestBluetoothPermission()
                refreshMicrophoneList()
                mainHandler.post { showMicPickerDialog() }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
        swManualMode.isChecked = prefs.manualModeEnabled
        selectDurationChip(prefs.packetDurationMs)
        chipGroupChannels.check(if (prefs.channels == 2) R.id.chipStereo else R.id.chipMono)
        swAutoGain.isChecked = prefs.autoGain
        swEchoCancel.isChecked = prefs.echoCancel
        swNoiseSuppress.isChecked = prefs.noiseSuppress
        hydrating = false
        updateManualModeUi()
        renderPairedComputers()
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
        btnOpenSettings.setOnClickListener { showSettings(true) }
        btnBackHome.setOnClickListener { showSettings(false) }
        tvFooterMic.setOnClickListener { showMicPickerDialog() }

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

        swManualMode.setOnCheckedChangeListener { _, checked ->
            if (hydrating) return@setOnCheckedChangeListener
            prefs.manualModeEnabled = checked
            updateManualModeUi()
            renderPairedComputers()
            if (!checked && !currentStatus.isStreaming && prefs.pairedComputers.isNotEmpty()) {
                probePairedComputers(force = true)
            }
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
            updateFooterUi()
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

    private fun readManualConfigFromUi(): StreamForegroundService.StreamConfig {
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
        )
    }

    private fun startStreaming() {
        prefs.packetDurationMs = selectedDurationMs()
        prefs.channels = selectedChannels()
        prefs.autoGain = swAutoGain.isChecked
        prefs.echoCancel = swEchoCancel.isChecked
        prefs.noiseSuppress = swNoiseSuppress.isChecked
        prefs.codec = selectedCodec()
        prefs.opusBitrateKbps = selectedOpusBitrateKbps()

        if (prefs.manualModeEnabled) {
            val config = readManualConfigFromUi()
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

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                pendingStartConfig = config
                pendingAutoStartExplicitId = null
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
            maybeRequestNotificationPermission()
            launchNativeStream(config)
            return
        }

        val paired = prefs.pairedComputers
        if (paired.isEmpty()) {
            showError(getString(R.string.err_no_paired_computers))
            return
        }

        clearError()
        when (
            val resolution = PairedComputerStore.resolveTarget(
                paired = paired,
                onlineByHostId = onlineDesktops,
                preferredHostId = prefs.preferredHostId,
                explicitHostId = selectedHostId,
            )
        ) {
            is TargetResolution.MultipleOnlineNoPreferred -> {
                showError(getString(R.string.err_multiple_pcs_online_fmt, resolution.online.size))
                return
            }

            is TargetResolution.Resolved -> {
                val pc = resolution.computer
                val config = StreamForegroundService.StreamConfig(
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
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    pendingStartConfig = config
                    pendingAutoStartExplicitId = null
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    return
                }
                maybeRequestNotificationPermission()
                launchNativeStream(config)
            }

            TargetResolution.NoneOnline -> {
                // Do one fresh probe via the foreground service in case a paired PC just came online.
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    pendingStartConfig = null
                    pendingAutoStartExplicitId = selectedHostId
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    return
                }
                maybeRequestNotificationPermission()
                launchAutoPairedStream(selectedHostId)
            }

            TargetResolution.NoPairedComputers -> {
                showError(getString(R.string.err_no_paired_computers))
            }
        }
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
        updateFooterUi()
    }

    private fun updateFooterUi() {
        val streaming = currentStatus.isStreaming
        val muted = currentStatus.isMuted
        val activeMicLabel = if (streaming && !currentStatus.activeInputName.isNullOrBlank()) {
            currentStatus.activeInputName.orEmpty()
        } else {
            val savedId = prefs.inputDeviceId
            val match = micOptions.firstOrNull { it.id == savedId } ?: micOptions.firstOrNull()
            if (match == null || match.id == AudioInputManager.AUTO_DEVICE_ID) {
                getString(R.string.label_default_mic_short)
            } else {
                match.label
            }
        }
        tvFooterMic.text = if (streaming) activeMicLabel else "$activeMicLabel ▾"
        tvFooterMic.isClickable = !streaming

        if (streaming && muted) {
            tvFooterCodec.text = getString(R.string.chip_muted)
            tvFooterCodec.setTextColor(ContextCompat.getColor(this, R.color.warn_text))
        } else {
            val codecName = getString(
                if ((if (streaming) currentStatus.activeCodec else selectedCodec()) == AppPrefs.CODEC_OPUS) {
                    R.string.codec_opus
                } else {
                    R.string.codec_pcm16
                },
            )
            val secure = currentStatus.config?.secureMode ?: swSecureMode.isChecked
            val encLabel = getString(if (secure) R.string.chip_encrypted else R.string.chip_unencrypted)
            tvFooterCodec.text = "$codecName · $encLabel"
            tvFooterCodec.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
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

    private fun launchAutoPairedStream(explicitHostId: String) {
        try {
            StreamForegroundService.startAutoPairedStream(this, explicitHostId)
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

    private fun probePairedComputers(force: Boolean) {
        if (currentStatus.isStreaming || autoProbing || prefs.manualModeEnabled) return
        val paired = prefs.pairedComputers
        if (paired.isEmpty()) {
            onlineDesktops = emptyMap()
            renderPairedComputers()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!force && lastAutoProbeMs != 0L && now - lastAutoProbeMs < 3_500L) return
        lastAutoProbeMs = now
        autoProbing = true
        progressDiscover.visibility = View.VISIBLE
        val deviceName = friendlyDeviceName()

        discoveryExecutor.execute {
            val found = runCatching {
                DesktopDiscovery.probePairedDesktops(
                    computers = paired,
                    deviceName = deviceName,
                    timeoutMs = 900,
                )
            }.getOrDefault(emptyMap())
            for ((hostId, desktop) in found) {
                prefs.updatePairedComputerAddress(hostId, desktop.ip, desktop.port, desktop.name)
            }
            mainHandler.post {
                autoProbing = false
                progressDiscover.visibility = View.GONE
                onlineDesktops = found
                renderPairedComputers()
            }
        }
    }

    private fun renderPairedComputers() {
        containerPairedComputers.removeAllViews()
        val paired = prefs.pairedComputers
        val preferredId = prefs.preferredHostId
        val streaming = currentStatus.isStreaming
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).roundToInt()

        tvNoPairedComputers.visibility = if (paired.isEmpty()) View.VISIBLE else View.GONE
        if (paired.isEmpty()) {
            selectedHostId = ""
            return
        }
        if (selectedHostId.isNotEmpty() && paired.none { it.hostId == selectedHostId }) {
            selectedHostId = ""
        }

        val sorted = paired.sortedWith(
            compareByDescending<PairedComputer> { onlineDesktops.containsKey(it.hostId) }
                .thenByDescending { it.hostId == preferredId }
                .thenBy { it.name.lowercase() },
        )

        for (pc in sorted) {
            val onlineInfo = onlineDesktops[pc.hostId]
            val isOnline = onlineInfo != null
            val isPreferred = pc.hostId == preferredId
            val isSelected = pc.hostId == selectedHostId
            val isConnectedNow = streaming && currentStatus.config?.pairedHostId == pc.hostId
            val highlight = isConnectedNow || isSelected || (isOnline && isPreferred && !streaming)

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(10), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(8)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(ContextCompat.getColor(this@MainActivity, R.color.studio_surface))
                    setStroke(
                        dp(1),
                        ContextCompat.getColor(
                            this@MainActivity,
                            if (highlight) R.color.brand_primary else R.color.studio_border,
                        ),
                    )
                }
                isClickable = !streaming
                setOnClickListener {
                    if (!streaming) {
                        selectedHostId = if (selectedHostId == pc.hostId) "" else pc.hostId
                        clearError()
                        renderPairedComputers()
                    }
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val title = TextView(this).apply {
                text = if (isPreferred) "★ ${pc.name}" else pc.name
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }

            val statusRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(2)
                }
            }

            if (isOnline) {
                val dot = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                        marginEnd = dp(6)
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ContextCompat.getColor(this@MainActivity, R.color.online_fg))
                    }
                }
                statusRow.addView(dot)
            }

            val statusLabel = getString(if (isOnline) R.string.status_pc_online else R.string.status_pc_offline)
            val subtitleText = buildString {
                append(statusLabel)
                if (isPreferred && isOnline) {
                    append(" · ")
                    append(getString(R.string.label_preferred))
                }
            }
            val subtitle = TextView(this).apply {
                text = subtitleText
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isOnline) R.color.online_fg else R.color.text_secondary,
                    ),
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            }
            statusRow.addView(subtitle)

            textCol.addView(title)
            textCol.addView(statusRow)

            val btnPrefer = TextView(this).apply {
                text = if (isPreferred) "★" else "☆"
                gravity = Gravity.CENTER
                contentDescription = getString(R.string.action_set_preferred)
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isPreferred) R.color.text_primary else R.color.text_secondary,
                    ),
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                    marginEnd = dp(4)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(ContextCompat.getColor(this@MainActivity, R.color.studio_surface2))
                }
                isClickable = !streaming
                isFocusable = !streaming
                alpha = if (streaming) 0.5f else 1f
                setOnClickListener {
                    if (!streaming) {
                        prefs.preferredHostId = if (isPreferred) "" else pc.hostId
                        clearError()
                        renderPairedComputers()
                    }
                }
            }

            val btnRemove = ImageButton(this).apply {
                setImageResource(R.drawable.ic_close)
                imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.text_secondary),
                )
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                contentDescription = getString(R.string.action_unpair)
                background = null
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
                isEnabled = !streaming
                alpha = if (streaming) 0.4f else 0.8f
                setOnClickListener {
                    prefs.removePairedComputer(pc.hostId)
                    if (selectedHostId == pc.hostId) selectedHostId = ""
                    onlineDesktops = onlineDesktops - pc.hostId
                    renderPairedComputers()
                }
            }

            row.addView(textCol)
            row.addView(btnPrefer)
            row.addView(btnRemove)
            containerPairedComputers.addView(row)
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
        btnScanQr.isEnabled = editable
        swManualMode.isEnabled = editable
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

        val showMute = streaming && !status.resolvingTarget
        btnToggleMute.visibility = if (showMute) View.VISIBLE else View.GONE
        btnToggleMute.isEnabled = showMute
        if (streaming && muted) {
            btnToggleMute.text = getString(R.string.action_unmute)
            btnToggleMute.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.warn_text))
            btnToggleMute.setTextColor(Color.parseColor("#111827"))
            btnToggleMute.iconTint = ColorStateList.valueOf(Color.parseColor("#111827"))
            btnToggleMute.strokeWidth = 0
        } else {
            btnToggleMute.text = getString(R.string.action_mute)
            btnToggleMute.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.studio_surface))
            btnToggleMute.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            btnToggleMute.iconTint =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_primary))
            btnToggleMute.strokeWidth = (resources.displayMetrics.density).roundToInt()
            btnToggleMute.strokeColor =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.studio_border))
        }

        val effectiveLevel = if (streaming && !muted && !status.resolvingTarget) status.audioLevel else 0f
        ledVuMeter.setLevel(effectiveLevel, muted)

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

        val density = resources.displayMetrics.density
        if (streaming) {
            chipActiveCodec.visibility = View.VISIBLE
            val activeCodecLabel = getString(
                if (status.activeCodec == AppPrefs.CODEC_OPUS) R.string.codec_opus else R.string.codec_pcm16,
            )
            chipActiveCodec.text = activeCodecLabel

            btnToggleStream.contentDescription = getString(R.string.action_stop_streaming)
            if (muted) {
                btnToggleStream.setIconResource(R.drawable.ic_mic_off)
                btnToggleStream.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.warn_text))
                btnToggleStream.iconTint = ColorStateList.valueOf(Color.WHITE)
                btnToggleStream.strokeWidth = (4f * density).roundToInt()
                btnToggleStream.strokeColor =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.chip_warn_bg))
            } else {
                btnToggleStream.setIconResource(R.drawable.ic_stat_mic)
                btnToggleStream.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stop_bg))
                btnToggleStream.iconTint = ColorStateList.valueOf(Color.WHITE)
                btnToggleStream.strokeWidth = (4f * density).roundToInt()
                btnToggleStream.strokeColor =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.live_chip_bg))
            }

            if (status.resolvingTarget) {
                chipLiveState.text = getString(R.string.chip_connecting)
                chipLiveState.chipBackgroundColor =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.chip_warn_bg))
                chipLiveState.setTextColor(ContextCompat.getColor(this, R.color.chip_warn_fg))
                tvHeroTarget.text = getString(R.string.chip_connecting)
                tvStatusMessage.text = getString(R.string.status_connecting)
            } else if (muted) {
                chipLiveState.text = getString(R.string.chip_muted)
                chipLiveState.chipBackgroundColor =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.chip_warn_bg))
                chipLiveState.setTextColor(ContextCompat.getColor(this, R.color.chip_warn_fg))
            } else {
                chipLiveState.text = getString(R.string.chip_on_air)
                chipLiveState.chipBackgroundColor =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.live_chip_bg))
                chipLiveState.setTextColor(ContextCompat.getColor(this, R.color.live_chip_fg))
            }

            if (!status.resolvingTarget) {
                val targetDisplay = status.targetName.ifBlank {
                    status.activeTargetIp.ifBlank { cfg?.targetIp ?: etTargetIp.text?.toString().orEmpty() }
                }
                tvHeroTarget.text = targetDisplay
                val codecSummary = if (status.activeCodec == AppPrefs.CODEC_OPUS) {
                    "$activeCodecLabel ${cfg?.opusBitrateKbps ?: prefs.opusBitrateKbps}k"
                } else {
                    activeCodecLabel
                }
                val rttPart = if (status.latencyMs >= 0) "${status.latencyMs} ms" else "-- ms"
                val micPart = status.activeInputName ?: getString(R.string.label_default_mic_short)
                tvStatusMessage.text = "$codecSummary · $rttPart · $micPart"
            }

            tvSessionId.visibility = if (status.sessionId != 0L) View.VISIBLE else View.GONE
            tvSessionId.text = getString(R.string.session_id_fmt, status.sessionId)

            if (!status.activeInputName.isNullOrBlank()) {
                chipActiveMic.visibility = View.VISIBLE
                chipActiveMic.text = getString(R.string.chip_active_mic_fmt, status.activeInputName)
            } else {
                chipActiveMic.visibility = View.GONE
            }

            mainHandler.removeCallbacks(probeRunnable)
            mainHandler.removeCallbacks(uptimeRunnable)
            mainHandler.post(uptimeRunnable)
        } else {
            btnToggleStream.contentDescription = getString(R.string.action_start_streaming)
            btnToggleStream.setIconResource(R.drawable.ic_stat_mic)
            btnToggleStream.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.studio_surface))
            btnToggleStream.iconTint =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_primary))
            btnToggleStream.strokeWidth = (4f * density).roundToInt()
            btnToggleStream.strokeColor =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.studio_surface2))

            chipLiveState.text = getString(R.string.chip_idle)
            chipLiveState.chipBackgroundColor =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.studio_surface2))
            chipLiveState.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))

            val resolvedIdleTarget = when (
                val res = PairedComputerStore.resolveTarget(
                    paired = prefs.pairedComputers,
                    onlineByHostId = onlineDesktops,
                    preferredHostId = prefs.preferredHostId,
                    explicitHostId = selectedHostId,
                )
            ) {
                is TargetResolution.Resolved -> res.computer.name
                else -> getString(R.string.header_title)
            }
            tvHeroTarget.text = if (prefs.manualModeEnabled) prefs.targetIp else resolvedIdleTarget
            tvStatusMessage.text = getString(R.string.tap_to_start)
            tvSessionId.visibility = View.GONE
            chipActiveMic.visibility = View.GONE
            chipActiveCodec.visibility = View.GONE
            mainHandler.removeCallbacks(uptimeRunnable)
            chipUptime.text = getString(R.string.chip_uptime_fmt, 0L)
        }

        chipPacketsSent.text = getString(R.string.chip_packets_fmt, status.packetsSent)
        updateEncryptionChip(cfg?.secureMode ?: swSecureMode.isChecked)
        updateSecurityHint()
        updateTuningPreview()
        updateFooterUi()
        renderPairedComputers()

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
        updateFooterUi()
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

    private fun updateManualModeUi() {
        val manual = prefs.manualModeEnabled
        layoutManualFields.visibility = if (manual) View.VISIBLE else View.GONE
        tvManualModeBanner.visibility = if (manual) View.VISIBLE else View.GONE
    }

    private fun updateCodecUi() {
        val isOpus = selectedCodec() == AppPrefs.CODEC_OPUS
        val vis = if (isOpus) View.VISIBLE else View.GONE
        tvOpusBitrateLabel.visibility = vis
        chipGroupOpusBitrate.visibility = vis
        tvOpusHint.visibility = vis
        updateFooterUi()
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

    companion object {
        const val ACTION_START_FROM_TILE = "dev.micowireless.micowireless_mobile.ACTION_START_FROM_TILE"
    }
}
