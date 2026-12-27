package dev.micowireless.micowireless_mobile

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

object AudioInputManager {
    const val AUTO_DEVICE_ID: Int = -1

    // Mirror AudioDeviceInfo constants so label formatting is unit-testable on pure JVM.
    const val TYPE_LINE_ANALOG: Int = 5
    const val TYPE_LINE_DIGITAL: Int = 6
    const val TYPE_BLUETOOTH_SCO: Int = 7
    const val TYPE_USB_DEVICE: Int = 11
    const val TYPE_BUILTIN_MIC: Int = 15
    const val TYPE_USB_HEADSET: Int = 22
    const val TYPE_WIRED_HEADSET: Int = 3
    const val TYPE_BLE_HEADSET: Int = 26

    data class MicOption(
        val id: Int,
        val label: String,
        val type: Int,
        val isBluetooth: Boolean,
    ) {
        override fun toString(): String = label
    }

    fun isSupportedInputType(type: Int): Boolean = when (type) {
        TYPE_BUILTIN_MIC,
        TYPE_WIRED_HEADSET,
        TYPE_USB_DEVICE,
        TYPE_USB_HEADSET,
        TYPE_BLUETOOTH_SCO,
        TYPE_BLE_HEADSET,
        TYPE_LINE_ANALOG,
        TYPE_LINE_DIGITAL,
        -> true
        else -> false
    }

    fun isBluetoothInputType(type: Int): Boolean =
        type == TYPE_BLUETOOTH_SCO || type == TYPE_BLE_HEADSET

    fun listMicrophones(
        context: Context,
        defaultLabel: String = "System default microphone",
    ): List<MicOption> {
        val options = mutableListOf(
            MicOption(
                id = AUTO_DEVICE_ID,
                label = defaultLabel,
                type = AUTO_DEVICE_ID,
                isBluetooth = false,
            ),
        )
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return options

        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { device ->
                val supported = isSupportedInputType(device.type)
                if (device.type == TYPE_BLE_HEADSET && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    false
                } else {
                    supported
                }
            }

        val typeCounts = HashMap<Int, Int>()
        for (device in inputs) {
            val count = (typeCounts[device.type] ?: 0) + 1
            typeCounts[device.type] = count
            val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) device.address else null
            val label = formatDeviceLabel(
                productName = device.productName?.toString(),
                type = device.type,
                address = address,
                duplicateIndex = count,
            )
            options.add(
                MicOption(
                    id = device.id,
                    label = label,
                    type = device.type,
                    isBluetooth = isBluetoothInputType(device.type),
                ),
            )
        }
        return options
    }

    fun findDeviceById(audioManager: AudioManager?, deviceId: Int): AudioDeviceInfo? {
        if (audioManager == null || deviceId == AUTO_DEVICE_ID) return null
        return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id == deviceId }
    }

    fun describeDevice(device: AudioDeviceInfo?): String? {
        device ?: return null
        val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) device.address else null
        return formatDeviceLabel(
            productName = device.productName?.toString(),
            type = device.type,
            address = address,
            duplicateIndex = 1,
        )
    }

    fun formatDeviceLabel(
        productName: String?,
        type: Int,
        address: String?,
        duplicateIndex: Int,
    ): String {
        val cleanName = productName?.trim().orEmpty()
        val cleanAddress = address?.trim().orEmpty()
        return when (type) {
            TYPE_BUILTIN_MIC -> {
                if (cleanAddress.isNotEmpty() && cleanAddress != "0" && cleanAddress != "bottom") {
                    "Built-in Mic ($cleanAddress)"
                } else if (cleanAddress == "bottom") {
                    "Built-in Mic (bottom)"
                } else if (duplicateIndex > 1) {
                    "Built-in Mic #$duplicateIndex"
                } else {
                    "Built-in Mic"
                }
            }
            TYPE_BLUETOOTH_SCO -> {
                val base = cleanName.ifEmpty { "Bluetooth Headset" }
                "$base (Bluetooth)"
            }
            TYPE_BLE_HEADSET -> {
                val base = cleanName.ifEmpty { "BLE Headset" }
                "$base (BLE Audio)"
            }
            TYPE_USB_HEADSET, TYPE_USB_DEVICE -> {
                val base = cleanName.ifEmpty { "USB Microphone" }
                "$base (USB)"
            }
            TYPE_WIRED_HEADSET -> {
                val base = cleanName.ifEmpty { "Wired Headset" }
                "$base (Wired)"
            }
            TYPE_LINE_ANALOG, TYPE_LINE_DIGITAL -> {
                val base = cleanName.ifEmpty { "Line In" }
                "$base (Line)"
            }
            else -> cleanName.ifEmpty { "Microphone #$duplicateIndex" }
        }
    }
}
