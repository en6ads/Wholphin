// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(UnstableApi::class)

package com.github.damontecres.wholphin.util.omniphony

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

/**
 * The player's track selector with Omniphony: it chooses again when [OmniphonyAudioRenderer] starts or stops playing
 * its formats ([OmniphonyAudioRenderer.playsChanged]: headphones, the player's menu), so the audio moves between it
 * and FFmpeg or passthrough as it plays. Other renderers' capability changes are left as DefaultTrackSelector leaves
 * them.
 *
 * Only while a selection plays: Media3 1.11 fails on a choice made again before the first one, or after the player
 * stopped (seekToCurrentPosition without a playing period). [getCurrentMappedTrackInfo] is set and cleared on the
 * application thread, where the renderer's changes are made.
 */
class OmniphonyTrackSelector(
    context: Context,
) : DefaultTrackSelector(context) {
    override fun onRendererCapabilitiesChanged(renderer: Renderer) {
        if (renderer !is OmniphonyAudioRenderer) return super.onRendererCapabilitiesChanged(renderer)
        if (currentMappedTrackInfo != null && renderer.playsChanged()) invalidateForRendererCapabilitiesChange(renderer)
    }
}
