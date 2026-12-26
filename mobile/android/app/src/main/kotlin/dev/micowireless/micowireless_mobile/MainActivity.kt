package dev.micowireless.micowireless_mobile

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private var streamServiceChannel: MethodChannel? = null
    private var pendingNotificationPermissionResult: MethodChannel.Result? = null
    private var pendingMicrophonePermissionResult: MethodChannel.Result? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val channel =
            MethodChannel(
                flutterEngine.dartExecutor.binaryMessenger,
                STREAM_SERVICE_CHANNEL,
            )
        streamServiceChannel = channel
        StreamForegroundService.onStateChanged = { snapshot ->
            streamServiceChannel?.invokeMethod("onStateChanged", snapshot)
        }

        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "startStream" -> {
                    if (ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.RECORD_AUDIO,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        result.error(
                            "MIC_PERMISSION_REQUIRED",
                            "Microphone permission is required.",
                            null,
                        )
                        return@setMethodCallHandler
                    }

                    val targetIp = call.argument<String>("targetIp")?.trim().orEmpty()
                    val port = call.argument<Int>("port") ?: 0
                    val secureMode = call.argument<Boolean>("secureMode") ?: true
                    val pairCode = call.argument<String>("pairCode")?.trim().orEmpty()
                    val packetDurationMs = call.argument<Int>("packetDurationMs") ?: 20
                    val channels = call.argument<Int>("channels") ?: 1
                    val autoGain = call.argument<Boolean>("autoGain") ?: true
                    val echoCancel = call.argument<Boolean>("echoCancel") ?: true
                    val noiseSuppress = call.argument<Boolean>("noiseSuppress") ?: true

                    val config = StreamForegroundService.StreamConfig(
                        targetIp = targetIp,
                        port = port,
                        secureMode = secureMode,
                        pairCode = pairCode,
                        packetDurationMs = packetDurationMs,
                        channels = channels,
                        autoGain = autoGain,
                        echoCancel = echoCancel,
                        noiseSuppress = noiseSuppress,
                    )

                    try {
                        StreamForegroundService.startStream(this, config)
                        result.success(StreamForegroundService.currentStatusMap())
                    } catch (error: Exception) {
                        val message =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                error is ForegroundServiceStartNotAllowedException
                            ) {
                                "Android blocked background microphone service start. Open the app and try again."
                            } else {
                                error.message ?: "Could not start foreground service."
                            }
                        result.error("STREAM_SERVICE_START_FAILED", message, null)
                    }
                }

                "stopStream" -> {
                    try {
                        StreamForegroundService.stopStream(this)
                        result.success(StreamForegroundService.currentStatusMap())
                    } catch (error: Exception) {
                        result.error(
                            "STREAM_SERVICE_STOP_FAILED",
                            error.message ?: "Could not stop foreground service.",
                            null,
                        )
                    }
                }

                "getState" -> {
                    result.success(StreamForegroundService.currentStatusMap())
                }

                "requestMicrophonePermission" -> {
                    if (ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                    ) {
                        result.success(true)
                        return@setMethodCallHandler
                    }
                    pendingMicrophonePermissionResult?.success(false)
                    pendingMicrophonePermissionResult = result
                    ActivityCompat.requestPermissions(
                        this,
                        arrayOf(Manifest.permission.RECORD_AUDIO),
                        MICROPHONE_PERMISSION_REQUEST_CODE,
                    )
                }

                "requestNotificationPermission" -> {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) == PackageManager.PERMISSION_GRANTED
                    ) {
                        result.success(true)
                        return@setMethodCallHandler
                    }
                    pendingNotificationPermissionResult?.success(false)
                    pendingNotificationPermissionResult = result
                    ActivityCompat.requestPermissions(
                        this,
                        arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                        NOTIFICATION_PERMISSION_REQUEST_CODE,
                    )
                }

                "isIgnoringBatteryOptimizations" -> {
                    val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                    result.success(pm?.isIgnoringBatteryOptimizations(packageName) == true)
                }

                "openBatteryOptimizationSettings" -> {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (_: Exception) {
                        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                        runCatching { startActivity(fallback) }
                    }
                    result.success(null)
                }

                else -> result.notImplemented()
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            MICROPHONE_PERMISSION_REQUEST_CODE -> {
                pendingMicrophonePermissionResult?.success(granted)
                pendingMicrophonePermissionResult = null
            }

            NOTIFICATION_PERMISSION_REQUEST_CODE -> {
                pendingNotificationPermissionResult?.success(granted)
                pendingNotificationPermissionResult = null
            }
        }
    }

    override fun onDestroy() {
        // Only detach UI callbacks; StreamForegroundService keeps streaming in the background.
        StreamForegroundService.onStateChanged = null
        pendingMicrophonePermissionResult?.success(false)
        pendingMicrophonePermissionResult = null
        pendingNotificationPermissionResult?.success(false)
        pendingNotificationPermissionResult = null
        streamServiceChannel = null
        super.onDestroy()
    }

    companion object {
        private const val STREAM_SERVICE_CHANNEL =
            "dev.micowireless.micowireless_mobile/stream_service"
        private const val NOTIFICATION_PERMISSION_REQUEST_CODE = 49001
        private const val MICROPHONE_PERMISSION_REQUEST_CODE = 49002
    }
}
