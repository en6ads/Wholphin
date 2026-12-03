// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.omniphony

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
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
            TYPE_USB_HEADSET,
            TYPE_HEARING_AID,
            TYPE_BLE_HEADSET,
        )

    /**
     * Whether media plays on headphones: wired, USB or Bluetooth headphones connected. Android routes media to the
     * headphones while they are connected, HDMI included.
     */
    fun headphonesConnected(context: Context): Boolean {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONE_TYPES }
    }

    /** A session's files: its config, and the speaker layout cascade renders onto (null: none). */
    data class Files(
        val config: String,
        val layout: String?,
    )

    /**
     * Writes the config for a session of [settings] ([channels]: the decoded channels on the PCM path, null for an
     * object stream). Each kind of session has its own file, so a PCM and an object session can start together.
     */
    fun prepare(
        context: Context,
        settings: OmniphonySettings,
        channels: Int?,
    ): Files {
        val folder = File(context.filesDir, "omniphony").apply { mkdirs() }
        val config = File(folder, if (channels == null) "objects.yaml" else "pcm.yaml")
        config.writeText(settings.yaml(channels))
        val layout =
            if (settings.cascade && channels == null) {
                File(folder, "cascade-12.yaml").also { it.writeText(CASCADE_12) }.path
            } else {
                null
            }
        return Files(config.path, layout)
    }

    // The virtual speakers cascade renders onto, as CoreELEC T5's cascade-12.yaml (the engine's cascade-12 preset):
    // eight on the ear plane 45 degrees apart and four 45 degrees up; the LFE is routed, not placed.
    private val CASCADE_12 =
        """
        name: "cascade-12"
        radius_m: 1
        speakers:
          - { name: "C",   coord_mode: "polar", azimuth:    0.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "LFE", coord_mode: "polar", azimuth:   45.0, elevation: -10.0, spatialize: false, delay_ms: 0 }
          - { name: "FL",  coord_mode: "polar", azimuth:  -45.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "FR",  coord_mode: "polar", azimuth:   45.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "SL",  coord_mode: "polar", azimuth:  -90.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "SR",  coord_mode: "polar", azimuth:   90.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "BL",  coord_mode: "polar", azimuth: -135.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "BR",  coord_mode: "polar", azimuth:  135.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "B",   coord_mode: "polar", azimuth:  180.0, elevation:   0.0, spatialize: true,  delay_ms: 0 }
          - { name: "TFL", coord_mode: "polar", azimuth:  -45.0, elevation:  45.0, spatialize: true,  delay_ms: 0 }
          - { name: "TFR", coord_mode: "polar", azimuth:   45.0, elevation:  45.0, spatialize: true,  delay_ms: 0 }
          - { name: "TBL", coord_mode: "polar", azimuth: -135.0, elevation:  45.0, spatialize: true,  delay_ms: 0 }
          - { name: "TBR", coord_mode: "polar", azimuth:  135.0, elevation:  45.0, spatialize: true,  delay_ms: 0 }
        """.trimIndent() + "\n"
}
