package dev.micowireless.micowireless_mobile

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Zero-UI transparent trampoline Activity launched by [StreamTileService] when starting
 * microphone streaming while the app is closed.
 *
 * Android 11+ / 14–16 requires an app to briefly be in a visible (TOP) state when starting a
 * `FOREGROUND_SERVICE_TYPE_MICROPHONE` service. This Activity stays invisible for ~50–100 ms
 * until [StreamForegroundService] enters active microphone streaming (or reports an error),
 * then finishes immediately with zero background battery overhead.
 */
class TileStartActivity : Activity(), StreamForegroundService.StateListener {

    private val handler = Handler(Looper.getMainLooper())
    private var launched = false
    private var finished = false

    private val safetyTimeout = Runnable {
        finishSilently()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransition()

        if (StreamForegroundService.currentStatus().isStreaming) {
            finishSilently()
            return
        }

        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPermission) {
            openMainActivityAndFinish()
            return
        }

        val prefs = AppPrefs(this)
        val hasPaired = prefs.pairedComputers.isNotEmpty()
        if (!hasPaired && !prefs.manualModeEnabled) {
            openMainActivityAndFinish()
            return
        }

        StreamForegroundService.addStateListener(this)
        handler.postDelayed(safetyTimeout, 2_500L)

        try {
            launched = true
            if (!hasPaired && prefs.manualModeEnabled) {
                val config = StreamForegroundService.StreamConfig(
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
                if (config.validateError() != null) {
                    openMainActivityAndFinish()
                    return
                }
                StreamForegroundService.startStream(this, config)
            } else {
                StreamForegroundService.startAutoPairedStream(this)
            }
        } catch (_: Exception) {
            openMainActivityAndFinish()
        }
    }

    override fun onStreamStateChanged(status: StreamForegroundService.StreamStatus) {
        if (!launched || finished) return
        when {
            status.isStreaming && !status.resolvingTarget -> {
                finishSilently()
            }
            !status.isStreaming && !status.lastError.isNullOrBlank() -> {
                openMainActivityAndFinish()
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(safetyTimeout)
        StreamForegroundService.removeStateListener(this)
        super.onDestroy()
    }

    private fun openMainActivityAndFinish() {
        if (finished) return
        finished = true
        handler.removeCallbacks(safetyTimeout)
        StreamForegroundService.removeStateListener(this)
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(intent) }
        finish()
        disableTransition()
    }

    private fun finishSilently() {
        if (finished) return
        finished = true
        handler.removeCallbacks(safetyTimeout)
        StreamForegroundService.removeStateListener(this)
        finish()
        disableTransition()
    }

    private fun disableTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
