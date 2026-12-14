// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.ui.playback

import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.surfaceColorAtElevation
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.ExperimentalPreference
import com.github.damontecres.wholphin.ui.SilentDialog
import com.github.damontecres.wholphin.ui.preferences.ComposablePreference
import com.github.damontecres.wholphin.ui.tryRequestFocus

/**
 * Direct USB output's volume while a video plays, beside the picture: a slider from full down, applied as it moves
 * ([onChange] keeps it).
 */
@Composable
fun UsbDacVolumeDialog(
    preferences: AppPreferences,
    onChange: (transform: (AppPreferences) -> AppPreferences) -> Unit,
    onDismissRequest: () -> Unit,
    gravity: Int,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.tryRequestFocus() }
    SilentDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val dialogWindowProvider = LocalView.current.parent as? DialogWindowProvider
        dialogWindowProvider?.window?.let { window ->
            window.setGravity(Gravity.CENTER_VERTICAL or gravity)
            window.setDimAmount(0f) // the picture stays in view
        }
        Column(
            modifier =
                Modifier
                    .padding(16.dp)
                    .width(420.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp),
                        shape = RoundedCornerShape(8.dp),
                    ).padding(8.dp),
        ) {
            val pref = ExperimentalPreference.DirectUsbVolume
            ComposablePreference(
                preference = pref,
                value = pref.getter.invoke(preferences),
                onValueChange = { value -> onChange { prefs -> pref.setter(prefs, value) } },
                onNavigate = {},
                onClickPreference = {},
                modifier = Modifier.focusRequester(focus),
            )
        }
    }
}
