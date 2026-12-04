// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.ui.playback

import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.surfaceColorAtElevation
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.preferences.AppPreference
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.OmniphonyPreference
import com.github.damontecres.wholphin.preferences.omniphonyPreferences
import com.github.damontecres.wholphin.ui.SilentDialog
import com.github.damontecres.wholphin.ui.preferences.ComposablePreference
import com.github.damontecres.wholphin.ui.tryRequestFocus

/**
 * The spatial audio settings while a video plays, beside the picture: the settings screen's, which change the sound
 * as it plays ([onChange] keeps them, and the player renders with them once they stop changing).
 */
@Suppress("UNCHECKED_CAST")
@Composable
fun SpatialAudioDialog(
    preferences: AppPreferences,
    rendering: String?,
    onChange: (transform: (AppPreferences) -> AppPreferences) -> Unit,
    onDismissRequest: () -> Unit,
    gravity: Int,
) {
    val group = omniphonyPreferences.first()
    val shown =
        group.preferences +
            group.conditionalPreferences
                .filter { it.condition.invoke(preferences) }
                .flatMap { it.preferences }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { firstFocus.tryRequestFocus() }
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
            Text(
                text = stringResource(R.string.spatial_audio),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Text(
                text = rendering ?: stringResource(R.string.omniphony_not_rendering),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
            LazyColumn(modifier = Modifier.heightIn(max = 480.dp)) {
                // Keyed, so focus stays on a setting when the ones shown change (as a reset can)
                itemsIndexed(shown, key = { _, item -> item.title }) { index, item ->
                    val pref = item as AppPreference<AppPreferences, Any>
                    ComposablePreference(
                        preference = pref,
                        value = pref.getter.invoke(preferences),
                        onValueChange = { value -> onChange { prefs -> pref.setter(prefs, value) } },
                        onNavigate = {},
                        onClickPreference = { if (it == OmniphonyPreference.Reset) onChange(OmniphonyPreference::reset) },
                        modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
        }
    }
}
