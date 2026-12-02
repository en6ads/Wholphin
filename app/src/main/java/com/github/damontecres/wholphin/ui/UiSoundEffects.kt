package com.github.damontecres.wholphin.ui

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.github.damontecres.wholphin.util.Mvc3d

/** Silence the Compose view and its window hosts, including focus-navigation sounds. */
@Composable
fun DisableUiSoundEffects() {
    val view = LocalView.current
    SideEffect { disableUiSoundEffects(view) }
}

internal fun disableUiSoundEffects(view: View) {
    var current: View? = view
    while (current != null) {
        current.isSoundEffectsEnabled = false
        current = current.parent as? View
    }
}

/**
 * Dialogs have their own Compose view and do not inherit the activity view's sound flag. In a 3D session that
 * shows the UI over both eyes ([Mvc3d.stereoUi]) the dialog is drawn once per eye ([FramePackedDialogContent]).
 */
@Composable
fun SilentDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit,
) {
    val stereo by Mvc3d.stereoUi.collectAsState()
    Dialog(onDismissRequest = onDismissRequest, properties = properties.framePacked(stereo)) {
        DisableUiSoundEffects()
        val s = stereo
        if (s == null) {
            content()
        } else {
            FramePackedDialogContent(s, properties.usePlatformDefaultWidth, content)
        }
    }
}
