package org.jellyfin.androidtv.tt

import android.app.AlertDialog
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonColors
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import org.jellyfin.sdk.api.client.ApiClient
import org.koin.compose.koinInject

/**
 * Knöpfe der Tuner-Tags-Variante in der oberen Leiste: Live TV (Guide), Multiview und Senderliste.
 * Multiview und Senderliste nur, wenn es mehr als eine Senderliste gibt.
 */
@Composable
fun TtToolbarButtons(
	activeButton: MainToolbarActiveButton,
	activeButtonColors: ButtonColors,
) {
	val api = koinInject<ApiClient>()
	val navigationRepository = koinInject<NavigationRepository>()
	val channelLists = koinInject<ChannelLists>()
	val activity = LocalActivity.current
	val selected by channelLists.selected.collectAsState()
	var tags by remember { mutableStateOf<List<String>>(emptyList()) }

	LaunchedEffect(api) {
		tags = channelLists.loadTags(api)
		// gewählte Liste gibt es nicht mehr (Tuner geändert, Benutzer eingeschränkt) -> alle Sender
		if (selected.isNotBlank() && tags.none { it.equals(selected, ignoreCase = true) }) channelLists.select("")
	}

	Button(
		onClick = { if (activeButton != MainToolbarActiveButton.LiveTv) navigationRepository.navigate(Destinations.liveTvGuide) },
		colors = if (activeButton == MainToolbarActiveButton.LiveTv) activeButtonColors else ButtonDefaults.colors(),
		content = { Text(stringResource(R.string.tt_live_tv)) },
	)

	if (tags.size > 1) {
		Button(
			onClick = { if (activeButton != MainToolbarActiveButton.Multiview) navigationRepository.navigate(Destinations.multiview) },
			colors = if (activeButton == MainToolbarActiveButton.Multiview) activeButtonColors else ButtonDefaults.colors(),
			content = { Text(stringResource(R.string.tt_multiview)) },
		)

		val allLabel = stringResource(R.string.tt_all_channels)
		val title = stringResource(R.string.tt_choose_channel_list)
		Button(
			onClick = {
				val context = activity ?: return@Button
				val names = listOf(allLabel) + tags
				val current = if (selected.isBlank()) 0 else tags.indexOfFirst { it.equals(selected, true) } + 1
				AlertDialog.Builder(context)
					.setTitle(title)
					.setSingleChoiceItems(names.toTypedArray(), current) { dialog, which ->
						channelLists.select(if (which == 0) "" else tags[which - 1])
						dialog.dismiss()
					}
					.show()
			},
			content = {
				Text(stringResource(R.string.tt_channel_list_button, selected.ifBlank { allLabel }))
			},
		)
	}
}
