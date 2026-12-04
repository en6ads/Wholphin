// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.omniphony

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.lang.ref.WeakReference

/**
 * Omniphony in the player that plays: the settings its sessions render with, which the player's menu changes while
 * it plays (a session starts again with them at its next packet), and what it renders now, for that menu.
 */
object OmniphonyLive {
    /** The settings the sessions render with: read from the preferences when a player is built, then the menu's. */
    @Volatile
    var settings: OmniphonySettings = OmniphonySettings.DEFAULT
        private set

    private val inPlayerFlow = MutableStateFlow(false)

    /** Whether the player built last has Omniphony; its menu offers the spatial audio settings only then. */
    val inPlayer: StateFlow<Boolean> = inPlayerFlow

    private val renderingFlow = MutableStateFlow<String?>(null)

    /** What Omniphony renders now (the format, its objects and the head model), or null while it renders nothing. */
    val rendering: StateFlow<String?> = renderingFlow

    private var renderer = WeakReference<OmniphonyAudioRenderer>(null)
    private var describer: Any? = null

    /** A player was built, with Omniphony ([settings]) or without it (null: its libraries are not in the build). */
    fun playerBuilt(settings: OmniphonySettings?) {
        if (settings != null) this.settings = settings
        inPlayerFlow.value = settings != null
        renderingFlow.value = null
    }

    /**
     * The menu changed the settings: what plays is rendered with them from its next packet. Turning binaural
     * rendering or the objects on or off makes the player choose its audio renderer again.
     */
    fun change(next: OmniphonySettings) {
        val before = settings
        settings = next
        if (before.binauralOnHeadphones != next.binauralOnHeadphones || before.objects != next.objects) {
            renderer.get()?.onSettingsChanged()
        }
    }

    internal fun attach(renderer: OmniphonyAudioRenderer) {
        this.renderer = WeakReference(renderer)
    }

    /** A session renders [description] now, or (null) stopped rendering; a stop counts only for the one that said. */
    internal fun describe(
        session: Any,
        description: String?,
    ) {
        synchronized(this) {
            if (description == null && describer !== session) return
            describer = if (description == null) null else session
            renderingFlow.value = description?.let(::forMenu)
        }
    }

    /**
     * The engine's description (nativeDescribe: "format, N objects, HRIR model, latency N samples") as the menu shows
     * it: the format and its objects. The head model has its own setting there, and the latency means nothing to a
     * viewer; the log keeps the whole line.
     */
    private fun forMenu(description: String): String = description.substringBefore(", HRIR ").removeSuffix(", 0 objects")
}
