package org.jellyfin.androidtv.tt

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.AsyncImage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val Akzent = Color(0xFFF97316)
private val Hell = Color(0xFFBFC5CE)
private val uhr = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

/** Nach so langer Zeit ohne Taste blendet sich die Leiste selbst aus (wie im Jellyfin-Player). */
private const val AUTO_HIDE_MS = 30_000L

/**
 * Senderleiste über dem laufenden Bild der Angebote ohne Jellyfin (TV-Listen, Pluto, Samsung, Rakuten) – Bedienung
 * wie im Jellyfin-Live-TV-Player: ◀ öffnet sie, ▲▼ wählt, OK schaltet um und blendet aus, ◀ schließt,
 * ▶ zeigt rechts daneben das Programm des markierten Senders (◀/Zurück wieder zur Liste), Zurück beendet die
 * Wiedergabe (zur Senderübersicht).
 */
@Composable
internal fun FastChannelPanel(
	title: String,
	channels: List<PlutoChannel>,
	current: String,
	onPick: (String) -> Unit,
	onClose: () -> Unit,
	onExit: () -> Unit,
) {
	val scope = rememberCoroutineScope()
	val listState = rememberLazyListState()
	val requesters = remember(channels) { List(channels.size) { FocusRequester() } }
	var focusedIndex by remember { mutableIntStateOf(channels.indexOfFirst { it.id == current }.coerceAtLeast(0)) }
	var epg by remember { mutableStateOf<PlutoChannel?>(null) }
	val epgFocus = remember { FocusRequester() }
	// Sendungsdetails (OK im Programm): ganzer Text über der Programmspalte
	var detail by remember { mutableStateOf<PlutoProgramme?>(null) }
	val detailScroll = rememberScrollState()
	var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
	val now = remember(lastKey) { System.currentTimeMillis() }

	suspend fun focus(index: Int) {
		if (index !in requesters.indices) return
		if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem((index - 3).coerceAtLeast(0))
		repeat(20) {
			withFrameNanos { }
			val r = runCatching { requesters[index].requestFocus() }
			if (r.isSuccess && r.getOrNull() != false) return
		}
	}

	// beim Öffnen auf den laufenden Sender
	LaunchedEffect(Unit) { focus(focusedIndex) }
	// selbst ausblenden, wenn eine Weile nichts gedrückt wird
	LaunchedEffect(lastKey) { delay(AUTO_HIDE_MS); onClose() }

	fun openEpg() {
		epg = channels.getOrNull(focusedIndex) ?: return
		scope.launch {
			repeat(20) {
				withFrameNanos { }
				val r = runCatching { epgFocus.requestFocus() }
				if (r.isSuccess && r.getOrNull() != false) return@launch
			}
		}
	}

	fun closeEpg() {
		detail = null
		epg = null
		scope.launch { focus(focusedIndex) }
	}

	BoxWithConstraints(Modifier.fillMaxSize()) {
		val epgWidth = min(560.dp, maxWidth - 620.dp).coerceAtLeast(300.dp)
		val epgOpen = epg != null
		Box(
			Modifier
				.fillMaxHeight()
				.width(if (epgOpen) 600.dp + epgWidth else 600.dp)
				.background(
					if (epgOpen) Brush.horizontalGradient(listOf(Color(0xE6000000), Color(0xD9000000), Color(0xB3000000)))
					else Brush.horizontalGradient(listOf(Color(0xD9000000), Color(0xA6000000), Color(0x00000000)))
				)
				.onPreviewKeyEvent { e ->
					lastKey = System.currentTimeMillis()
					val down = e.type == KeyEventType.KeyDown
					val d = detail
					// Details offen: ▲▼ blättern, OK schaltet um (laufende Sendung), ◀/Zurück schließt
					if (d != null) {
						when (e.nativeKeyEvent.keyCode) {
							KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_DPAD_LEFT ->
								if (down) detail = null
							KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_DOWN ->
								if (down) scope.launch { detailScroll.animateScrollTo((detailScroll.value - 300).coerceAtLeast(0)) }
							KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_UP ->
								if (down) scope.launch { detailScroll.animateScrollTo(detailScroll.value + 300) }
							KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
								if (!down && d.start <= System.currentTimeMillis()) epg?.let { onPick(it.id) }
						}
						return@onPreviewKeyEvent true
					}
					when (e.nativeKeyEvent.keyCode) {
						// im Programm: zurück zur Liste; sonst Wiedergabe beenden (beim Drücken, Loslassen schlucken)
						KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE -> {
							if (down) { if (epg != null) closeEpg() else onExit() }
							true
						}
						KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down && epg == null) openEpg(); true }
						KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) { if (epg != null) closeEpg() else onClose() }; true }
						// Kanal +/- bzw. Bild auf/ab: seitenweise blättern
						KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN -> {
							if (down && epg == null && channels.isNotEmpty()) {
								val page = (listState.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(1)
								val forward = e.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_CHANNEL_UP || e.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_PAGE_DOWN
								val target = (focusedIndex + if (forward) page else -page).coerceIn(0, channels.lastIndex)
								scope.launch { listState.scrollToItem((target - 3).coerceAtLeast(0)); focus(target) }
							}
							true
						}
						else -> false
					}
				}
		) {
			// Senderliste
			Column(Modifier.fillMaxHeight().width(520.dp).padding(start = 32.dp, top = 28.dp, bottom = 20.dp, end = 12.dp)) {
				Text(title, fontSize = 20.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
				Text(stringResource(R.string.tt_live_panel_hint), fontSize = 13.sp, color = Hell)
				Spacer(Modifier.height(10.dp))
				LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
					itemsIndexed(channels, key = { _, c -> c.id }) { index, c ->
						var focused by remember { mutableStateOf(false) }
						val playing = c.id == current
						Row(
							Modifier
								.fillMaxWidth()
								.focusRequester(requesters[index])
								.onFocusChanged { focused = it.isFocused; if (it.isFocused) focusedIndex = index }
								.background(
									when {
										focused -> Color(0x99F97316)
										// Sender, dessen Programm rechts offen ist
										c.id == epg?.id -> Color(0x66F97316)
										playing -> Color(0x40FFFFFF)
										else -> Color.Transparent
									},
									RoundedCornerShape(8.dp),
								)
								.border(if (focused) 2.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(8.dp))
								.onPreviewKeyEvent { e ->
									val code = e.nativeKeyEvent.keyCode
									if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
										if (e.type == KeyEventType.KeyUp) onPick(c.id)
										true
									} else false
								}
								.focusable()
								.padding(horizontal = 8.dp, vertical = 6.dp),
							verticalAlignment = Alignment.CenterVertically,
						) {
							Line(c, now)
						}
					}
				}
			}
			// Programm des markierten Senders
			epg?.let { ch ->
				Programme(
					channel = ch,
					now = now,
					focus = epgFocus,
					onOpen = { p -> detail = p; scope.launch { detailScroll.scrollTo(0) } },
					modifier = Modifier.padding(start = 600.dp).width(epgWidth).fillMaxHeight(),
				)
				// Details liegen über der Programmspalte (die Spalte bleibt, damit der Fokus dort bleibt)
				detail?.let { p -> Detail(ch, p, now, detailScroll, Modifier.padding(start = 600.dp).width(epgWidth).fillMaxHeight()) }
			}
		}
	}
}

/** Zeile der Senderliste: Logo, Nummer/Name, laufende Sendung mit Fortschritt, danach. */
@Composable
private fun RowScope.Line(c: PlutoChannel, now: Long) {
	val (current, next) = c.nowNext(now)
	Box(
		Modifier.width(72.dp).height(42.dp).background(Color(0x33FFFFFF), RoundedCornerShape(6.dp)).padding(4.dp),
		contentAlignment = Alignment.Center,
	) {
		if (c.logo != null) AsyncImage(modifier = Modifier.fillMaxSize(), url = c.logo, aspectRatio = 16f / 9f)
		else Text(c.name.take(2), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
	}
	Spacer(Modifier.width(10.dp))
	Column(Modifier.weight(1f)) {
		Text(
			if (c.number > 0) "${c.number}  ${c.name}" else c.name,
			fontSize = 16.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
		)
		if (current != null) {
			Text(current.title, fontSize = 14.sp, color = Color(0xFFE5E7EB), maxLines = 1, overflow = TextOverflow.Ellipsis)
			Bar(current, now, Modifier.padding(top = 3.dp).fillMaxWidth())
		}
		if (next != null) Text(
			stringResource(R.string.tt_pluto_next, uhr.format(Instant.ofEpochMilli(next.start)), next.title),
			fontSize = 12.sp, color = Hell, maxLines = 1, overflow = TextOverflow.Ellipsis,
		)
	}
}

@Composable
private fun Bar(p: PlutoProgramme, now: Long, modifier: Modifier) {
	val f = ((now - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)
	Box(modifier.height(3.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
		Box(Modifier.fillMaxWidth(f).height(3.dp).background(Akzent, RoundedCornerShape(2.dp)))
	}
}

/** Programm rechts neben der Liste: laufende und kommende Sendungen; die markierte zeigt ihre Beschreibung. */
@Composable
private fun Programme(channel: PlutoChannel, now: Long, focus: FocusRequester, onOpen: (PlutoProgramme) -> Unit, modifier: Modifier) {
	val programmes = remember(channel, now) { channel.programmes.filter { it.stop > now } }
	Column(modifier.padding(top = 28.dp, bottom = 20.dp, end = 28.dp)) {
		Text(
			if (channel.number > 0) "${channel.number}  ${channel.name}" else channel.name,
			fontSize = 20.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
		)
		Text(stringResource(R.string.tt_live_epg_hint), fontSize = 13.sp, color = Hell)
		Spacer(Modifier.height(10.dp))
		if (programmes.isEmpty()) {
			// trotzdem fokussierbar, damit ◀/Zurück hier ankommen
			Text(
				stringResource(R.string.tt_live_epg_empty), fontSize = 16.sp, color = Hell,
				modifier = Modifier.focusRequester(focus).focusable(),
			)
		} else LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
			itemsIndexed(programmes, key = { i, p -> "${p.start}-$i" }) { index, p ->
				var focused by remember { mutableStateOf(false) }
				val running = p.start <= now
				Column(
					Modifier
						.fillMaxWidth()
						.then(if (index == 0) Modifier.focusRequester(focus) else Modifier)
						.onFocusChanged { focused = it.isFocused }
						.background(if (focused) Color(0x99F97316) else if (running) Color(0x40FFFFFF) else Color.Transparent, RoundedCornerShape(8.dp))
						.border(if (focused) 2.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(8.dp))
						.onPreviewKeyEvent { e ->
							val code = e.nativeKeyEvent.keyCode
							if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
								// OK: Sendungsdetails mit ganzem Text
								if (e.type == KeyEventType.KeyUp) onOpen(p)
								true
							} else false
						}
						.focusable()
						.padding(horizontal = 10.dp, vertical = 6.dp)
				) {
					Row(verticalAlignment = Alignment.CenterVertically) {
						Text(
							"${uhr.format(Instant.ofEpochMilli(p.start))}–${uhr.format(Instant.ofEpochMilli(p.stop))}",
							fontSize = 15.sp, color = if (running) Akzent else Color(0xFFD1D5DB), fontWeight = FontWeight.Bold,
						)
						Spacer(Modifier.width(12.dp))
						Text(p.title, fontSize = 16.sp, color = Color.White, fontWeight = if (running) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
					}
					if (running) Bar(p, now, Modifier.padding(top = 4.dp).fillMaxWidth())
					val info = listOfNotNull(p.subtitle?.takeIf { it != p.title }, p.description).joinToString(" – ")
					if (focused && info.isNotBlank()) {
						Text(info, fontSize = 13.sp, color = Color(0xFFE5E7EB), maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
					}
				}
			}
		}
	}
}

/** Sendungsdetails: Sender, Zeit, Titel, Episode, Fortschritt und der ganze Beschreibungstext (▲▼ blättert). */
@Composable
private fun Detail(channel: PlutoChannel, p: PlutoProgramme, now: Long, scroll: ScrollState, modifier: Modifier) {
	val running = p.start <= now && now < p.stop
	Column(modifier.background(Color(0xFF0B1220)).padding(top = 28.dp, bottom = 20.dp, end = 28.dp, start = 4.dp)) {
		Text(if (channel.number > 0) "${channel.number}  ${channel.name}" else channel.name, fontSize = 16.sp, color = Hell, maxLines = 1)
		Text(stringResource(if (running) R.string.tt_fast_detail_hint_switch else R.string.tt_live_detail_hint), fontSize = 13.sp, color = Hell)
		if (running) Text(
			stringResource(R.string.tt_detail_switch), fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Bold,
			modifier = Modifier
				.padding(top = 10.dp)
				.background(Color(0xCCF97316), RoundedCornerShape(8.dp))
				.border(2.dp, Akzent, RoundedCornerShape(8.dp))
				.padding(horizontal = 14.dp, vertical = 6.dp),
		)
		Spacer(Modifier.height(10.dp))
		Column(Modifier.weight(1f).verticalScroll(scroll)) {
			Text(
				"${uhr.format(Instant.ofEpochMilli(p.start))}–${uhr.format(Instant.ofEpochMilli(p.stop))}",
				fontSize = 16.sp, color = Akzent, fontWeight = FontWeight.Bold,
			)
			Text(p.title, fontSize = 24.sp, color = Color.White, fontWeight = FontWeight.Bold)
			if (running) Bar(p, now, Modifier.padding(top = 6.dp).fillMaxWidth())
			p.subtitle?.takeIf { it.isNotBlank() && it != p.title }?.let {
				Text(it, fontSize = 17.sp, color = Color(0xFFE5E7EB), modifier = Modifier.padding(top = 6.dp))
			}
			Spacer(Modifier.height(10.dp))
			Text(
				p.description?.ifBlank { null } ?: stringResource(R.string.tt_live_detail_no_text),
				fontSize = 17.sp, color = Color(0xFFE5E7EB), lineHeight = 25.sp,
			)
		}
	}
}
