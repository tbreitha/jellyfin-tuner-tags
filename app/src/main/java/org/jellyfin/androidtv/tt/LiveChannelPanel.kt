package org.jellyfin.androidtv.tt

import android.content.Context
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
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
private val uhr = DateTimeFormatter.ofPattern("HH:mm")

/** Nach so langer Zeit ohne Taste blendet sich die Leiste selbst aus. */
private const val AUTO_HIDE_MS = 30_000L

/**
 * Halbtransparente Senderleiste links über dem laufenden Live-TV-Bild (Tuner-Tags-Variante).
 *
 * Zurück beim Fernsehen öffnet sie, ▲▼ wählt, OK schaltet um und blendet aus, ▶ blendet ohne Umschalten aus,
 * ein zweites Zurück beendet die Wiedergabe (zur Kanalansicht).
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
	private val data = PanelData()
	private var loadJob: Job? = null
	private var loadedAt = 0L

	val isVisible: Boolean get() = visible

	private val view = ComposeView(context).apply {
		layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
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
				)
			}
		}
	}

	init {
		parent.addView(view)
	}

	/** Senderliste (mit laufender und nächster Sendung) im Hintergrund laden; höchstens alle 60 s neu. */
	fun preload() {
		if (loadJob?.isActive == true || System.currentTimeMillis() - loadedAt < 60_000) return
		loadJob = scope.launch { data.load(); loadedAt = System.currentTimeMillis() }
	}

	fun show(currentChannel: UUID?) {
		current = currentChannel
		openCount++
		visible = true
		preload()
	}

	/** Nachbarsender in der gewählten Liste (step +1 = nächster, -1 = vorheriger, am Ende wird umgebrochen). */
	fun neighbour(currentChannel: UUID?, step: Int): UUID? {
		val list = data.channels
		if (list.isNullOrEmpty()) { preload(); return null }
		val i = list.indexOfFirst { it.id == currentChannel }
		if (i < 0) return list.first().id
		return list[Math.floorMod(i + step, list.size)].id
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
) {
	val api = koinInject<ApiClient>()
	val channels = data.channels
	val next = data.next
	val tag = data.tag
	var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
	val listState = rememberLazyListState()
	val focus = remember { FocusRequester() }
	var scrolled by remember { mutableStateOf(false) }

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

	Box(
		Modifier
			.fillMaxHeight()
			.width(600.dp)
			.background(Brush.horizontalGradient(listOf(Color(0xD9000000), Color(0xA6000000), Color(0x00000000))))
			.onPreviewKeyEvent { e ->
				lastKey = System.currentTimeMillis()
				val code = e.nativeKeyEvent.keyCode
				when {
					code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_ESCAPE -> {
						// zweites Zurück: Wiedergabe beenden (Taste beim Drücken auswerten, Loslassen schlucken)
						if (e.type == KeyEventType.KeyDown) onExit()
						true
					}
					code == KeyEvent.KEYCODE_DPAD_RIGHT -> {
						if (e.type == KeyEventType.KeyDown) onClose()
						true
					}
					code == KeyEvent.KEYCODE_DPAD_LEFT -> true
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
							.onFocusChanged { focused = it.isFocused }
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
