package org.jellyfin.androidtv.tt

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.constant.Extras
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.composable.AsyncImage
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.userViewsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import org.koin.compose.koinInject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val Akzent = Color(0xFFF97316)
private val uhr = DateTimeFormatter.ofPattern("HH:mm")

/** Auswahl der Senderliste (Tuner-Tag) als Dialog. */
fun showChannelListChooser(context: Context, channelLists: ChannelLists, tags: List<String>, allLabel: String, title: String) {
	val names = listOf(allLabel) + tags
	val selected = channelLists.selected.value
	val current = if (selected.isBlank()) 0 else tags.indexOfFirst { it.equals(selected, true) } + 1
	AlertDialog.Builder(context)
		.setTitle(title)
		.setSingleChoiceItems(names.toTypedArray(), current) { dialog, which ->
			channelLists.select(if (which == 0) "" else tags[which - 1])
			dialog.dismiss()
		}
		.show()
}

/**
 * Live TV – Kanäle (Standardansicht wie in der Weboberfläche): Raster mit Senderlogos (5:3), laufender Sendung
 * und Fortschritt; oben Senderliste, Guide, Multiview und die klassische Übersicht.
 */
class ChannelsFragment : Fragment() {
	/** Zählt jedes Wiedersichtbarwerden (z. B. Zurück aus der Wiedergabe) – dann Fokus neu setzen. */
	private val resumeTick = kotlinx.coroutines.flow.MutableStateFlow(0)

	override fun onResume() {
		super.onResume()
		resumeTick.value += 1
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		val folder = remember {
			arguments?.getString(Extras.Folder)?.let { runCatching { Json.decodeFromString<BaseItemDto>(it) }.getOrNull() }
		}
		Column(Modifier.fillMaxSize()) {
			MainToolbar(MainToolbarActiveButton.LiveTv)
			ChannelsScreen(folder, resumeTick)
		}
	}
}

@Composable
private fun ChannelsScreen(folder: BaseItemDto?, resumeTick: kotlinx.coroutines.flow.StateFlow<Int>) {
	val tick by resumeTick.collectAsState()
	val api = koinInject<ApiClient>()
	val channelLists = koinInject<ChannelLists>()
	val navigation = koinInject<NavigationRepository>()
	val playbackHelper = koinInject<PlaybackHelper>()
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	val selected by channelLists.selected.collectAsState()
	var tags by remember { mutableStateOf<List<String>>(emptyList()) }
	var channels by remember { mutableStateOf<List<BaseItemDto>?>(null) }
	val gridState = rememberLazyGridState()
	val first = remember { FocusRequester() }
	val allLabel = stringResource(R.string.tt_all_channels)
	val chooseTitle = stringResource(R.string.tt_choose_channel_list)

	LaunchedEffect(Unit) {
		tags = channelLists.loadTags(api)
		if (selected.isNotBlank() && tags.none { it.equals(selected, true) }) channelLists.select("")
		// beim ersten Mal nach der Liste fragen (wie in der Weboberfläche)
		if (tags.size > 1 && !channelLists.hasChosen) showChannelListChooser(context, channelLists, tags, allLabel, chooseTitle)
	}

	// Kanäle der gewählten Liste; EPG jede Minute aktualisieren
	// zuletzt behandelte Rückkehr (kein Schlüssel des Fokus-Effekts, sonst bricht er sich selbst ab)
	var handledTick by remember { mutableStateOf(-1) }

	// bei Listenwechsel und bei jeder Rückkehr sofort neu laden (zuletzt gesehener Sender), danach jede Minute
	LaunchedEffect(selected, tick) {
		while (true) {
			val loaded = withContext(Dispatchers.IO) {
				runCatching {
					api.liveTvApi.getLiveTvChannels(
						addCurrentProgram = true,
						fields = setOf(ItemFields.TAGS),
						enableImageTypes = setOf(ImageType.PRIMARY),
						imageTypeLimit = 1,
						sortBy = setOf(ItemSortBy.SORT_NAME),
					).content.items.let { channelLists.filter(it, selected) }
				}.getOrNull()
			}
			if (loaded != null) channels = loaded
			delay(60_000)
		}
	}

	// Fokus beim Öffnen und bei jeder Rückkehr (Zurück aus der Wiedergabe) auf den zuletzt gesehenen Sender:
	// laut Server (auch wenn im Player umgeschaltet wurde), sonst der zuletzt hier gestartete, sonst der erste
	var target by remember { mutableStateOf(0) }
	LaunchedEffect(channels, tick) {
		val list = channels
		if (handledTick == tick || list.isNullOrEmpty()) return@LaunchedEffect
		handledTick = tick
		val recent = LocalDateTime.now().minusHours(12)
		val server = list.withIndex()
			.filter { (_, c) -> c.userData?.lastPlayedDate?.isAfter(recent) == true }
			.maxByOrNull { (_, c) -> c.userData?.lastPlayedDate!! }
		val byApp = list.indexOfFirst { it.id.toString() == channelLists.lastChannelId }.takeIf { it >= 0 }
		// Die Kanalliste kann bis zu 60 s alt sein -> der in der App gemerkte Sender (z. B. aus der Senderleiste
		// im Player) gewinnt, wenn er neuer ist als der laut Server zuletzt gesehene.
		val serverAt = server?.value?.userData?.lastPlayedDate?.atZone(java.time.ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: 0L
		target = when {
			byApp != null && channelLists.lastChannelAt >= serverAt -> byApp
			server != null -> server.index
			else -> byApp ?: 0
		}
		gridState.scrollToItem(target)
		// nach dem Wiederaufbau setzt die App den Fokus selbst auf die Leiste – kurz warten, dann übernehmen
		repeat(20) {
			withFrameNanos { }
			delay(50)
			if (runCatching { first.requestFocus() }.isSuccess && it >= 5) return@LaunchedEffect
		}
	}

	Column(Modifier.fillMaxSize().padding(horizontal = 48.dp)) {
		Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
			Text(stringResource(R.string.tt_channels), fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
			channels?.let { Text("${it.size}", fontSize = 16.sp, color = Color(0xFF9CA3AF)) }
			Spacer(Modifier.width(12.dp))
			if (tags.size > 1) {
				Button(onClick = { showChannelListChooser(context, channelLists, tags, allLabel, chooseTitle) }) {
					Text(stringResource(R.string.tt_channel_list_button, selected.ifBlank { allLabel }))
				}
			}
			Button(onClick = { navigation.navigate(Destinations.liveTvGuide) }) { Text(stringResource(R.string.lbl_live_tv_guide)) }
			Button(onClick = {
				scope.launch {
					val live = folder ?: withContext(Dispatchers.IO) {
						runCatching { api.userViewsApi.getUserViews().content.items.firstOrNull { it.collectionType == CollectionType.LIVETV } }.getOrNull()
					}
					if (live != null) navigation.navigate(Destinations.librarySmartScreen(live))
				}
			}) { Text(stringResource(R.string.tt_overview)) }
		}
		Spacer(Modifier.height(16.dp))

		LazyVerticalGrid(
			columns = GridCells.Fixed(5),
			state = gridState,
			horizontalArrangement = Arrangement.spacedBy(20.dp),
			verticalArrangement = Arrangement.spacedBy(20.dp),
			contentPadding = PaddingValues(bottom = 48.dp, top = 6.dp, start = 6.dp, end = 6.dp),
		) {
			itemsIndexed(channels.orEmpty(), key = { _, c -> c.id }) { index, c ->
				ChannelCard(
					api = api,
					channel = c,
					modifier = if (index == target) Modifier.focusRequester(first) else Modifier,
					onClick = {
						channelLists.lastChannelId = c.id.toString()
						playbackHelper.retrieveAndPlay(c.id, false, context)
					},
				)
			}
		}
	}
}

@Composable
private fun ChannelCard(api: ApiClient, channel: BaseItemDto, modifier: Modifier, onClick: () -> Unit) {
	var focused by remember { mutableStateOf(false) }
	Column(
		modifier
			.onFocusChanged { focused = it.isFocused }
			.onPreviewKeyEvent { e ->
				val code = e.nativeKeyEvent.keyCode
				if (e.type == KeyEventType.KeyUp &&
					(code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)
				) {
					onClick(); true
				} else false
			}
			.focusable()
	) {
		val tag = channel.imageTags?.get(ImageType.PRIMARY)
		Box(
			Modifier
				.fillMaxWidth()
				.aspectRatio(5f / 3f)
				.border(if (focused) 3.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(12.dp))
				.padding(if (focused) 3.dp else 0.dp),
			contentAlignment = Alignment.Center,
		) {
			if (tag != null) {
				AsyncImage(
					url = api.imageApi.getItemImageUrl(itemId = channel.id, imageType = ImageType.PRIMARY, tag = tag, maxHeight = 240),
					aspectRatio = 5f / 3f,
					modifier = Modifier.fillMaxSize(),
				)
			} else {
				Box(Modifier.fillMaxSize().background(Color(0xFF1F2937), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
					Text(channel.name.orEmpty(), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp))
				}
			}
		}
		val p = channel.currentProgram
		Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
			if (p != null) Box(Modifier.fillMaxWidth(anteil(p.startDate, p.endDate)).height(3.dp).background(Akzent, RoundedCornerShape(2.dp)))
		}
		Text(
			listOfNotNull(channel.channelNumber, channel.name).joinToString("  "),
			modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
			color = if (focused) Color.White else Color(0xFFE5E7EB), fontSize = 15.sp, fontWeight = FontWeight.Bold,
			maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
		)
		if (p?.name != null) {
			Text(
				p.name!!, modifier = Modifier.fillMaxWidth(), color = Color(0xFFBFC5CE), fontSize = 13.sp,
				maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
			)
			Text(
				listOfNotNull(p.startDate?.format(uhr), p.endDate?.format(uhr)).joinToString(" – "),
				modifier = Modifier.fillMaxWidth(), color = Color(0xFF9CA3AF), fontSize = 12.sp, textAlign = TextAlign.Center,
			)
		}
	}
}

private fun anteil(start: LocalDateTime?, end: LocalDateTime?): Float {
	if (start == null || end == null) return 0f
	val total = java.time.Duration.between(start, end).seconds.coerceAtLeast(1)
	return (java.time.Duration.between(start, LocalDateTime.now()).seconds.toFloat() / total).coerceIn(0f, 1f)
}
