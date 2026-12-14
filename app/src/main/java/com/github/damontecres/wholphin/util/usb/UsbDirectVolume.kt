// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.usb

import android.content.Context
import com.github.damontecres.wholphin.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.pow

/**
 * Direct USB output's volume control, for a DAC without a volume control of its own: a digital volume, set in the
 * player's menu, that turns the audio down from full. It is applied to the audio, never to the DAC, which keeps its
 * own volume and mute.
 *
 * Off (its experimental setting, the default), the audio goes to the DAC at full, as decoded: no gain at all, the
 * player's volume and its ducking included. On, the gain is the player's volume times this one.
 */
object UsbDirectVolume {
    const val MIN_DB = -60
    private const val DB_PER_DECADE = 20f

    /** The volume in dB (0 full, down to [MIN_DB]), or null while the control is off. */
    private val state = MutableStateFlow<Int?>(null)
    val db: StateFlow<Int?> = state.asStateFlow()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** The player is being built: the control's setting, and the volume it keeps. */
    fun configure(
        enabled: Boolean,
        db: Int,
    ) = set(if (enabled) db.coerceIn(MIN_DB, 0) else null)

    /** The volume changed in the player's menu; ignored while the control is off. */
    fun setDb(db: Int) {
        if (state.value != null) set(db.coerceIn(MIN_DB, 0))
    }

    /** The gain on the audio for [playerVolume]: exactly 1 with the control off, or at full with the player's at 1. */
    fun gain(playerVolume: Float): Float {
        val db = state.value ?: return 1f
        return playerVolume * gainOf(db)
    }

    internal fun gainOf(db: Int): Float = if (db == 0) 1f else 10f.pow(db / DB_PER_DECADE)

    /** "Full", or the volume in dB. */
    fun label(
        context: Context,
        db: Int,
    ): String =
        if (db == 0) {
            context.getString(R.string.usb_direct_volume_full)
        } else {
            context.getString(R.string.usb_direct_volume_db, db)
        }

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun set(db: Int?) {
        state.value = db
        listeners.forEach { it() }
    }
}
