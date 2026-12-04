package org.jellyfin.androidtv.tt

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.AsyncImage
import org.jellyfin.androidtv.util.profile.createDeviceProfile
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.hlsSegmentApi
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.model.ServerVersion
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

private val Akzent = Color(0xFFF97316)
private val uhr = DateTimeFormatter.ofPattern("HH:mm")

/**
 * Multiview: je Senderliste (Tuner-Tag) ein Bild, weil je Liste nur ein Stream gleichzeitig geht.
 * Startet ohne Stream; OK öffnet die Senderauswahl, Links/Rechts wechselt das Bild (Ton folgt).
 */
class MultiviewFragment : Fragment() {
	private val channelLists by inject<ChannelLists>()

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent { MultiviewScreen(channelLists) }
		}
}

private class TileState(val tag: String) {
	var channel by mutableStateOf<BaseItemDto?>(null)
}

@Composable
private fun MultiviewScreen(channelLists: ChannelLists) {
	val api = koinInject<ApiClient>()
	var tags by remember { mutableStateOf<List<String>?>(null) }
	val tiles = remember { mutableStateListOf<TileState>() }
	var active by remember { mutableIntStateOf(0) }
	var pickerFor by remember { mutableStateOf<Int?>(null) }
	val focus = remember { List(4) { FocusRequester() } }

	LaunchedEffect(Unit) {
		val t = channelLists.loadTags(api)
		tags = t
		tiles.clear()
		t.take(4).forEach { tiles.add(TileState(it)) }
	}

	LaunchedEffect(tiles.size, pickerFor) {
		if (pickerFor == null && tiles.isNotEmpty()) runCatching { focus[active.coerceIn(0, tiles.size - 1)].requestFocus() }
	}

	Box(Modifier.fillMaxSize().background(Color(0xFF05070C))) {
		Column(Modifier.fillMaxSize().padding(16.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Text(stringResource(R.string.tt_multiview), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
				Spacer(Modifier.width(24.dp))
				Text(stringResource(R.string.tt_multiview_hint), fontSize = 14.sp, color = Color(0xFF9CA3AF))
			}
			Spacer(Modifier.height(12.dp))

			val n = tiles.size
			if (n > 0) {
				val rows = if (n > 2) 2 else 1
				Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
					for (r in 0 until rows) {
						Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
							val from = if (rows == 1) 0 else r * 2
							val to = if (rows == 1) n else minOf(n, from + 2)
							for (i in from until to) {
								Tile(
									api = api,
									tile = tiles[i],
									// der Fernseher hat nur 2 Hardware-Decoder: Bild 3 und 4 kleiner und per Software dekodieren
									software = i >= 2,
									isActive = active == i,
									modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(focus[i]),
									onFocused = { active = i },
									onOk = { pickerFor = i },
								)
							}
						}
					}
				}
			}
		}

		pickerFor?.let { i ->
			val tile = tiles.getOrNull(i)
			if (tile != null) {
				ChannelPicker(
					api = api,
					channelLists = channelLists,
					tag = tile.tag,
					current = tile.channel?.id,
					onPick = { channel ->
						tile.channel = channel
						pickerFor = null
					},
					onClose = { pickerFor = null },
				)
			}
		}
	}
}

@OptIn(UnstableApi::class)
@Composable
private fun Tile(
	api: ApiClient,
	tile: TileState,
	software: Boolean,
	isActive: Boolean,
	modifier: Modifier,
	onFocused: () -> Unit,
	onOk: () -> Unit,
) {
	val context = LocalContext.current
	val userPreferences = koinInject<UserPreferences>()
	val serverVersion = koinInject<ServerVersion>()
	val scope = rememberCoroutineScope()
	var status by remember { mutableStateOf("") }
	var showInfo by remember { mutableStateOf(true) }
	val player = remember {
		val builder = if (software) {
			// nur Software-Decoder (FFmpeg) für Video und Ton – die 2 Hardware-Decoder bleiben Bild 1 und 2
			val renderers = androidx.media3.exoplayer.RenderersFactory { handler, videoListener, audioListener, _, _ ->
				// Video: Androids eigener Software-Decoder (c2.android.avc …) – der FFmpeg-Decoder kann kein H.264-Video
				val softwareOnly = androidx.media3.exoplayer.mediacodec.MediaCodecSelector { mime, secure, tunneling ->
					androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime, secure, tunneling).filter { it.softwareOnly }
				}
				arrayOf<androidx.media3.exoplayer.Renderer>(
					androidx.media3.exoplayer.video.MediaCodecVideoRenderer(context, softwareOnly, 5_000, handler, videoListener, 50),
					androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer(handler, audioListener),
				)
			}
			ExoPlayer.Builder(context, renderers)
		} else ExoPlayer.Builder(context)
		builder.build().apply {
			playWhenReady = true
		}
	}
	val loadingText = stringResource(R.string.tt_multiview_loading)
	val errorText = stringResource(R.string.tt_multiview_error)

	DisposableEffect(player) {
		val listener = object : Player.Listener {
			override fun onPlayerError(error: PlaybackException) { status = errorText }
			override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) status = "" }
		}
		player.addListener(listener)
		onDispose { player.removeListener(listener); player.release() }
	}

	// Ton nur auf dem aktiven Bild
	LaunchedEffect(isActive) { player.volume = if (isActive) 1f else 0f }

	// Stream zum gewählten Sender öffnen; beim Wechsel/Verlassen wieder freigeben
	val channelId = tile.channel?.id
	DisposableEffect(channelId) {
		var playSessionId: String? = null
		var liveStreamId: String? = null
		val job = if (channelId == null) null else scope.launch {
			status = loadingText
			showInfo = true
			runCatching {
				val profile = if (software) softwareTileProfile()
				else withContext(Dispatchers.Default) { createDeviceProfile(context, userPreferences, serverVersion) }
				val info = withContext(Dispatchers.IO) {
					api.mediaInfoApi.getPostedPlaybackInfo(
						channelId,
						PlaybackInfoDto(
							userId = null,
							deviceProfile = profile,
							enableDirectPlay = false,
							enableDirectStream = false,
							// Software-Bilder: verkleinert neu kodieren lassen (Viertelbild, wenig CPU auf dem Fernseher)
							maxStreamingBitrate = if (software) 1_000_000 else null,
							allowVideoStreamCopy = !software,
							allowAudioStreamCopy = true,
							autoOpenLiveStream = true,
						),
					).content
				}
				playSessionId = info.playSessionId
				val source = info.mediaSources.firstOrNull()
				liveStreamId = source?.liveStreamId
				val url = source?.transcodingUrl ?: error("kein Stream")
				player.setMediaItem(
					MediaItem.Builder().setUri(api.baseUrl + url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
				)
				player.prepare()
			}.onFailure { status = errorText }
			delay(6000)
			showInfo = false
		}
		onDispose {
			job?.cancel()
			player.stop()
			player.clearMediaItems()
			val ps = playSessionId
			val ls = liveStreamId
			if (ps != null || ls != null) {
				kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
					if (ps != null) runCatching { api.hlsSegmentApi.stopEncodingProcess(api.deviceInfo.id, ps) }
					if (ls != null) runCatching { api.mediaInfoApi.closeLiveStream(ls) }
				}
			}
		}
	}

	Box(
		modifier
			.border(if (isActive) 3.dp else 1.dp, if (isActive) Akzent else Color(0xFF374151), RoundedCornerShape(10.dp))
			.background(Color.Black, RoundedCornerShape(10.dp))
			.padding(3.dp)
			.onFocusChanged { if (it.isFocused) onFocused() }
			.onPreviewKeyEvent { e ->
				val code = e.nativeKeyEvent.keyCode
				if (e.type == KeyEventType.KeyUp &&
					(code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)
				) {
					onOk(); true
				} else false
			}
			.focusable()
	) {
		AndroidView(
			factory = { ctx ->
				PlayerView(ctx).apply {
					useController = false
					resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
					this.player = player
					isFocusable = false
				}
			},
			modifier = Modifier.fillMaxSize(),
		)

		// Kopf: Liste
		Text(
			tile.tag,
			modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
				.background(Color(0xAA000000), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
			fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Bold,
		)

		val ch = tile.channel
		when {
			ch == null -> Text(
				stringResource(R.string.tt_multiview_choose_channel) + "  (OK)",
				modifier = Modifier.align(Alignment.Center), color = Color(0xFF9CA3AF), fontSize = 18.sp,
			)
			status.isNotEmpty() -> Text(status, modifier = Modifier.align(Alignment.Center), color = Color(0xFFD1D5DB), fontSize = 18.sp)
		}

		if (ch != null && (showInfo || isActive && status.isEmpty() && showInfo)) {
			Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xCC000000)).padding(12.dp)) {
				ChannelLine(api, ch, big = true)
			}
		}
	}
}

@Composable
private fun ChannelPicker(
	api: ApiClient,
	channelLists: ChannelLists,
	tag: String,
	current: UUID?,
	onPick: (BaseItemDto) -> Unit,
	onClose: () -> Unit,
) {
	var channels by remember { mutableStateOf<List<BaseItemDto>?>(null) }
	val listState = rememberLazyListState()
	val first = remember { FocusRequester() }
	BackHandler { onClose() }

	LaunchedEffect(tag) {
		channels = withContext(Dispatchers.IO) {
			runCatching {
				api.liveTvApi.getLiveTvChannels(
					addCurrentProgram = true,
					fields = setOf(ItemFields.TAGS),
					enableImageTypes = setOf(ImageType.PRIMARY),
					imageTypeLimit = 1,
				).content.items.let { channelLists.filter(it, tag) }
			}.getOrDefault(emptyList())
		}
	}

	val start = channels?.indexOfFirst { it.id == current }?.coerceAtLeast(0) ?: 0
	LaunchedEffect(channels) {
		if (!channels.isNullOrEmpty()) {
			listState.scrollToItem(start)
			runCatching { first.requestFocus() }
		}
	}

	Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.CenterEnd) {
		Column(
			Modifier.fillMaxHeight().width(520.dp).background(Color(0xFF0B1220)).padding(16.dp)
		) {
			Text("${stringResource(R.string.tt_multiview_choose_channel)} – $tag", fontSize = 20.sp, color = Color.White, fontWeight = FontWeight.Bold)
			Spacer(Modifier.height(10.dp))
			LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
				itemsIndexed(channels.orEmpty(), key = { _, c -> c.id }) { index, c ->
					var focused by remember { mutableStateOf(false) }
					Box(
						Modifier
							.fillMaxWidth()
							.then(if (index == start) Modifier.focusRequester(first) else Modifier)
							.onFocusChanged { focused = it.isFocused }
							.background(if (focused) Color(0xFF1F2937) else Color.Transparent, RoundedCornerShape(8.dp))
							.border(if (focused) 2.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(8.dp))
							.onPreviewKeyEvent { e ->
								val code = e.nativeKeyEvent.keyCode
								if (e.type == KeyEventType.KeyUp &&
									(code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)
								) {
									onPick(c); true
								} else false
							}
							.focusable()
							.padding(8.dp)
					) {
						ChannelLine(api, c, big = false)
					}
				}
			}
		}
	}
}

/** Logo, Nummer/Name und laufende Sendung mit Fortschritt. */
@Composable
private fun ChannelLine(api: ApiClient, c: BaseItemDto, big: Boolean) {
	val h = if (big) 44.dp else 36.dp
	Row(verticalAlignment = Alignment.CenterVertically) {
		Box(Modifier.size(width = h * 5 / 3, height = h), contentAlignment = Alignment.Center) {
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
			Text(name, fontSize = if (big) 18.sp else 16.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
			val p = c.currentProgram
			if (p?.name != null) {
				val zeit = listOfNotNull(p.startDate?.format(uhr), p.endDate?.format(uhr)).joinToString("–")
				Text("$zeit  ${p.name}", fontSize = 14.sp, color = Color(0xFFD1D5DB), maxLines = 1, overflow = TextOverflow.Ellipsis)
				val anteil = fortschritt(p.startDate, p.endDate)
				Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
					Box(Modifier.fillMaxWidth(anteil).height(3.dp).background(Akzent, RoundedCornerShape(2.dp)))
				}
			}
		}
	}
}

private fun fortschritt(start: LocalDateTime?, end: LocalDateTime?): Float {
	if (start == null || end == null) return 0f
	val now = LocalDateTime.now()
	val total = java.time.Duration.between(start, end).seconds.coerceAtLeast(1)
	return (java.time.Duration.between(start, now).seconds.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * Profil für Software-Bilder (Multiview 3 und 4): Server kodiert auf 640x360 mit höchstens 25 Bildern/s um,
 * damit der Prozessor des Fernsehers zwei solche Bilder schafft (540p50 ließ ~80 % der Bilder fallen).
 */
private fun softwareTileProfile() = org.jellyfin.sdk.model.deviceprofile.buildDeviceProfile {
	maxStreamingBitrate = 1_000_000
	transcodingProfile {
		type = org.jellyfin.sdk.model.api.DlnaProfileType.VIDEO
		context = org.jellyfin.sdk.model.api.EncodingContext.STREAMING
		container = org.jellyfin.androidtv.constant.Codec.Container.TS
		protocol = org.jellyfin.sdk.model.api.MediaStreamProtocol.HLS
		videoCodec(org.jellyfin.androidtv.constant.Codec.Video.H264)
		audioCodec(org.jellyfin.androidtv.constant.Codec.Audio.AAC)
		copyTimestamps = false
	}
	codecProfile {
		type = org.jellyfin.sdk.model.api.CodecType.VIDEO
		codec = org.jellyfin.androidtv.constant.Codec.Video.H264
		conditions {
			org.jellyfin.sdk.model.api.ProfileConditionValue.WIDTH lowerThanOrEquals 640
			org.jellyfin.sdk.model.api.ProfileConditionValue.HEIGHT lowerThanOrEquals 360
			org.jellyfin.sdk.model.api.ProfileConditionValue.VIDEO_FRAMERATE lowerThanOrEquals 25
		}
	}
}
