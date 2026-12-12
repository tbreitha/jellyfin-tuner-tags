package org.jellyfin.androidtv.tt

import androidx.compose.foundation.layout.Column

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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.delay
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
 * Knöpfe der Tuner-Tags-Variante in der oberen Leiste: Live TV (Guide), Multiview, Pluto TV, Samsung TV Plus, Rakuten TV.
 * Multiview nur, wenn es mehr als eine Senderliste gibt; die kostenlosen Angebote immer.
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

	TtBarButton(activeButton == MainToolbarActiveButton.LiveTv, activeButtonColors, stringResource(R.string.tt_live_tv),
		{ navigationRepository.navigate(Destinations.ttChannels()) }) { TtBarTile(R.drawable.ic_tt_bar_tv, BAR_LIVE_TV) }

	if (tags.size > 1) {
		TtBarButton(activeButton == MainToolbarActiveButton.Multiview, activeButtonColors, stringResource(R.string.tt_multiview),
			{ navigationRepository.navigate(Destinations.multiview) }) { TtBarTile(R.drawable.ic_tt_bar_grid_view, BAR_MULTIVIEW) }
	}

	// eigene TV-Listen (M3U, reiner IPTV-Player) an erster Stelle; beim App-Start bekommt dieser Knopf den Fokus
	val m3uFocus = remember { FocusRequester() }
	FastButton(TtM3uTv, MainToolbarActiveButton.M3u, activeButton, activeButtonColors, Modifier.focusRequester(m3uFocus)) {
		navigationRepository.navigate(Destinations.m3u)
	}
	if (activeButton == MainToolbarActiveButton.Home && TtStartFocus.pending) LaunchedEffect(Unit) {
		// die Leanback-Reihen der Startseite holen sich beim Laden den Fokus selbst – kurz nachfassen
		repeat(8) {
			runCatching { m3uFocus.requestFocus() }
			delay(250)
		}
		TtStartFocus.pending = false
	}

	// kostenlose Senderangebote (direkt vom Anbieter, ohne Jellyfin-Server) – immer da; Original-Logo auf Markenfarbe
	FastButton(TtPluto, MainToolbarActiveButton.Pluto, activeButton, activeButtonColors) { navigationRepository.navigate(Destinations.pluto) }
	FastButton(TtSamsungTv, MainToolbarActiveButton.Samsung, activeButton, activeButtonColors) { navigationRepository.navigate(Destinations.samsung) }
	FastButton(TtRakutenTv, MainToolbarActiveButton.Rakuten, activeButton, activeButtonColors) { navigationRepository.navigate(Destinations.rakuten) }
}

/** Knopf eines Angebots in der Leiste ohne Jellyfin-Server ([TtFreeTvActivity]). */
@Composable
fun FreeTvButton(provider: TtFastProvider, active: Boolean, activeButtonColors: ButtonColors, open: () -> Unit) {
	TtBarButton(active, activeButtonColors, provider.title, open) {
		Box(Modifier.size(TILE_W, TILE_H).background(provider.logoBackground, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
			Image(painterResource(provider.barLogo), null, modifier = Modifier.height(provider.barLogoHeight.dp).width(provider.barLogoWidth.dp))
		}
	}
}

@Composable
private fun FastButton(
	provider: TtFastProvider,
	button: MainToolbarActiveButton,
	activeButton: MainToolbarActiveButton,
	activeButtonColors: ButtonColors,
	modifier: Modifier = Modifier,
	open: () -> Unit,
) {
	TtBarButton(activeButton == button, activeButtonColors, provider.title, open, modifier) {
		Box(Modifier.size(TILE_W, TILE_H).background(provider.logoBackground, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
			Image(painterResource(provider.barLogo), null, modifier = Modifier.height(provider.barLogoHeight.dp).width(provider.barLogoWidth.dp))
		}
	}
}

/**
 * Knopf der oberen Leiste: nur Symbol bzw. Logo – der Name erscheint erst, wenn der Knopf markiert ist (so passen alle
 * Knöpfe in die Leiste). Schmaler Rand, solange nur das Symbol zu sehen ist.
 */
@Composable
fun TtBarButton(
	active: Boolean,
	activeButtonColors: ButtonColors,
	title: String,
	open: () -> Unit,
	modifier: Modifier = Modifier,
	icon: @Composable () -> Unit,
) {
	var focused by remember { mutableStateOf(false) }
	Button(
		onClick = { if (!active) open() },
		// ohne Markierung kein grauer Rand um die Kachel – nur die Kachel selbst; markiert wie gewohnt mit Namen
		colors = ButtonDefaults.colors(containerColor = Color.Transparent),
		modifier = modifier.onFocusChanged { focused = it.hasFocus || it.isFocused },
		// Leiste ist höchstens ~41 dp hoch: kein senkrechter Innenabstand, oben und unten je 4 dp (unten für den Strich)
		contentPadding = PaddingValues(horizontal = if (focused) 12.dp else 0.dp, vertical = 0.dp),
		// ohne Markierung Form der Kachel (runde Pille würde ihre Ecken anschneiden)
		shape = if (focused) ButtonDefaults.Shape else RoundedCornerShape(6.dp),
		content = {
			Row(verticalAlignment = Alignment.CenterVertically) {
				// gerade offenes Angebot: schmaler oranger Strich unter der Kachel
				// oben gleich viel Platz wie unten (Abstand + Strich), damit die Kachel im grauen Kasten mittig sitzt
				Column(horizontalAlignment = Alignment.CenterHorizontally) {
					Spacer(Modifier.height(4.dp))
					icon()
					Spacer(Modifier.height(1.dp))
					Box(Modifier.width(TILE_W - 16.dp).height(3.dp).background(if (active) AKTIV else Color.Transparent, RoundedCornerShape(2.dp)))
				}
				if (focused) {
					Spacer(Modifier.width(8.dp))
					Text(title)
				}
			}
		},
	)
}

/** Fokus beim App-Start einmal auf „TV-Listen“ (danach wieder wie gewohnt auf den Reihen der Startseite). */
object TtStartFocus {
	@Volatile var pending = true
}

/** Markierung des gerade offenen Angebots. */
private val AKTIV = Color(0xFFF97316)

/** Einheitliche Kachelgröße aller Knöpfe der Leiste (Symbole und Logos). */
private val TILE_W = 66.dp
private val TILE_H = 32.dp

/** Weißes Symbol auf farbiger Kachel (Startseite, Suche, Live TV, Multiview). */
@Composable
fun TtBarTile(icon: Int, colors: Pair<Color, Color>) {
	Box(
		Modifier
			.size(TILE_W, TILE_H)
			.background(Brush.linearGradient(listOf(colors.first, colors.second)), RoundedCornerShape(6.dp)),
		contentAlignment = Alignment.Center,
	) {
		Image(painterResource(icon), null, modifier = Modifier.size(22.dp), colorFilter = ColorFilter.tint(Color.White))
	}
}

// Farbverläufe der kleinen Symbol-Kacheln (wie die Kacheln der Android-Auto-Übersicht)
val BAR_HOME = Color(0xFF60A5FA) to Color(0xFF1D4ED8)
val BAR_SEARCH = Color(0xFF2DD4BF) to Color(0xFF047857)
val BAR_LIVE_TV = Color(0xFFFB923C) to Color(0xFFC2410C)
val BAR_MULTIVIEW = Color(0xFFAA5CC3) to Color(0xFF00A4DC)
