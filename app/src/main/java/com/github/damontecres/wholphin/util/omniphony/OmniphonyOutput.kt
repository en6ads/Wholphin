// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.omniphony

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.github.damontecres.wholphin.util.usb.UsbDirect
import java.io.File

/**
 * Where Omniphony renders to, and the files a session starts with. It renders only for headphones: on HDMI
 * the player keeps passthrough and its decoders, as before.
 */
object OmniphonyOutput {
    // AudioDeviceInfo's TYPE_USB_HEADSET (API 26), TYPE_HEARING_AID (28) and TYPE_BLE_HEADSET (31), by value
    private const val TYPE_USB_HEADSET = 22
    private const val TYPE_HEARING_AID = 23
    private const val TYPE_BLE_HEADSET = 26

    private val HEADPHONE_TYPES =
        setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_DEVICE, // a USB DAC without a microphone
            TYPE_USB_HEADSET,
            TYPE_HEARING_AID,
            TYPE_BLE_HEADSET,
        )

    /**
     * Whether media plays on headphones: wired, USB or Bluetooth headphones connected. Android routes media to the
     * headphones while they are connected, HDMI included.
     */
    fun headphonesConnected(context: Context): Boolean {
        // A USB DAC the player holds for direct output plays to headphones, though Android no longer lists it
        if (UsbDirect.holding) return true
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONE_TYPES }
    }

    /**
     * Writes the config for a session of [settings] ([channels]: the decoded channels on the PCM path, null for an
     * object stream), and returns its path. Each kind of session has its own file, so a PCM and an object session can
     * start together.
     */
    fun prepare(
        context: Context,
        settings: OmniphonySettings,
        channels: Int?,
    ): String {
        val folder = File(context.filesDir, "omniphony").apply { mkdirs() }
        val config = File(folder, if (channels == null) "objects.yaml" else "pcm.yaml")
        config.writeText(settings.yaml(channels))
        return config.path
    }
}
