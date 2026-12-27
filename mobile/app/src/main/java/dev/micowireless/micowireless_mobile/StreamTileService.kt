package dev.micowireless.micowireless_mobile

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class StreamTileService : TileService(), StreamForegroundService.StateListener {

    override fun onStartListening() {
        super.onStartListening()
        StreamForegroundService.addStateListener(this)
        updateTile(StreamForegroundService.currentStatus())
    }

    override fun onStopListening() {
        StreamForegroundService.removeStateListener(this)
        super.onStopListening()
    }

    override fun onStreamStateChanged(status: StreamForegroundService.StreamStatus) {
        updateTile(status)
    }

    override fun onClick() {
        super.onClick()
        val status = StreamForegroundService.currentStatus()
        if (status.isStreaming) {
            StreamForegroundService.stopStream(this)
            updateTile(StreamForegroundService.currentStatus().copy(isStreaming = false))
            return
        }

        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPermission) {
            openMainActivity()
            return
        }

        val prefs = AppPrefs(this)
        val hasPaired = prefs.pairedComputers.isNotEmpty()
        if (!hasPaired && !prefs.manualModeEnabled) {
            openMainActivity()
            return
        }

        try {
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
                    openMainActivity()
                    return
                }
                StreamForegroundService.startStream(this, config)
            } else {
                StreamForegroundService.startAutoPairedStream(this)
            }
            updateTile(StreamForegroundService.currentStatus().copy(isStreaming = true, resolvingTarget = hasPaired))
        } catch (error: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is ForegroundServiceStartNotAllowedException
            ) {
                openMainActivity()
            } else {
                openMainActivity()
            }
        }
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(status: StreamForegroundService.StreamStatus) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_label)
        tile.state = if (status.isStreaming) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                status.isStreaming && status.resolvingTarget -> getString(R.string.chip_connecting)
                status.isStreaming && status.isMuted -> getString(R.string.chip_muted)
                status.isStreaming -> status.targetName.ifBlank { getString(R.string.chip_live) }
                else -> getString(R.string.chip_idle)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context,
                    ComponentName(context, StreamTileService::class.java),
                )
            }
        }
    }
}
