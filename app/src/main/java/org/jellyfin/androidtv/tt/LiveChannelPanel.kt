package org.jellyfin.androidtv.tt

import android.content.Context
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.AsyncImage
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.GetProgramsDto
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import org.koin.compose.koinInject
import org.koin.java.KoinJavaComponent
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

private val Akzent = Color(0xFFF97316)
private val Aufnahme = Color(0xFFE53935)
private val uhr = DateTimeFormatter.ofPattern("HH:mm")

/** Nach so langer Zeit ohne Taste blendet sich die Leiste selbst aus. */
private const val AUTO_HIDE_MS = 30_000L

/** So lange bleibt das Sender-Banner nach dem Umschalten stehen. */
private const val BANNER_MS = 6_000L
// Abstand nach unten, wenn die Player-Steuerung eingeblendet ist
private val BANNER_LIFT = 250.dp
// Abstand nach unten im Normalfall (ganz unten am Bildrand, noch im sicheren Bereich des Fernsehers)
private val BANNER_BOTTOM = 20.dp

/**
 * Halbtransparente Senderleiste links über dem laufenden Live-TV-Bild (Tuner-Tags-Variante).
 *
 * ◀ beim Fernsehen öffnet sie, ▲▼ wählt, OK schaltet um und blendet aus, ◀ blendet ohne Umschalten aus,
 * ▶ zeigt rechts daneben den EPG des markierten Senders (laufende und nächste Sendungen; ◀/Zurück wieder zur Liste),
 * OK im EPG zeigt die Sendungsdetails (ganzer Text, Bild); Zurück beendet die Wiedergabe (zur Kanalansicht).
 */
class LiveChannelPanel(
	context: Context,
	parent: ViewGroup,
	private val scope: CoroutineScope,
	private val onPick: (UUID) -> Unit,
	private val onExit: () -> Unit,
) {
	private var visible by mutableStateOf(false)
	private var current by mutableStateOf<UUID?>(null)
	private var openCount by mutableLongStateOf(0L)
	private var focusTick by mutableLongStateOf(0L)
	private var bannerChannel by mutableStateOf<UUID?>(null)
	private var bannerTick by mutableLongStateOf(0L)
	private var bannerVisible by mutableStateOf(false)
	// Banner über der eingeblendeten Player-Steuerung (OK-Taste) statt ganz unten
	private var bannerLifted by mutableStateOf(false)
	private var digits by mutableStateOf("")
	// zeitversetztes Fernsehen: Anzeige oben links (pausiert / Abstand zur Live-Position)
	private var shiftVisible by mutableStateOf(false)
	private var shiftPaused by mutableStateOf(false)
	private var shiftBehindMs by mutableLongStateOf(0L)
	private val data = PanelData()
	private var loadJob: Job? = null
	private var loadedAt = 0L

	val isVisible: Boolean get() = visible

	// Zurück wurde gerade von der Leiste ausgewertet (kommt unter neuerem Android zusätzlich beim Player an)
	private var backHandledAt = 0L
	val backJustHandled: Boolean get() = android.os.SystemClock.uptimeMillis() - backHandledAt < 700
	val isBannerVisible: Boolean get() = bannerVisible

	private val view = ComposeView(context).apply {
		layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			// Sender-Banner oben links (nach jedem Umschalten einige Sekunden)
			AnimatedVisibility(
				visible = bannerVisible && !visible,
				enter = fadeIn() + slideInVertically { it / 4 },
				exit = fadeOut(),
			) {
				bannerChannel?.let { Banner(data, it, bannerTick, bannerLifted) }
			}
			// Zeitversatz oben links (Pause / −mm:ss hinter Live)
			AnimatedVisibility(visible = shiftVisible && !visible, enter = fadeIn(), exit = fadeOut()) {
				Timeshift(shiftPaused, shiftBehindMs)
			}
			// Zifferneingabe oben rechts
			AnimatedVisibility(visible = digits.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
				NumberInput(data, digits)
			}
			LaunchedEffect(bannerTick) {
				if (bannerTick > 0) { delay(BANNER_MS); bannerVisible = false }
			}
			AnimatedVisibility(
				visible = visible,
				enter = slideInHorizontally { -it / 3 } + fadeIn(),
				exit = slideOutHorizontally { -it / 3 } + fadeOut(),
			) {
				Panel(
					data = data,
					current = current,
					openCount = openCount,
					focusTick = focusTick,
					onPick = { id -> hide(); onPick(id) },
					onExit = { hide(); onExit() },
					onClose = { hide() },
					onBackHandled = { backHandledAt = android.os.SystemClock.uptimeMillis() },
				)
			}
		}
	}

	init {
		parent.addView(view)
		// Programm im Hintergrund aktuell halten: kurz nach dem Ende der ersten laufenden Sendung (spätestens alle
		// 5 Minuten) neu laden – beim Öffnen der Liste stimmt der EPG dann schon, ohne Wartezeit
		scope.launch {
			while (isActive) {
				delay(data.msUntilNextChange())
				// nur solange die Wiedergabe sichtbar ist und die Liste schon einmal geladen wurde (Live-TV)
				if (data.channels != null && view.windowVisibility == android.view.View.VISIBLE) refresh()
			}
		}
	}

	/** Sofort neu laden (ohne die 60-s-Sperre von [preload]); läuft schon ein Laden, bleibt es dabei. */
	private fun refresh() {
		if (loadJob?.isActive == true) return
		loadedAt = System.currentTimeMillis()
		loadJob = scope.launch { data.load(); loadedAt = System.currentTimeMillis() }
	}

	/** Senderliste (mit laufender und nächster Sendung) im Hintergrund laden; höchstens alle 60 s neu. */
	fun preload() {
		if (loadJob?.isActive == true || System.currentTimeMillis() - loadedAt < 60_000) return
		loadedAt = System.currentTimeMillis()
		loadJob = scope.launch { data.load(); loadedAt = System.currentTimeMillis() }
	}

	/** Zifferneingabe anzeigen ("" = ausblenden). */
	fun showDigits(value: String) {
		digits = value
		preload()
	}

	/** Sender mit dieser Nummer in der gewählten Liste (null = keiner). */
	fun findByNumber(number: String): UUID? = data.byNumber(number)?.id

	/** Sender-Banner für den gerade gestarteten Sender einblenden. */
	fun showBanner(channel: UUID?) = showBanner(channel, false)

	/** lifted = true: über der Player-Steuerung anzeigen (OK-Taste während der Wiedergabe). */
	fun showBanner(channel: UUID?, lifted: Boolean) {
		if (channel == null) return
		bannerLifted = lifted
		bannerChannel = channel
		bannerTick++
		bannerVisible = true
		preload()
	}

	fun hideBanner() {
		bannerVisible = false
	}

	/** Zeitversatz anzeigen: pausiert und/oder so weit hinter der Live-Position. */
	fun showTimeshift(paused: Boolean, behindMs: Long) {
		shiftPaused = paused
		shiftBehindMs = behindMs
		shiftVisible = true
	}

	fun hideTimeshift() {
		shiftVisible = false
	}

	fun show(currentChannel: UUID?) {
		bannerVisible = false
		current = currentChannel
		openCount++
		visible = true
		// ist eine angezeigte Sendung schon vorbei: gleich neu laden (sonst wie gehabt höchstens alle 60 s)
		if (data.isStale()) refresh() else preload()
	}

	/** Nachbarsender in der gewählten Liste (step +1 = nächster, -1 = vorheriger, am Ende wird umgebrochen). */
	fun neighbour(currentChannel: UUID?, step: Int): UUID? {
		val list = data.channels
		if (list.isNullOrEmpty()) { preload(); return null }
		val i = list.indexOfFirst { it.id == currentChannel }
		if (i < 0) return list.first().id
		return list[Math.floorMod(i + step, list.size)].id
	}

	/**
	 * Nachbarsender (nächster/vorheriger in der gewählten Liste) für schnelleres Umschalten vorab holen
	 * (nur die Sender-Daten, kein Tuner, siehe [ChannelPrefetch]).
	 */
	fun prefetchNeighbours(currentChannel: UUID) {
		scope.launch {
			if (data.channels.isNullOrEmpty()) {
				preload()
				loadJob?.join()
			}
			val ids = listOfNotNull(neighbour(currentChannel, 1), neighbour(currentChannel, -1)).filter { it != currentChannel }
			if (ids.isNotEmpty()) ChannelPrefetch.prefetch(scope, ids)
		}
	}

	/** Fokus (erneut) in die Liste holen, z. B. wenn eine Taste noch bei der Wiedergabe gelandet ist. */
	fun focusList() {
		focusTick++
	}

	fun hide() {
		if (!visible) return
		visible = false
		view.clearFocus()
		(view.parent as? ViewGroup)?.requestFocus()
	}
}

private class Naechste(val start: LocalDateTime?, val name: String?)

/** Gemeinsame Daten der Leiste (bleiben zwischen dem Öffnen erhalten). */
private class PanelData {
	private val api by KoinJavaComponent.inject<ApiClient>(ApiClient::class.java)
	private val channelLists by KoinJavaComponent.inject<ChannelLists>(ChannelLists::class.java)

	var tag by mutableStateOf("")
	var channels by mutableStateOf<List<BaseItemDto>?>(null)
	var next by mutableStateOf<Map<UUID, Naechste>>(emptyMap())

	/** Läuft bei einem Sender der Liste eine Sendung, die schon zu Ende ist? */
	fun isStale(): Boolean {
		val now = LocalDateTime.now()
		return channels?.any { it.currentProgram?.endDate?.isBefore(now) == true } == true
	}

	/** Wartezeit bis kurz nach dem Ende der ersten laufenden Sendung – mindestens 60 s, höchstens 5 Minuten. */
	fun msUntilNextChange(): Long {
		val now = LocalDateTime.now()
		val end = channels?.mapNotNull { it.currentProgram?.endDate }?.filter { it.isAfter(now) }?.minOrNull()
		val ms = end?.let { java.time.Duration.between(now, it).toMillis() + 5_000 } ?: 5 * 60_000L
		return ms.coerceIn(60_000L, 5 * 60_000L)
	}

	fun byNumber(number: String): BaseItemDto? {
		val n = number.trimStart('0').ifEmpty { "0" }
		return channels?.firstOrNull { (it.channelNumber?.trim()?.trimStart('0')?.ifEmpty { "0" }) == n }
	}

	/** Sender für das Banner: aus der Liste, wenn dort die laufende Sendung noch stimmt, sonst frisch vom Server. */
	suspend fun channel(id: UUID): BaseItemDto? {
		val cached = channels?.firstOrNull { it.id == id }
		val endet = cached?.currentProgram?.endDate
		if (cached != null && endet != null && endet.isAfter(LocalDateTime.now())) return cached
		return withContext(Dispatchers.IO) { runCatching { api.liveTvApi.getChannel(id).content }.getOrNull() } ?: cached
	}

	suspend fun load() {
		val t = channelLists.selected.value
		val list = withContext(Dispatchers.IO) {
			runCatching {
				api.liveTvApi.getLiveTvChannels(
					addCurrentProgram = true,
					fields = setOf(ItemFields.TAGS),
					enableImageTypes = setOf(ImageType.PRIMARY),
					imageTypeLimit = 1,
				).content.items.let { channelLists.filter(it, t) }
			}.getOrNull()
		} ?: return
		tag = t
		channels = list
		// nächste Sendung je Sender: eine POST-Abfrage für alle (GET wäre bei Hunderten Sendern zu lang)
		next = withContext(Dispatchers.IO) {
			runCatching {
				val now = LocalDateTime.now()
				api.liveTvApi.getPrograms(
					GetProgramsDto(
						channelIds = list.map { it.id },
						minStartDate = now,
						maxStartDate = now.plusHours(3),
						sortBy = listOf(ItemSortBy.START_DATE),
						enableImages = false,
						enableTotalRecordCount = false,
					)
				).content.items
					.filter { it.channelId != null }
					.groupBy { it.channelId!! }
					.mapValues { (_, p) -> p.minByOrNull { it.startDate ?: LocalDateTime.MAX }!!.let { Naechste(it.startDate, it.name) } }
			}.getOrDefault(next)
		}
	}
}

@Composable
private fun Panel(
	data: PanelData,
	current: UUID?,
	openCount: Long,
	focusTick: Long,
	onPick: (UUID) -> Unit,
	onExit: () -> Unit,
	onClose: () -> Unit,
	onBackHandled: () -> Unit,
) {
	val api = koinInject<ApiClient>()
	val channels = data.channels
	val next = data.next
	val tag = data.tag
	var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
	val listState = rememberLazyListState()
	val focus = remember { FocusRequester() }
	var scrolled by remember { mutableStateOf(false) }
	val requesters = remember(channels) { List(channels?.size ?: 0) { FocusRequester() } }
	var focusedIndex by remember { mutableStateOf(-1) }
	val pageScope = rememberCoroutineScope()
	// EPG rechts neben der Liste (▶): Sender, seine Sendungen, Fokus
	var epgChannel by remember { mutableStateOf<BaseItemDto?>(null) }
	var epgPrograms by remember { mutableStateOf<List<BaseItemDto>?>(null) }
	val epgFocus = remember { FocusRequester() }
	// Sendungsdetails (OK im EPG): ganzer Text und Bild über der EPG-Spalte
	var detail by remember { mutableStateOf<BaseItemDto?>(null) }
	val detailScroll = rememberScrollState()
	// Knöpfe in den Sendungsdetails (◀▶ wählt, OK führt aus)
	var detailAction by remember { mutableStateOf(0) }
	val context = androidx.compose.ui.platform.LocalContext.current

	fun runAction(p: BaseItemDto, action: DetailAction) {
		val ch = epgChannel ?: return
		when (action) {
			DetailAction.SWITCH -> onPick(ch.id)
			DetailAction.RECORD, DetailAction.RECORD_SERIES -> {
				val series = action == DetailAction.RECORD_SERIES
				val cancel = if (series) p.seriesTimerId != null else p.timerId != null
				fun run() {
					pageScope.launch {
						val result = if (cancel) TtDvr.cancel(p, series) else TtDvr.record(p.id, series)
						android.widget.Toast.makeText(
							context,
							when {
								result.isFailure && cancel -> R.string.msg_unable_to_cancel
								result.isFailure -> R.string.msg_unable_to_create_recording
								cancel -> R.string.msg_recording_cancelled
								else -> R.string.msg_set_to_record
							},
							android.widget.Toast.LENGTH_SHORT,
						).show()
						val updated = result.getOrNull() ?: return@launch
						if (detail?.id == updated.id) detail = updated
						// Serien-Timer betreffen auch die anderen Folgen in der Spalte -> neu laden
						epgPrograms = if (series) loadEpg(api, ch.id).ifEmpty { epgPrograms }
						else epgPrograms?.map { if (it.id == updated.id) updated else it }
					}
				}
				if (series && cancel) {
					// wie im Programmführer: ganze Serie erst nach Rückfrage abbrechen
					android.app.AlertDialog.Builder(context)
						.setTitle(R.string.lbl_cancel_series)
						.setMessage(R.string.msg_cancel_entire_series)
						.setNegativeButton(R.string.lbl_no, null)
						.setPositiveButton(R.string.lbl_yes) { _, _ -> run() }
						.show()
				} else run()
			}
			DetailAction.REMIND -> {
				val set = TtReminders.toggle(p, ch)
				android.widget.Toast.makeText(
					context,
					if (set) context.getString(R.string.tt_reminder_set, p.name.orEmpty(), p.startDate?.format(uhr).orEmpty())
					else context.getString(R.string.tt_reminder_removed),
					android.widget.Toast.LENGTH_SHORT,
				).show()
			}
		}
	}

	fun closeEpg() {
		detail = null
		epgChannel = null
		epgPrograms = null
		val i = focusedIndex
		pageScope.launch {
			repeat(10) {
				withFrameNanos { }
				val r = runCatching { if (i in requesters.indices) requesters[i].requestFocus() else focus.requestFocus() }
				if (r.isSuccess && r.getOrNull() != false) return@launch
			}
		}
	}

	fun openEpg() {
		val c = channels?.getOrNull(focusedIndex) ?: return
		epgChannel = c
		epgPrograms = null
		pageScope.launch {
			epgPrograms = loadEpg(api, c.id)
			repeat(20) {
				withFrameNanos { }
				val r = runCatching { epgFocus.requestFocus() }
				if (r.isSuccess && r.getOrNull() != false) return@launch
			}
		}
	}

	// zum laufenden Sender springen und ihm den Fokus geben (sobald die Liste da ist)
	LaunchedEffect(openCount, channels != null, focusTick) {
		val list = channels ?: return@LaunchedEffect
		if (list.isEmpty()) return@LaunchedEffect
		if (!scrolled) {
			val start = list.indexOfFirst { it.id == current }.coerceAtLeast(0)
			listState.scrollToItem((start - 3).coerceAtLeast(0))
			scrolled = true
		}
		repeat(20) {
			withFrameNanos { }
			val r = runCatching { focus.requestFocus() }
			if (r.isSuccess && r.getOrNull() != false) return@LaunchedEffect
		}
	}

	// selbst ausblenden, wenn eine Weile nichts gedrückt wird
	LaunchedEffect(lastKey, openCount) {
		delay(AUTO_HIDE_MS)
		onClose()
	}

	val start = channels?.indexOfFirst { it.id == current }?.coerceAtLeast(0) ?: 0

	BoxWithConstraints(Modifier.fillMaxSize()) {
	// Platz für den EPG: rechts neben der Liste, höchstens 560 dp
	val epgWidth = min(560.dp, maxWidth - 620.dp).coerceAtLeast(300.dp)
	val epgOpen = epgChannel != null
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
				val code = e.nativeKeyEvent.keyCode
				val down = e.type == KeyEventType.KeyDown
				val d = detail
				when {
					// Sendungsdetails offen: ▲▼ blättern, ◀▶ wählt den Knopf (◀ auf dem ersten schließt), OK führt ihn aus, Zurück schließt
					d != null -> {
						val actions = detailActions(d)
						when (code) {
							KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE ->
								if (down) { onBackHandled(); detail = null }
							KeyEvent.KEYCODE_DPAD_LEFT ->
								if (down) { if (detailAction > 0) detailAction-- else { onBackHandled(); detail = null } }
							KeyEvent.KEYCODE_DPAD_RIGHT ->
								if (down && detailAction < actions.lastIndex) detailAction++
							KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_DOWN ->
								if (down) pageScope.launch { detailScroll.animateScrollTo((detailScroll.value - 300).coerceAtLeast(0)) }
							KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_UP ->
								if (down) pageScope.launch { detailScroll.animateScrollTo(detailScroll.value + 300) }
							KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
								if (!down) actions.getOrNull(detailAction)?.let { runAction(d, it) }
						}
						true
					}
					code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_ESCAPE -> {
						// im EPG: zurück zur Liste; sonst zweites Zurück = Wiedergabe beenden
						// (Taste beim Drücken auswerten, Loslassen schlucken)
						if (e.type == KeyEventType.KeyDown) { onBackHandled(); if (epgChannel != null) closeEpg() else onExit() }
						true
					}
					code == KeyEvent.KEYCODE_DPAD_RIGHT -> {
						// ▶: EPG des markierten Senders
						if (e.type == KeyEventType.KeyDown && epgChannel == null) openEpg()
						true
					}
					code == KeyEvent.KEYCODE_DPAD_LEFT -> {
						// ◀: EPG zu bzw. Leiste schließen
						if (e.type == KeyEventType.KeyDown) { if (epgChannel != null) closeEpg() else onClose() }
						true
					}
					// im EPG blättert Kanal +/- nicht in der Senderliste
					epgChannel != null && (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN ||
						code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_PAGE_DOWN) -> true
					// Kanal +/- (bzw. Bild auf/ab): seitenweise blättern; Kanal + = Richtung höhere Nummern
					code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN ||
						code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_PAGE_DOWN -> {
						val list = channels
						if (e.type == KeyEventType.KeyDown && !list.isNullOrEmpty()) {
							val seite = (listState.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(1)
							val vor = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_DOWN
							val von = if (focusedIndex >= 0) focusedIndex else listState.firstVisibleItemIndex
							val ziel = (von + if (vor) seite else -seite).coerceIn(0, list.lastIndex)
							pageScope.launch {
								listState.scrollToItem((ziel - 3).coerceAtLeast(0))
								repeat(10) {
									withFrameNanos { }
									val r = runCatching { requesters[ziel].requestFocus() }
									if (r.isSuccess && r.getOrNull() != false) return@launch
								}
							}
						}
						true
					}
					else -> false
				}
			}
	) {
		Column(Modifier.fillMaxHeight().width(520.dp).padding(start = 32.dp, top = 28.dp, bottom = 20.dp, end = 12.dp)) {
			val titel = if (tag.isBlank()) stringResource(R.string.tt_all_channels) else tag
			Text(titel, fontSize = 20.sp, color = Color.White, fontWeight = FontWeight.Bold)
			Text(stringResource(R.string.tt_live_panel_hint), fontSize = 13.sp, color = Color(0xFFBFC5CE))
			Spacer(Modifier.height(10.dp))
			LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
				itemsIndexed(channels.orEmpty(), key = { _, c -> c.id }) { index, c ->
					var focused by remember { mutableStateOf(false) }
					val playing = c.id == current
					Box(
						Modifier
							.fillMaxWidth()
							.then(if (index == start) Modifier.focusRequester(focus) else Modifier)
							.then(if (index < requesters.size) Modifier.focusRequester(requesters[index]) else Modifier)
							.onFocusChanged { focused = it.isFocused; if (it.isFocused) focusedIndex = index }
							.background(
								when {
									focused -> Color(0x99F97316)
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
							.padding(horizontal = 8.dp, vertical = 6.dp)
					) {
						Zeile(api, c, next[c.id])
					}
				}
			}
		}
		val ec = epgChannel
		if (ec != null) {
			Epg(
				api = api,
				channel = ec,
				programs = epgPrograms,
				focus = epgFocus,
				onOpen = { p -> detail = p; detailAction = 0; pageScope.launch { detailScroll.scrollTo(0) } },
				modifier = Modifier.padding(start = 600.dp).width(epgWidth).fillMaxHeight(),
			)
			// Details liegen über der EPG-Spalte (die Spalte bleibt, damit der Fokus dort bleibt)
			detail?.let { p ->
				Detail(api, ec, p, detailScroll, detailActions(p), detailAction, Modifier.padding(start = 600.dp).width(epgWidth).fillMaxHeight())
			}
		}
	}
	}
}

/** Knöpfe in den Sendungsdetails. */
private enum class DetailAction { SWITCH, REMIND, RECORD, RECORD_SERIES }

/**
 * Mögliche Knöpfe für eine Sendung: laufend = Umschalten, künftig = Erinnern; solange sie nicht vorbei ist und der
 * Benutzer Aufnahmen verwalten darf: Aufnehmen bzw. Aufnahme abbrechen, bei Serien auch Serie aufnehmen / abbrechen.
 */
private fun detailActions(p: BaseItemDto): List<DetailAction> {
	val now = LocalDateTime.now()
	val running = p.startDate?.isAfter(now) == false
	return buildList {
		if (running) add(DetailAction.SWITCH)
		if (p.startDate?.isAfter(now) == true) add(DetailAction.REMIND)
		if (p.endDate?.isAfter(now) != false && TtDvr.canRecord()) {
			add(DetailAction.RECORD)
			if (p.isSeries == true || p.seriesTimerId != null) add(DetailAction.RECORD_SERIES)
		}
	}
}

/** Kleiner farbiger Punkt (Erinnerung orange, Aufnahme rot) vor dem Sendungsnamen. */
@Composable
private fun Marker(color: Color) {
	Box(Modifier.padding(end = 6.dp).size(9.dp).background(color, RoundedCornerShape(50)))
}

/** Sendungen eines Senders ab jetzt (laufende zuerst), mit Beschreibung. */
private suspend fun loadEpg(api: ApiClient, channel: UUID): List<BaseItemDto> = withContext(Dispatchers.IO) {
	runCatching {
		val now = LocalDateTime.now()
		api.liveTvApi.getPrograms(
			GetProgramsDto(
				channelIds = listOf(channel),
				minEndDate = now,
				maxStartDate = now.plusHours(24),
				sortBy = listOf(ItemSortBy.START_DATE),
				limit = 30,
				fields = listOf(ItemFields.OVERVIEW, ItemFields.GENRES),
				enableImages = true,
				enableTotalRecordCount = false,
			)
		).content.items
	}.getOrDefault(emptyList())
}

/** EPG rechts neben der Senderliste: Sender oben, darunter laufende und nächste Sendungen; die markierte zeigt ihre Beschreibung. */
@Composable
private fun Epg(
	api: ApiClient,
	channel: BaseItemDto,
	programs: List<BaseItemDto>?,
	focus: FocusRequester,
	onOpen: (BaseItemDto) -> Unit,
	modifier: Modifier,
) {
	Column(modifier.padding(top = 28.dp, bottom = 20.dp, end = 28.dp)) {
		Row(verticalAlignment = Alignment.CenterVertically) {
			val tag = channel.imageTags?.get(ImageType.PRIMARY)
			if (tag != null) {
				Box(Modifier.size(width = 50.dp, height = 30.dp)) {
					AsyncImage(
						url = api.imageApi.getItemImageUrl(itemId = channel.id, imageType = ImageType.PRIMARY, tag = tag, maxHeight = 80),
						aspectRatio = 5f / 3f,
						modifier = Modifier.fillMaxSize(),
					)
				}
				Spacer(Modifier.width(10.dp))
			}
			Text(listOfNotNull(channel.channelNumber, channel.name).joinToString("  "), fontSize = 20.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
		}
		Text(stringResource(R.string.tt_live_epg_hint), fontSize = 13.sp, color = Color(0xFFBFC5CE))
		Spacer(Modifier.height(10.dp))
		when {
			programs == null -> Text("…", fontSize = 16.sp, color = Color(0xFFBFC5CE))
			programs.isEmpty() -> Text(stringResource(R.string.tt_live_epg_empty), fontSize = 16.sp, color = Color(0xFFBFC5CE))
			else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
				itemsIndexed(programs, key = { _, p -> p.id }) { index, p ->
					var focused by remember { mutableStateOf(false) }
					val now = LocalDateTime.now()
					val running = p.startDate?.isAfter(now) == false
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
									// OK: Sendungsdetails mit ganzem Text und Bild
									if (e.type == KeyEventType.KeyUp) onOpen(p)
									true
								} else false
							}
							.focusable()
							.padding(horizontal = 10.dp, vertical = 6.dp)
					) {
						Row(verticalAlignment = Alignment.CenterVertically) {
							val zeit = listOfNotNull(p.startDate?.format(uhr), p.endDate?.format(uhr)).joinToString("–")
							Text(zeit, fontSize = 15.sp, color = if (running) Akzent else Color(0xFFD1D5DB), fontWeight = FontWeight.Bold)
							Spacer(Modifier.width(12.dp))
							if (p.timerId != null) Marker(Aufnahme)
if (TtReminders.all.any { it.programId == p.id.toString() }) Marker(Akzent)
							Text(p.name.orEmpty(), fontSize = 16.sp, color = Color.White, fontWeight = if (running) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
						}
						if (running) {
							Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
								Box(Modifier.fillMaxWidth(anteil(p.startDate, p.endDate)).height(3.dp).background(Akzent, RoundedCornerShape(2.dp)))
							}
						}
						val info = listOfNotNull(p.episodeTitle?.takeIf { it != p.name }, p.overview?.ttEpgText()?.replace('\n', ' ')).joinToString(" – ")
						if (focused && info.isNotBlank()) {
							Text(info, fontSize = 13.sp, color = Color(0xFFE5E7EB), maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
						}
					}
				}
			}
		}
	}
}

/** Sendungsdetails: Bild (falls vorhanden), Zeit, Titel, Episode, Genres und der ganze Beschreibungstext (▲▼ blättert). */
@Composable
private fun Detail(
	api: ApiClient,
	channel: BaseItemDto,
	p: BaseItemDto,
	scroll: androidx.compose.foundation.ScrollState,
	actions: List<DetailAction>,
	selected: Int,
	modifier: Modifier,
) {
	val running = p.startDate?.isAfter(LocalDateTime.now()) == false
	Column(
		modifier
			.background(Color(0xFF0B1220))
			.padding(top = 28.dp, bottom = 20.dp, end = 28.dp, start = 4.dp)
	) {
		Text(listOfNotNull(channel.channelNumber, channel.name).joinToString("  "), fontSize = 16.sp, color = Color(0xFFBFC5CE), maxLines = 1)
		Text(
			stringResource(if (actions.isNotEmpty()) R.string.tt_live_detail_hint_actions else R.string.tt_live_detail_hint),
			fontSize = 13.sp, color = Color(0xFFBFC5CE),
		)
		if (actions.isNotEmpty()) {
			Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
				actions.forEachIndexed { i, a ->
					val label = when (a) {
						DetailAction.SWITCH -> stringResource(R.string.tt_detail_switch)
						DetailAction.REMIND -> stringResource(
							if (TtReminders.all.any { it.programId == p.id.toString() }) R.string.tt_detail_remind_remove else R.string.tt_detail_remind
						)
						DetailAction.RECORD -> stringResource(if (p.timerId != null) R.string.lbl_cancel_recording else R.string.lbl_record)
						DetailAction.RECORD_SERIES -> stringResource(if (p.seriesTimerId != null) R.string.lbl_cancel_series else R.string.lbl_record_series)
					}
					val sel = i == selected
					Text(
						label, fontSize = 15.sp, color = Color.White, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
						modifier = Modifier
							.background(if (sel) Color(0xCCF97316) else Color(0x33FFFFFF), RoundedCornerShape(8.dp))
							.border(if (sel) 2.dp else 1.dp, if (sel) Akzent else Color(0x33FFFFFF), RoundedCornerShape(8.dp))
							.padding(horizontal = 14.dp, vertical = 6.dp),
					)
				}
			}
		}
		Spacer(Modifier.height(10.dp))
		Column(Modifier.weight(1f).verticalScroll(scroll)) {
			// Bild: Vorschaubild/Hintergrund im Querformat bevorzugt, sonst das Hauptbild
			val thumb = p.imageTags?.get(ImageType.THUMB)
			val backdrop = p.backdropImageTags?.firstOrNull()
			val primary = p.imageTags?.get(ImageType.PRIMARY)
			val (type, tag, ratio) = when {
				thumb != null -> Triple(ImageType.THUMB, thumb, 16f / 9f)
				backdrop != null -> Triple(ImageType.BACKDROP, backdrop, 16f / 9f)
				primary != null -> Triple(ImageType.PRIMARY, primary, (p.primaryImageAspectRatio ?: (16.0 / 9.0)).toFloat())
				else -> Triple(null, null, 1f)
			}
			if (type != null && tag != null) {
				Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
					AsyncImage(
						url = api.imageApi.getItemImageUrl(itemId = p.id, imageType = type, tag = tag, maxHeight = 520),
						aspectRatio = ratio,
						modifier = Modifier.fillMaxHeight(),
					)
				}
				Spacer(Modifier.height(12.dp))
			}
			val zeit = listOfNotNull(p.startDate?.format(uhr), p.endDate?.format(uhr)).joinToString("–")
			Text(zeit, fontSize = 16.sp, color = Akzent, fontWeight = FontWeight.Bold)
			Text(p.name.orEmpty(), fontSize = 24.sp, color = Color.White, fontWeight = FontWeight.Bold)
			// Aufnahme-Status (Timer auf dem Server)
			if (p.timerId != null || p.seriesTimerId != null) {
				Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
					Marker(Aufnahme)
					Text(
						when {
							p.timerId != null && running -> stringResource(R.string.msg_recording_now)
							p.timerId != null -> stringResource(R.string.msg_will_record)
							else -> stringResource(R.string.lbl_episode_not_record)
						},
						fontSize = 15.sp, color = Color(0xFFFCA5A5),
					)
				}
			}
			if (running) {
				Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(4.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
					Box(Modifier.fillMaxWidth(anteil(p.startDate, p.endDate)).height(4.dp).background(Akzent, RoundedCornerShape(2.dp)))
				}
			}
			p.episodeTitle?.takeIf { it.isNotBlank() && it != p.name }?.let {
				Text(it, fontSize = 17.sp, color = Color(0xFFE5E7EB), modifier = Modifier.padding(top = 6.dp))
			}
			val genres = p.genres.orEmpty().joinToString(" · ")
			if (genres.isNotBlank()) Text(genres, fontSize = 14.sp, color = Color(0xFF9CA3AF), modifier = Modifier.padding(top = 4.dp))
			Spacer(Modifier.height(10.dp))
			Text(
				p.overview?.ttEpgText()?.ifBlank { null } ?: stringResource(R.string.tt_live_detail_no_text),
				fontSize = 17.sp, color = Color(0xFFE5E7EB), lineHeight = 25.sp,
			)
		}
	}
}

/** Sender-Banner oben links: kleines Logo, Nummer und Name, laufende Sendung mit Fortschritt, nächste Sendung. */
@Composable
private fun Banner(data: PanelData, id: UUID, tick: Long, lifted: Boolean) {
	val api = koinInject<ApiClient>()
	val channelLists = koinInject<ChannelLists>()
	var jetzt by remember { mutableStateOf(LocalDateTime.now()) }
	LaunchedEffect(Unit) { while (true) { jetzt = LocalDateTime.now(); delay(1_000) } }
	var c by remember { mutableStateOf<BaseItemDto?>(null) }
	LaunchedEffect(id, tick) { c = data.channel(id) }
	val ch = c ?: return
	val danach = data.next[id]
	Box(Modifier.fillMaxSize().padding(bottom = if (lifted) BANNER_LIFT else BANNER_BOTTOM), contentAlignment = Alignment.BottomCenter) {
		Row(
			Modifier
				.widthIn(min = 900.dp, max = 1240.dp)
				.background(Color(0xCC0B1220), RoundedCornerShape(16.dp))
				.border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
				.padding(horizontal = 18.dp, vertical = 12.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			val tag = ch.imageTags?.get(ImageType.PRIMARY)
			if (tag != null) {
				Box(Modifier.size(width = 80.dp, height = 48.dp), contentAlignment = Alignment.Center) {
					AsyncImage(
						url = api.imageApi.getItemImageUrl(itemId = ch.id, imageType = ImageType.PRIMARY, tag = tag, maxHeight = 120),
						aspectRatio = 5f / 3f,
						modifier = Modifier.fillMaxSize(),
					)
				}
				Spacer(Modifier.width(16.dp))
			}
			Column(Modifier.weight(1f, fill = false).widthIn(min = 320.dp)) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					ch.channelNumber?.let {
						Text(it, fontSize = 24.sp, color = Akzent, fontWeight = FontWeight.Bold)
						Spacer(Modifier.width(10.dp))
					}
					Text(ch.name.orEmpty(), fontSize = 24.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
				}
				val p = ch.currentProgram
				if (p?.name != null) {
					val zeit = listOfNotNull(p.startDate?.format(uhr), p.endDate?.format(uhr)).joinToString("–")
					Text("$zeit  ${p.name}", fontSize = 17.sp, color = Color(0xFFE5E7EB), maxLines = 1, overflow = TextOverflow.Ellipsis)
					// Fortschritt der laufenden Sendung, rechts daneben die Restlaufzeit
					Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
						Box(Modifier.width(560.dp).height(4.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
							Box(Modifier.fillMaxWidth(anteil(p.startDate, p.endDate)).height(4.dp).background(Akzent, RoundedCornerShape(2.dp)))
						}
						p.endDate?.let { ende ->
							val min = ((java.time.Duration.between(jetzt, ende).seconds + 59) / 60).coerceAtLeast(0)
							Spacer(Modifier.width(12.dp))
							Text(
								if (min < 60) stringResource(R.string.tt_live_remaining_min, min.toInt())
								else stringResource(R.string.tt_live_remaining_hour_min, (min / 60).toInt(), (min % 60).toInt()),
								fontSize = 14.sp, color = Color(0xFFD1D5DB),
							)
						}
					}
				}
				if (danach?.name != null) {
					Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
						Text(stringResource(R.string.tt_live_panel_next), fontSize = 15.sp, color = Color(0xFF9CA3AF))
						Spacer(Modifier.width(8.dp))
						Text(danach.start?.format(uhr).orEmpty(), fontSize = 16.sp, color = Akzent, fontWeight = FontWeight.Bold)
						Spacer(Modifier.width(8.dp))
						Text(danach.name, fontSize = 16.sp, color = Color(0xFFD1D5DB), maxLines = 1, overflow = TextOverflow.Ellipsis)
					}
				}
			}
			// rechts: gewählte Liste und Uhrzeit (wie bei einem Sat-Receiver)
			Spacer(Modifier.width(28.dp))
			Box(Modifier.width(1.dp).height(72.dp).background(Color(0x33FFFFFF)))
			Spacer(Modifier.width(24.dp))
			Column(horizontalAlignment = Alignment.CenterHorizontally) {
				val liste = channelLists.selected.value.ifBlank { stringResource(R.string.tt_all_channels) }
				Text(
					liste, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Bold,
					modifier = Modifier.background(Color(0x66F97316), RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 2.dp),
				)
				Spacer(Modifier.height(6.dp))
				Text(jetzt.format(uhr), fontSize = 34.sp, color = Color.White, fontWeight = FontWeight.Bold)
			}
		}
	}
}

/** Zeitversatz oben links: Pause-Symbol oder ▶, Abstand zur Live-Position, Tastenhinweis. */
@Composable
private fun Timeshift(paused: Boolean, behindMs: Long) {
	Box(Modifier.fillMaxSize().padding(top = 40.dp, start = 48.dp), contentAlignment = Alignment.TopStart) {
		Column(
			Modifier
				.background(Color(0xCC0B1220), RoundedCornerShape(14.dp))
				.border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
				.padding(horizontal = 20.dp, vertical = 10.dp),
		) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Text(if (paused) "❚❚" else "▶", fontSize = 26.sp, color = Akzent, fontWeight = FontWeight.Bold)
				Spacer(Modifier.width(12.dp))
				val s = behindMs / 1000
				val zeit = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
				Text(
					if (s > 0) stringResource(R.string.tt_timeshift_behind, zeit) else stringResource(R.string.tt_timeshift_paused),
					fontSize = 24.sp, color = Color.White, fontWeight = FontWeight.Bold,
				)
			}
			Text(stringResource(R.string.tt_timeshift_hint), fontSize = 13.sp, color = Color(0xFFBFC5CE))
		}
	}
}

/** Eingetippte Sendernummer oben rechts, mit dem passenden Sender (falls vorhanden). */
@Composable
private fun NumberInput(data: PanelData, digits: String) {
	val api = koinInject<ApiClient>()
	val treffer = data.byNumber(digits)
	Box(Modifier.fillMaxSize().padding(top = 40.dp, end = 48.dp), contentAlignment = Alignment.TopEnd) {
		Column(
			Modifier
				.background(Color(0xCC0B1220), RoundedCornerShape(14.dp))
				.border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
				.padding(horizontal = 22.dp, vertical = 12.dp),
			horizontalAlignment = Alignment.End,
		) {
			Text(digits.padEnd(maxOf(digits.length + 1, 3), '_').toCharArray().joinToString(" "), fontSize = 44.sp, color = Akzent, fontWeight = FontWeight.Bold)
			if (treffer != null) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					val tag = treffer.imageTags?.get(ImageType.PRIMARY)
					if (tag != null) {
						Box(Modifier.size(width = 50.dp, height = 30.dp)) {
							AsyncImage(
								url = api.imageApi.getItemImageUrl(itemId = treffer.id, imageType = ImageType.PRIMARY, tag = tag, maxHeight = 80),
								aspectRatio = 5f / 3f,
								modifier = Modifier.fillMaxSize(),
							)
						}
						Spacer(Modifier.width(10.dp))
					}
					Text(treffer.name.orEmpty(), fontSize = 18.sp, color = Color.White, maxLines = 1)
				}
			}
		}
	}
}

/** Logo, Nummer/Name, laufende Sendung mit Fortschritt und die nächste Sendung. */
@Composable
private fun Zeile(api: ApiClient, c: BaseItemDto, danach: Naechste?) {
	Row(verticalAlignment = Alignment.CenterVertically) {
		Box(Modifier.size(width = 70.dp, height = 42.dp), contentAlignment = Alignment.Center) {
			val tag = c.imageTags?.get(ImageType.PRIMARY)
			if (tag != null) {
				AsyncImage(
					url = api.imageApi.getItemImageUrl(itemId = c.id, imageType = ImageType.PRIMARY, tag = tag, maxHeight = 120),
					aspectRatio = 5f / 3f,
					modifier = Modifier.fillMaxSize(),
				)
			}
		}
		Spacer(Modifier.width(12.dp))
		Column(Modifier.weight(1f)) {
			val name = listOfNotNull(c.channelNumber, c.name).joinToString("  ")
			Text(name, fontSize = 16.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
			val p = c.currentProgram
			if (p?.name != null) {
				val zeit = listOfNotNull(p.startDate?.format(uhr), p.endDate?.format(uhr)).joinToString("–")
				Text("$zeit  ${p.name}", fontSize = 14.sp, color = Color(0xFFE5E7EB), maxLines = 1, overflow = TextOverflow.Ellipsis)
				Box(Modifier.padding(top = 3.dp).fillMaxWidth().height(3.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
					Box(Modifier.fillMaxWidth(anteil(p.startDate, p.endDate)).height(3.dp).background(Akzent, RoundedCornerShape(2.dp)))
				}
			}
			if (danach?.name != null) {
				Text(
					"${stringResource(R.string.tt_live_panel_next)} ${danach.start?.format(uhr).orEmpty()}  ${danach.name}",
					fontSize = 12.sp, color = Color(0xFF9CA3AF), maxLines = 1, overflow = TextOverflow.Ellipsis,
				)
			}
		}
	}
}

private fun anteil(start: LocalDateTime?, end: LocalDateTime?): Float {
	if (start == null || end == null) return 0f
	val total = java.time.Duration.between(start, end).seconds.coerceAtLeast(1)
	return (java.time.Duration.between(start, LocalDateTime.now()).seconds.toFloat() / total).coerceIn(0f, 1f)
}
