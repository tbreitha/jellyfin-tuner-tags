package org.jellyfin.androidtv.tt

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.ScreensaverLock
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.composable.AsyncImage
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Pluto-Gelb (Hintergrund des Original-Logos). */
val PlutoGelb = Color(0xFFFFF200)
private val Akzent = Color(0xFFF97316)
private val Grau = Color(0xFF9CA3AF)
private val uhr = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

/** Farbverläufe der Kategoriekacheln (wie in der Android-Auto-App, reihum). */
private val KategorieFarben = listOf(
	Color(0xFF2DD4BF) to Color(0xFF047857),
	Color(0xFFF97316) to Color(0xFFC2410C),
	Color(0xFFA855F7) to Color(0xFF6D28D9),
	Color(0xFF38BDF8) to Color(0xFF1D4ED8),
	Color(0xFFF43F5E) to Color(0xFFBE123C),
	Color(0xFFFACC15) to Color(0xFFCA8A04),
	Color(0xFF84CC16) to Color(0xFF3F6212),
	Color(0xFFEC4899) to Color(0xFF9D174D),
)

/** Gerade gespielter Sender: Kategorie (zum Umschalten) und Sender-ID. */
/** Zweimal OK innerhalb dieser Zeit = zum letzten Sender. */
private const val DOUBLE_OK_MS = 400L

private data class PlutoPlaying(val category: String, val channelId: String)

/**
 * Tuner-Tags: Pluto TV – Kategorien links, Sender der Kategorie rechts (Logo, Name, laufende Sendung + Restzeit);
 * OK spielt den Sender im Vollbild. Im Player schalten ▲▼ bzw. Kanal +/- innerhalb der Kategorie, OK blendet die
 * Infos ein, Zurück führt zur Liste. Läuft komplett ohne Jellyfin-Server (Streams direkt von Pluto).
 */
abstract class FastFragment(
	private val provider: TtFastProvider,
	private val button: MainToolbarActiveButton,
) : Fragment() {
	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		PlutoScreen(provider, toolbar = { MainToolbar(button) })
	}
}

class PlutoFragment : FastFragment(TtPluto, MainToolbarActiveButton.Pluto)

/** Tuner-Tags: Samsung TV Plus – gleicher Bildschirm wie Pluto TV. */
class SamsungFragment : FastFragment(TtSamsungTv, MainToolbarActiveButton.Samsung)

/** Tuner-Tags: Rakuten TV – gleicher Bildschirm wie Pluto TV. */
class RakutenFragment : FastFragment(TtRakutenTv, MainToolbarActiveButton.Rakuten)

/**
 * Senderbildschirm eines Angebots. [toolbar] ist die obere Leiste (mit Jellyfin: Hauptleiste; ohne Server: eigene
 * Leiste); [onManage] zeigt unter den Kategorien einen Eintrag „Listen verwalten“ (eigene M3U-Listen).
 */
@Composable
internal fun PlutoScreen(provider: TtFastProvider, toolbar: @Composable () -> Unit, onManage: (() -> Unit)? = null) {
	var channels by remember { mutableStateOf<List<PlutoChannel>?>(null) }
	var failed by remember { mutableStateOf(false) }
	var loadTick by remember { mutableIntStateOf(0) }
	var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
	var playing by remember { mutableStateOf<PlutoPlaying?>(null) }
	// zuletzt gesehener Sender (zweimal OK im Player springt hin und her) und der zuletzt beendete
	var previous by remember { mutableStateOf<PlutoPlaying?>(null) }
	var lastClosed by remember { mutableStateOf<PlutoPlaying?>(null) }
	fun play(next: PlutoPlaying) {
		val before = playing ?: lastClosed
		if (before != null && before.channelId != next.channelId) previous = before
		playing = next
	}
	var selectedCategory by remember { mutableIntStateOf(0) }
	// Sender, auf den nach dem Verlassen des Players der Fokus zurückgeht
	var returnTo by remember { mutableStateOf<String?>(null) }
	// Zurück wurde gerade verarbeitet: Loslassen bzw. doppelt gelieferte Taste (Android 16) nicht als zweites Zurück werten
	var backHandledAt by remember { mutableLongStateOf(0L) }
	var backGuard by remember { mutableStateOf(false) }
	val scope = rememberCoroutineScope()

	// Senderliste + Programm laden; danach alle 2 Stunden nachladen (das Programm reicht 3 Stunden) – auch während
	// ein Pluto-Sender läuft, damit Infoeinblendung und Liste aktuell bleiben
	LaunchedEffect(loadTick) {
		while (true) {
			runCatching { provider.load() }
				.onSuccess { channels = it; failed = false }
				.onFailure { if (channels == null) failed = true }
			delay(provider.reloadMs)
		}
	}
	// Uhr für laufende Sendung / Restzeit
	LaunchedEffect(Unit) {
		while (true) {
			delay(30_000)
			now = System.currentTimeMillis()
		}
	}

	val categories = remember(channels) {
		channels.orEmpty().groupBy { it.category }.map { (name, list) -> name to list }
	}

	fun closePlayer() {
		backHandledAt = SystemClock.uptimeMillis()
		backGuard = true
		returnTo = playing?.channelId
		lastClosed = playing
		playing?.let { p -> categories.indexOfFirst { it.first == p.category }.takeIf { it >= 0 }?.let { selectedCategory = it } }
		playing = null
		now = System.currentTimeMillis()
		scope.launch { delay(700); backGuard = false }
	}

	BackHandler(enabled = playing != null || backGuard) { if (playing != null) closePlayer() }

	Box(
		Modifier
			.fillMaxSize()
			.onPreviewKeyEvent { e ->
				val code = e.nativeKeyEvent.keyCode
				// Loslassen von Zurück nach dem Schließen des Players schlucken (sonst verlässt es auch die Liste)
				(code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BUTTON_B) &&
					playing == null && SystemClock.uptimeMillis() - backHandledAt < 700
			}
	) {
		val p = playing
		if (p == null) {
			Column(Modifier.fillMaxSize()) {
				toolbar()
				val list = channels
				when {
					list == null && failed -> Column(
						Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
					) {
						Text(stringResource(R.string.tt_fast_error, provider.title), color = Color.White, fontSize = 20.sp)
						Spacer(Modifier.height(16.dp))
						val retry = remember { FocusRequester() }
						Button(onClick = { failed = false; loadTick++ }, modifier = Modifier.focusRequester(retry)) {
							Text(stringResource(R.string.tt_pluto_retry))
						}
						LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
					}
					list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
						Text(stringResource(R.string.tt_fast_loading, provider.title), color = Grau, fontSize = 20.sp)
					}
					else -> PlutoBrowser(
						categories = categories,
						now = now,
						selectedCategory = selectedCategory.coerceIn(0, (categories.size - 1).coerceAtLeast(0)),
						onSelectCategory = { selectedCategory = it },
						returnTo = returnTo,
						onReturned = { returnTo = null },
						onPlay = { category, channel -> play(PlutoPlaying(category, channel.id)) },
						onManage = onManage,
					)
				}
			}
		} else {
			val inCategory = categories.firstOrNull { it.first == p.category }?.second.orEmpty()
			PlutoPlayer(
				provider = provider,
				channels = inCategory,
				channelId = p.channelId,
				onSwitch = { id -> play(p.copy(channelId = id)) },
				onPrevious = { previous?.takeIf { prev -> categories.any { it.first == prev.category } }?.let { play(it) } },
				onExit = { closePlayer() },
			)
		}
	}
}

/** Element einer Lazy-Liste fokussieren (vorher hinscrollen, bis es komponiert ist). */
private suspend fun focusItem(state: LazyListState, requesters: List<FocusRequester>, index: Int) {
	if (index !in requesters.indices) return
	if (state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem((index - 2).coerceAtLeast(0))
	repeat(10) {
		withFrameNanos { }
		val r = runCatching { requesters[index].requestFocus() }
		if (r.isSuccess && r.getOrNull() != false) return
	}
}

@Composable
private fun PlutoBrowser(
	categories: List<Pair<String, List<PlutoChannel>>>,
	now: Long,
	selectedCategory: Int,
	onSelectCategory: (Int) -> Unit,
	returnTo: String?,
	onReturned: () -> Unit,
	onPlay: (String, PlutoChannel) -> Unit,
	onManage: (() -> Unit)? = null,
) {
	val scope = rememberCoroutineScope()
	val catState = rememberLazyListState()
	val chState = rememberLazyListState()
	val catRequesters = remember(categories.size) { List(categories.size) { FocusRequester() } }
	val channels = categories.getOrNull(selectedCategory)?.second.orEmpty()
	val chRequesters = remember(channels.size, selectedCategory) { List(channels.size) { FocusRequester() } }
	var focusedChannel by remember(selectedCategory) { mutableIntStateOf(0) }

	// Anfangsfokus: zurück aus dem Player auf den zuletzt gespielten Sender, sonst auf die gewählte Kategorie
	LaunchedEffect(Unit) {
		val back = returnTo?.let { id -> channels.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
		if (back != null) {
			focusedChannel = back
			focusItem(chState, chRequesters, back)
			onReturned()
		} else focusItem(catState, catRequesters, selectedCategory)
	}

	Column(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, bottom = 16.dp)) {
		Row(Modifier.weight(1f)) {
			// Kategorien
			LazyColumn(
				state = catState,
				modifier = Modifier.width(330.dp).fillMaxHeight(),
				contentPadding = PaddingValues(vertical = 8.dp),
				verticalArrangement = Arrangement.spacedBy(6.dp),
			) {
				itemsIndexed(categories, key = { _, c -> c.first }) { index, (name, list) ->
					var focused by remember { mutableStateOf(false) }
					val (c1, c2) = KategorieFarben[index % KategorieFarben.size]
					Row(
						Modifier
							.fillMaxWidth()
							.focusRequester(catRequesters[index])
							.onFocusChanged { focused = it.isFocused; if (it.isFocused) onSelectCategory(index) }
							.onPreviewKeyEvent { e ->
								if (e.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(e.nativeKeyEvent.keyCode)) {
									if (e.type == KeyEventType.KeyDown) scope.launch {
										focusItem(chState, chRequesters, focusedChannel.coerceIn(0, (channels.size - 1).coerceAtLeast(0)))
									}
									true
								} else false
							}
							.background(
								when {
									focused -> Color(0xFF374151)
									index == selectedCategory -> Color(0xFF1F2937)
									else -> Color.Transparent
								},
								RoundedCornerShape(10.dp),
							)
							.border(if (focused) 2.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(10.dp))
							.focusable()
							.padding(horizontal = 10.dp, vertical = 8.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						Box(
							Modifier.size(44.dp).background(Brush.linearGradient(listOf(c1, c2)), RoundedCornerShape(10.dp)),
							contentAlignment = Alignment.Center,
						) {
							Image(
								painterResource(TtPluto.categoryIcon(name)), null,
								modifier = Modifier.size(28.dp), colorFilter = ColorFilter.tint(Color.White),
							)
						}
						Spacer(Modifier.width(12.dp))
						Column(Modifier.weight(1f)) {
							Text(name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
							Text(stringResource(R.string.tt_pluto_channel_count, list.size), color = Grau, fontSize = 13.sp)
						}
					}
				}
				// eigene Listen: Verwalten als letzter Eintrag der Kategorien
				if (onManage != null) item(key = "_manage") {
					var focused by remember { mutableStateOf(false) }
					Row(
						Modifier
							.fillMaxWidth()
							.onFocusChanged { focused = it.isFocused }
							.onPreviewKeyEvent { e ->
								if (isOk(e.nativeKeyEvent.keyCode)) { if (e.type == KeyEventType.KeyUp) onManage(); true } else false
							}
							.background(if (focused) Color(0xFF374151) else Color.Transparent, RoundedCornerShape(10.dp))
							.border(if (focused) 2.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(10.dp))
							.focusable()
							.padding(horizontal = 10.dp, vertical = 12.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						Text("⚙", color = Color.White, fontSize = 22.sp, modifier = Modifier.width(44.dp))
						Spacer(Modifier.width(12.dp))
						Text(stringResource(R.string.tt_m3u_manage), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
					}
				}
			}

			Spacer(Modifier.width(24.dp))

			// Sender der Kategorie
			LazyColumn(
				state = chState,
				modifier = Modifier.weight(1f).fillMaxHeight(),
				contentPadding = PaddingValues(vertical = 8.dp),
				verticalArrangement = Arrangement.spacedBy(6.dp),
			) {
				itemsIndexed(channels, key = { _, c -> c.id }) { index, channel ->
					var focused by remember { mutableStateOf(false) }
					Row(
						Modifier
							.fillMaxWidth()
							.focusRequester(chRequesters.getOrElse(index) { FocusRequester() })
							.onFocusChanged { focused = it.isFocused; if (it.isFocused) focusedChannel = index }
							.onPreviewKeyEvent { e ->
								val code = e.nativeKeyEvent.keyCode
								when {
									code == KeyEvent.KEYCODE_DPAD_LEFT -> {
										if (e.type == KeyEventType.KeyDown) scope.launch { focusItem(catState, catRequesters, selectedCategory) }
										true
									}
									isOk(code) -> {
										if (e.type == KeyEventType.KeyUp) categories.getOrNull(selectedCategory)?.let { onPlay(it.first, channel) }
										true
									}
									else -> false
								}
							}
							.background(if (focused) Color(0xFF374151) else Color(0xFF111827), RoundedCornerShape(10.dp))
							.border(if (focused) 2.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(10.dp))
							.focusable()
							.padding(10.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						ChannelRow(channel, now)
					}
				}
			}
		}
		Text(stringResource(R.string.tt_pluto_list_hint), color = Grau, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
	}
}

private fun isOk(code: Int) =
	code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER

@Composable
private fun ChannelLogo(channel: PlutoChannel, width: Int) {
	Box(
		Modifier.width(width.dp).height((width * 9 / 16).dp).background(Color(0xFF1F2937), RoundedCornerShape(8.dp)).padding(6.dp),
		contentAlignment = Alignment.Center,
	) {
		if (channel.logo != null) AsyncImage(modifier = Modifier.fillMaxSize(), url = channel.logo, aspectRatio = 16f / 9f)
		else Text(channel.name.take(2), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
	}
}

/** Restzeit „noch 37 Min.“ bzw. „noch 1:05 Std.“. */
@Composable
private fun remaining(p: PlutoProgramme, now: Long): String {
	val min = ((p.stop - now + 59_999) / 60_000).toInt().coerceAtLeast(0)
	return if (min < 60) stringResource(R.string.tt_pluto_remaining_min, min)
	else stringResource(R.string.tt_pluto_remaining_hours, min / 60, min % 60)
}

private fun time(ms: Long) = uhr.format(Instant.ofEpochMilli(ms))

@Composable
private fun RowScope.ChannelRow(channel: PlutoChannel, now: Long) {
	val (current, next) = channel.nowNext(now)
	ChannelLogo(channel, 112)
	Spacer(Modifier.width(14.dp))
	Column(Modifier.weight(1f)) {
		Text(
			if (channel.number > 0) "${channel.number}  ${channel.name}" else channel.name,
			color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
		)
		if (current != null) {
			Text(
				"${time(current.start)}–${time(current.stop)}  ${current.title} · ${remaining(current, now)}",
				color = Color(0xFFE5E7EB), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
			)
			Progress(current, now, Modifier.padding(top = 4.dp).width(260.dp))
		} else {
			Text(stringResource(R.string.tt_pluto_no_programme), color = Grau, fontSize = 15.sp)
		}
		if (next != null) Text(
			stringResource(R.string.tt_pluto_next, time(next.start), next.title),
			color = Grau, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
		)
	}
}

@Composable
private fun Progress(p: PlutoProgramme, now: Long, modifier: Modifier = Modifier) {
	val f = ((now - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)
	Box(modifier.height(4.dp).background(Color(0xFF374151), RoundedCornerShape(2.dp))) {
		Box(Modifier.fillMaxWidth(f).height(4.dp).background(Akzent, RoundedCornerShape(2.dp)))
	}
}

@OptIn(UnstableApi::class)
@Composable
private fun PlutoPlayer(
	provider: TtFastProvider,
	channels: List<PlutoChannel>,
	channelId: String,
	onSwitch: (String) -> Unit,
	onPrevious: () -> Unit,
	onExit: () -> Unit,
) {
	val context = LocalContext.current
	val playerScope = rememberCoroutineScope()
	// zweimal OK schnell hintereinander = letzter Sender; einfaches OK erst nach kurzer Wartezeit (Info ein/aus)
	var lastOk by remember { mutableLongStateOf(0L) }
	var pendingInfo by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
	val lifecycleOwner = LocalLifecycleOwner.current
	val focus = remember { FocusRequester() }
	var status by remember { mutableStateOf("") }
	var infoTick by remember { mutableIntStateOf(0) }
	var showInfo by remember { mutableStateOf(true) }
	var restartTick by remember { mutableIntStateOf(0) }
	var retries by remember { mutableIntStateOf(0) }
	var freshSession by remember { mutableStateOf(false) }
	var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
	// Senderleiste links über dem laufenden Bild (◀), wie im Jellyfin-Live-TV-Player
	var panelOpen by remember { mutableStateOf(false) }
	val loadingText = stringResource(R.string.tt_multiview_loading)
	val errorText = stringResource(R.string.tt_multiview_error)
	val channel = channels.firstOrNull { it.id == channelId }

	val player = remember {
		// Pluto liefert HLS mit AES-128; Weiterleitungen zwischen den CDNs zulassen
		val http = DefaultHttpDataSource.Factory().setUserAgent(provider.userAgent).setAllowCrossProtocolRedirects(true)
		ExoPlayer.Builder(context)
			.setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(http))
			.build()
			.apply {
				setAudioAttributes(AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA)
					.setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
				playWhenReady = true
			}
	}

	DisposableEffect(player) {
		val listener = object : Player.Listener {
			override fun onPlayerError(error: PlaybackException) {
				// erst neu versuchen (z. B. Sitzung abgelaufen, aus dem Live-Fenster gefallen), dann melden
				if (retries < 2) {
					retries++
					freshSession = true
					restartTick++
				} else status = errorText
			}
			override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) { status = ""; retries = 0 } }
		}
		player.addListener(listener)
		onDispose { player.removeListener(listener); player.release() }
	}

	// App im Hintergrund: Stream anhalten; zurück im Vordergrund neu öffnen
	DisposableEffect(lifecycleOwner) {
		var stopped = false
		val observer = LifecycleEventObserver { _, event ->
			when (event) {
				Lifecycle.Event.ON_STOP -> { stopped = true; player.stop() }
				Lifecycle.Event.ON_START -> if (stopped) { stopped = false; restartTick++ }
				else -> Unit
			}
		}
		lifecycleOwner.lifecycle.addObserver(observer)
		onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
	}

	ScreensaverLock(enabled = true)

	// Sender öffnen (Stream-Adresse erst jetzt mit gültiger Sitzung bauen)
	LaunchedEffect(channelId, restartTick) {
		status = loadingText
		runCatching {
			if (freshSession) { freshSession = false; provider.invalidateSession() }
			val url = provider.streamUrl(channelId)
			player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(provider.mimeType(url)).build())
			player.prepare()
			player.play()
		}.onFailure { status = errorText }
	}

	// Infoeinblendung beim Umschalten / auf OK, nach 6 s wieder aus
	LaunchedEffect(channelId) { retries = 0; showInfo = true; infoTick++ }
	LaunchedEffect(infoTick) {
		now = System.currentTimeMillis()
		if (showInfo) { delay(6000); showInfo = false }
	}

	LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

	fun switch(step: Int) {
		if (channels.isEmpty()) return
		val i = channels.indexOfFirst { it.id == channelId }.coerceAtLeast(0)
		onSwitch(channels[(i + step + channels.size) % channels.size].id)
	}

	Box(
		Modifier
			.fillMaxSize()
			.background(Color.Black)
			.focusRequester(focus)
			.onPreviewKeyEvent { e ->
				// Senderleiste offen: Tasten gehören ihr
				if (panelOpen) return@onPreviewKeyEvent false
				val down = e.type == KeyEventType.KeyDown
				when (e.nativeKeyEvent.keyCode) {
					// ◀ = Senderleiste mit Programm (▶ in der Leiste), Bild läuft weiter
					KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) { showInfo = false; panelOpen = true }; true }
					// ▲ / Kanal + = nächster Sender der Kategorie (wie im Live-TV-Player), ▼ / Kanal − = vorheriger
					KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { if (down) switch(1); true }
					KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (down) switch(-1); true }
					KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_INFO -> {
						if (!down) {
							val t = SystemClock.uptimeMillis()
							if (t - lastOk < DOUBLE_OK_MS) {
								pendingInfo?.cancel()
								lastOk = 0L
								onPrevious()
							} else {
								lastOk = t
								pendingInfo = playerScope.launch { delay(DOUBLE_OK_MS); showInfo = !showInfo; infoTick++ }
							}
						}
						true
					}
					// Zurück beim Drücken auswerten (Loslassen schluckt die Liste)
					KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> { if (down) onExit(); true }
					KeyEvent.KEYCODE_DPAD_RIGHT -> true
					else -> false
				}
			}
			.focusable()
	) {
		AndroidView(
			factory = { ctx ->
				PlayerView(ctx).apply {
					useController = false
					resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
					keepScreenOn = true
					isFocusable = false
					this.player = player
				}
			},
			modifier = Modifier.fillMaxSize(),
		)

		if (status.isNotEmpty()) Text(
			status,
			modifier = Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
			color = Color(0xFFE5E7EB), fontSize = 20.sp,
		)

		if (showInfo && channel != null && !panelOpen) PlayerInfo(provider, channel, now, Modifier.align(Alignment.BottomCenter))

		if (panelOpen) FastChannelPanel(
			title = channel?.category ?: provider.title,
			channels = channels,
			current = channelId,
			onPick = { id ->
				panelOpen = false
				runCatching { focus.requestFocus() }
				if (id != channelId) onSwitch(id) else { showInfo = true; infoTick++ }
			},
			onClose = { panelOpen = false; runCatching { focus.requestFocus() } },
			onExit = { panelOpen = false; onExit() },
		)
	}
}

/** Infoeinblendung im Player: Logo, Sender, laufende Sendung mit Restzeit und Fortschritt, nächste Sendung. */
@Composable
private fun PlayerInfo(provider: TtFastProvider, channel: PlutoChannel, now: Long, modifier: Modifier) {
	val (current, next) = channel.nowNext(now)
	Column(
		modifier
			.fillMaxWidth()
			.padding(horizontal = 48.dp, vertical = 20.dp)
			.background(Color(0xD9111827), RoundedCornerShape(14.dp))
			.padding(18.dp)
	) {
		Row(verticalAlignment = Alignment.CenterVertically) {
			ChannelLogo(channel, 150)
			Spacer(Modifier.width(18.dp))
			Column(Modifier.weight(1f)) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					Text(
						if (channel.number > 0) "${channel.number}  ${channel.name}" else channel.name,
						color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
						modifier = Modifier.weight(1f, fill = false),
					)
					Spacer(Modifier.width(12.dp))
					Box(Modifier.background(provider.logoBackground, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 3.dp)) {
						Image(painterResource(provider.logo), null, modifier = Modifier.height(provider.logoHeight.dp).width(provider.logoWidth.dp))
					}
					Spacer(Modifier.width(8.dp))
					Text(channel.category, color = Grau, fontSize = 15.sp, maxLines = 1)
				}
				if (current != null) {
					Text(
						"${time(current.start)}–${time(current.stop)}  ${current.title}",
						color = Color(0xFFE5E7EB), fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
					)
					current.subtitle?.let { Text(it, color = Grau, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
					Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
						Progress(current, now, Modifier.width(320.dp))
						Spacer(Modifier.width(10.dp))
						Text(remaining(current, now), color = Grau, fontSize = 14.sp)
					}
				} else Text(stringResource(R.string.tt_pluto_no_programme), color = Grau, fontSize = 17.sp)
				if (next != null) Text(
					stringResource(R.string.tt_pluto_next, time(next.start), next.title),
					color = Grau, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
				)
			}
		}
		Text(stringResource(R.string.tt_pluto_player_hint), color = Color(0xFF6B7280), fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
	}
}
