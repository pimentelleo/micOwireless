package dev.micowireless.micowireless_mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputManagerTest {

    @Test
    fun formatDeviceLabel_labelsCommonMicrophoneTypes() {
        assertEquals(
            "Built-in Mic (bottom)",
            AudioInputManager.formatDeviceLabel("SM-S928B", AudioInputManager.TYPE_BUILTIN_MIC, "bottom", 1),
        )
        assertEquals(
            "Built-in Mic #2",
            AudioInputManager.formatDeviceLabel(null, AudioInputManager.TYPE_BUILTIN_MIC, "", 2),
        )
        assertEquals(
            "Galaxy Buds2 (Bluetooth)",
            AudioInputManager.formatDeviceLabel("Galaxy Buds2", AudioInputManager.TYPE_BLUETOOTH_SCO, null, 1),
        )
        assertEquals(
            "Pixel Buds Pro (BLE Audio)",
            AudioInputManager.formatDeviceLabel("Pixel Buds Pro", AudioInputManager.TYPE_BLE_HEADSET, null, 1),
        )
        assertEquals(
            "Blue Yeti (USB)",
            AudioInputManager.formatDeviceLabel("Blue Yeti", AudioInputManager.TYPE_USB_DEVICE, null, 1),
        )
        assertEquals(
            "Wired Headset (Wired)",
            AudioInputManager.formatDeviceLabel("", AudioInputManager.TYPE_WIRED_HEADSET, null, 1),
        )
    }

    @Test
    fun bluetoothAndSupportChecks_workAsExpected() {
        assertTrue(AudioInputManager.isSupportedInputType(AudioInputManager.TYPE_BUILTIN_MIC))
        assertTrue(AudioInputManager.isSupportedInputType(AudioInputManager.TYPE_USB_HEADSET))
        assertTrue(AudioInputManager.isSupportedInputType(AudioInputManager.TYPE_BLUETOOTH_SCO))
        assertTrue(AudioInputManager.isSupportedInputType(AudioInputManager.TYPE_BLE_HEADSET))
        assertFalse(AudioInputManager.isSupportedInputType(999))

        assertTrue(AudioInputManager.isBluetoothInputType(AudioInputManager.TYPE_BLUETOOTH_SCO))
        assertTrue(AudioInputManager.isBluetoothInputType(AudioInputManager.TYPE_BLE_HEADSET))
        assertFalse(AudioInputManager.isBluetoothInputType(AudioInputManager.TYPE_BUILTIN_MIC))
    }
}
