package org.jellyfin.androidtv.tt

import android.app.AlertDialog
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
 * Knöpfe der Tuner-Tags-Variante in der oberen Leiste: Live TV (Guide), Multiview und Pluto TV.
 * Multiview nur, wenn es mehr als eine Senderliste gibt; Pluto TV immer.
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
		onClick = { if (activeButton != MainToolbarActiveButton.LiveTv) navigationRepository.navigate(Destinations.ttChannels()) },
		colors = if (activeButton == MainToolbarActiveButton.LiveTv) activeButtonColors else ButtonDefaults.colors(),
		content = { TtToolbarLabel(R.drawable.ic_tt_bar_tv, BAR_LIVE_TV, stringResource(R.string.tt_live_tv)) },
	)

	if (tags.size > 1) {
		Button(
			onClick = { if (activeButton != MainToolbarActiveButton.Multiview) navigationRepository.navigate(Destinations.multiview) },
			colors = if (activeButton == MainToolbarActiveButton.Multiview) activeButtonColors else ButtonDefaults.colors(),
			content = { TtToolbarLabel(R.drawable.ic_tt_bar_grid_view, BAR_MULTIVIEW, stringResource(R.string.tt_multiview)) },
		)
	}

	// Pluto TV (direkt von Pluto, ohne Jellyfin-Server) – immer da; kleines Original-Logo auf Pluto-Gelb
	Button(
		onClick = { if (activeButton != MainToolbarActiveButton.Pluto) navigationRepository.navigate(Destinations.pluto) },
		colors = if (activeButton == MainToolbarActiveButton.Pluto) activeButtonColors else ButtonDefaults.colors(),
		content = {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Box(Modifier.background(PlutoGelb, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 2.dp)) {
					Image(painterResource(R.drawable.ic_tt_pluto_logo), null, modifier = Modifier.height(14.dp).width(18.dp))
				}
				Spacer(Modifier.width(8.dp))
				Text(stringResource(R.string.tt_pluto))
			}
		},
	)
}

// Farbverläufe der kleinen Symbol-Kacheln (wie die Kacheln der Android-Auto-Übersicht)
val BAR_HOME = Color(0xFF60A5FA) to Color(0xFF1D4ED8)
val BAR_SEARCH = Color(0xFF2DD4BF) to Color(0xFF047857)
val BAR_LIVE_TV = Color(0xFFFB923C) to Color(0xFFC2410C)
val BAR_MULTIVIEW = Color(0xFFAA5CC3) to Color(0xFF00A4DC)

/** Knopfinhalt der oberen Leiste: kleines weißes Symbol auf farbiger Kachel (so groß wie das Pluto-Logo) und Text. */
@Composable
fun TtToolbarLabel(icon: Int, colors: Pair<Color, Color>, text: String) {
	Row(verticalAlignment = Alignment.CenterVertically) {
		Box(
			Modifier
				.background(Brush.linearGradient(listOf(colors.first, colors.second)), RoundedCornerShape(4.dp))
				.padding(horizontal = 6.dp, vertical = 2.dp),
		) {
			Image(painterResource(icon), null, modifier = Modifier.size(14.dp), colorFilter = ColorFilter.tint(Color.White))
		}
		Spacer(Modifier.width(8.dp))
		Text(text)
	}
}
