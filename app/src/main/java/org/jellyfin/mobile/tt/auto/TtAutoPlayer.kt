package org.jellyfin.mobile.tt.auto

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.mobile.player.deviceprofile.DeviceProfileBuilder
import org.jellyfin.mobile.player.source.RemoteJellyfinMediaSource
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.audioApi
import org.jellyfin.sdk.api.client.extensions.hlsSegmentApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.videosApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber

/**
 * Tuner-Tags: Live-TV-Wiedergabe für Android Auto. Nutzt denselben Weg wie der Player der App
 * (PlaybackInfo mit dem Geräteprofil, FFmpeg-Decoder für AC3/E-AC3), meldet Start/Stopp an den Server
 * und beendet Transkodierung bzw. Live-Stream beim Umschalten.
 */
class TtAutoPlayer(context: Context) : KoinComponent {
    private val api: ApiClient by inject()
    private val profiles: DeviceProfileBuilder by inject()
    private val mediaSourceFactory: MediaSource.Factory by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * Ton-Versatz in ms (-2000..+2000): + = Ton später, − = Ton früher (Bild wartet).
     * Gegen Verzögerung durch Autoradio/Funkadapter: negativen Wert wählen. Wirkt sofort.
     */
    @Volatile
    var audioOffsetMs: Int = TtLiveTv.audioOffset(context)

    private val renderersFactory = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
            val sink = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
            // Das Bild richtet sich nach der Ton-Uhr -> deren Position verschieben
            return object : ForwardingAudioSink(sink) {
                override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                    val position = super.getCurrentPositionUs(sourceEnded)
                    if (position == AudioSink.CURRENT_POSITION_NOT_SET) return position
                    return (position + audioOffsetMs * 1000L).coerceAtLeast(0)
                }
            }
        }
    }.setEnableDecoderFallback(true).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

    val player: ExoPlayer = ExoPlayer.Builder(context, renderersFactory).build().apply {
        // Audiofokus selbst verwalten (wie bei VLC): Android 16+ lehnt Fokus-Anfragen der Projektions-App teils ab
        // („AudioHardening … ignored“) – ExoPlayer hielt dann an und das Bild blieb stehen
        setAudioAttributes(
            androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            false,
        )
        playWhenReady = true
    }

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
    private var focus: android.media.AudioFocusRequest? = null

    /** Anderer Ton hat den Fokus genommen (Telefon, Sprachassistent) – danach weiterspielen. */
    private var pausedByFocus = false

    private fun requestFocus() {
        if (focus != null) return
        val request = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    android.media.AudioManager.AUDIOFOCUS_LOSS, android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        if (player.playWhenReady) pausedByFocus = true
                        player.pause()
                    }
                    android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player.volume = DUCK_VOLUME
                    android.media.AudioManager.AUDIOFOCUS_GAIN -> {
                        player.volume = 1f
                        if (pausedByFocus) player.play()
                        pausedByFocus = false
                    }
                }
            }
            .build()
        focus = request
        // Antwort egal: auch ohne zugeteilten Fokus abspielen (die Anfrage wird sonst nur protokolliert)
        val result = audio?.requestAudioFocus(request)
        if (result != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) Timber.i("Audiofokus nicht zugeteilt (%s) – spiele trotzdem", result)
    }

    private fun abandonFocus() {
        focus?.let { audio?.abandonAudioFocusRequest(it) }
        focus = null
        pausedByFocus = false
    }

    /** Lenkradtasten bzw. „nächster/vorheriger Titel“: +1 / -1. */
    var onSkip: (Int) -> Unit = {}

    // Mediensitzung, damit Lenkradtasten und Autoradio-Tasten hier ankommen (nächster/vorheriger Titel = Sender ±1)
    private val sessionPlayer = object : ForwardingPlayer(player) {
        private val skipCommands = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        )

        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().addAll(*skipCommands).build()

        override fun isCommandAvailable(command: Int): Boolean = command in skipCommands || super.isCommandAvailable(command)

        override fun seekToNext() = onSkip(1)
        override fun seekToNextMediaItem() = onSkip(1)
        override fun seekToPrevious() = onSkip(-1)
        override fun seekToPreviousMediaItem() = onSkip(-1)

        // Sprachbefehle („spiele ZDF“) kommen als neue Liste mit Suchbegriff – die Suche erledigt [onVoice],
        // der laufende Stream darf dabei nicht ersetzt oder geleert werden
        override fun setMediaItems(mediaItems: MutableList<MediaItem>) = Unit
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) = Unit
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) = Unit
        override fun setMediaItem(mediaItem: MediaItem) = Unit
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) = Unit
        override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) = Unit
        override fun addMediaItems(mediaItems: MutableList<MediaItem>) = Unit
        override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) = Unit
    }

    /** Sprachbefehl mit Suchbegriff („Hey Google, spiele ZDF auf Jellyfin AA“). */
    var onVoice: (String) -> Unit = {}

    private val sessionCallback = object : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): com.google.common.util.concurrent.ListenableFuture<MutableList<MediaItem>> {
            val query = mediaItems.firstNotNullOfOrNull { it.requestMetadata.searchQuery?.takeIf(String::isNotBlank) }
            if (query != null) {
                Timber.i("Sprachbefehl: %s", query)
                scope.launch { onVoice(query) }
            }
            return com.google.common.util.concurrent.Futures.immediateFuture(mutableListOf())
        }
    }

    // Mediensitzung nur solange dieser Player wirklich spielt: beide Einstiege (Vollbild / geteilt) haben je einen
    // Player – eine untätige Sitzung („pausiert“) bekäme sonst die Pause-Taste und die laufende Wiedergabe nicht
    private var session: MediaSession? = null
    private val context = context

    /** Sender aus einer eigenen M3U-Liste (direkt über VLC, ohne Jellyfin-Server); null = keiner. */
    var direct: TtM3uChannel? = null
        private set

    /** VLC für M3U-Sender (IPTV-Streams, die Androids Decoder nicht abspielen). */
    val vlc = TtVlcPlayer(context)

    /** VLC übernimmt die Bildfläche (true) bzw. gibt sie an ExoPlayer zurück (false). */
    var onVlcActive: (Boolean) -> Unit = {}

    /** M3U-Sender direkt von seiner Adresse abspielen (VLC, Software-Decoding). */
    fun playDirect(channel: TtM3uChannel, url: String = channel.url) {
        stop()
        current = null
        currentItem = null
        direct = channel
        vlc.audioDelayMs = audioOffsetMs
        onVlcActive(true)
        vlc.play(url)
    }

    private fun openSession() {
        if (session != null) return
        session = runCatching {
            MediaSession.Builder(context, sessionPlayer)
                .setId("jellyfin-aa-live-tv-${System.identityHashCode(this)}")
                .setCallback(sessionCallback)
                .build()
        }.onFailure { Timber.w(it, "Mediensitzung") }.getOrNull()
    }

    private fun closeSession() {
        session?.release()
        session = null
    }

    private var source: RemoteJellyfinMediaSource? = null

    /** Gerade gespielter Sender. */
    var current: BaseItemDto? = null
        private set

    /** Gerade gespieltes Mediathek-Element (Film, Folge, Titel); null bei Live-TV. */
    var currentItem: BaseItemDto? = null
        private set

    /** Fehlermeldung bei Wiedergabefehler (Text für die Anzeige). */
    var onError: (String) -> Unit = {}

    /** Mediathek-Element zu Ende gespielt (nächstes aus der Warteschlange). */
    var onEnded: () -> Unit = {}

    private var progressJob: Job? = null

    /** Läuft wirklich (Bild/Ton kommen) – für das automatische Neuverbinden. */
    var onPlaying: () -> Unit = {}

    // hängt der Stream (Puffern ohne Ende, z. B. Funkloch ohne Fehlermeldung)? -> wie ein Fehler behandeln
    private var stallJob: Job? = null

    private val appPrefs = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

    /** Ton-Versatz am Handy geändert: sofort für ExoPlayer und VLC übernehmen. */
    private val offsetListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TtLiveTv.PREF_AUDIO_OFFSET) {
            val ms = TtLiveTv.audioOffset(context)
            scope.launch {
                audioOffsetMs = ms
                vlc.audioDelayMs = ms
            }
        }
    }

    init {
        appPrefs.registerOnSharedPreferenceChangeListener(offsetListener)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Timber.e(error, "Auto-Wiedergabe")
                stallJob?.cancel()
                onError(error.errorCodeName)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && currentItem != null) onEnded()
                stallJob?.cancel()
                if (state == Player.STATE_BUFFERING && (current != null || currentItem != null || (direct != null && vodPlaying))) {
                    stallJob = scope.launch {
                        delay(STALL_MS)
                        if (player.playbackState == Player.STATE_BUFFERING && player.playWhenReady) {
                            Timber.w("Auto-Wiedergabe hängt seit %d s", STALL_MS / 1000)
                            onError("Stream hängt")
                        }
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (currentItem != null) reportProgress()
                if (isPlaying) onPlaying()
            }
        })
    }

    /** Mediathek-Element abspielen (Film, Folge, Musiktitel) ab [startTicks]; Fortschritt wird an den Server gemeldet. */
    suspend fun playItem(item: BaseItemDto, maxBitrate: Int, startTicks: Long = 0): Result<Unit> {
        stop()
        current = null
        currentItem = item
        val audio = TtLibrary.isAudio(item)
        val src = try {
            val info = withContext(Dispatchers.IO) {
                api.mediaInfoApi.getPostedPlaybackInfo(
                    itemId = item.id,
                    data = PlaybackInfoDto(
                        deviceProfile = profiles.getDeviceProfile(),
                        maxStreamingBitrate = maxBitrate,
                        startTimeTicks = startTicks.takeIf { it > 0 },
                        // Datei direkt vom Server (statisch) ist unterwegs genauso erreichbar wie ein Stream
                        enableDirectPlay = true,
                        enableDirectStream = true,
                        enableTranscoding = true,
                    ),
                ).content
            }
            val sourceInfo = info.mediaSources.firstOrNull()
                ?: return Result.failure(IllegalStateException("Keine Quelle (${info.errorCode})"))
            RemoteJellyfinMediaSource(
                itemId = item.id,
                item = item,
                sourceInfo = sourceInfo,
                playSessionId = requireNotNull(info.playSessionId),
                liveStreamId = sourceInfo.liveStreamId,
                maxStreamingBitrate = maxBitrate,
                playbackDetails = null,
            )
        } catch (e: Exception) {
            return Result.failure(e)
        }
        source = src
        val (url, mime) = if (audio) audioUrl(src) else streamUrl(src)
        Timber.i("Auto-Mediathek %s: %s", src.playMethod, url.substringBefore('?'))
        val metadata = MediaMetadata.Builder()
            .setTitle(item.name)
            .setArtist(item.seriesName ?: item.albumArtist ?: item.artists?.firstOrNull())
            .setAlbumTitle(item.album)
            .build()
        val mediaItem = MediaItem.Builder().setMediaId(item.id.toString()).setUri(url).setMimeType(mime).setMediaMetadata(metadata).build()
        openSession()
        player.setMediaSource(mediaSourceFactory.createMediaSource(mediaItem))
        // wie der Player der App: Server kennt die Startstelle, der Player springt hin (HLS-Liste umfasst den ganzen Film)
        if (startTicks > 0) player.seekTo(startTicks / 10_000)
        requestFocus()
        player.prepare()
        player.play()
        reportStart(src, canSeek = true, positionTicks = startTicks)
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                delay(PROGRESS_MS)
                reportProgress()
            }
        }
        return Result.success(Unit)
    }

    /**
     * Quelle für Filme ohne Jellyfin: einfacher HTTP-Abruf ohne den Download-Zwischenspeicher der App – dessen Schlüssel
     * erwartet eine Jellyfin-Kennung in der Adresse (sonst „Invalid UUID string: null“). Widevine über den Standardweg.
     */
    private val vodSourceFactory: MediaSource.Factory by lazy {
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(androidx.media3.common.util.Util.getUserAgent(context, "Watchify"))
            .setAllowCrossProtocolRedirects(true)
        androidx.media3.exoplayer.source.DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(context, http))
            .setDrmSessionManagerProvider { item -> widevineL3(item, http) }
    }

    /**
     * Widevine nur in Software (L3): mit L1 liefert der Decoder geschützte Bildpuffer, die die Zeichenfläche für
     * Android Auto nicht darstellen kann – Android beendet die App dann („Protected content … not supported“).
     */
    private fun widevineL3(item: MediaItem, http: androidx.media3.datasource.HttpDataSource.Factory): androidx.media3.exoplayer.drm.DrmSessionManager {
        val drm = item.localConfiguration?.drmConfiguration ?: return androidx.media3.exoplayer.drm.DrmSessionManager.DRM_UNSUPPORTED
        val license = drm.licenseUri?.toString() ?: return androidx.media3.exoplayer.drm.DrmSessionManager.DRM_UNSUPPORTED
        return androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(drm.scheme) { uuid ->
                try {
                    androidx.media3.exoplayer.drm.FrameworkMediaDrm.newInstance(uuid).apply {
                        runCatching { setPropertyString("securityLevel", "L3") }.onFailure { Timber.w(it, "Widevine L3") }
                    }
                } catch (e: androidx.media3.exoplayer.drm.UnsupportedDrmException) {
                    Timber.w(e, "Widevine")
                    androidx.media3.exoplayer.drm.DummyExoMediaDrm()
                }
            }
            .build(
                androidx.media3.exoplayer.drm.HttpMediaDrmCallback(license, http).apply {
                    drm.licenseRequestHeaders.forEach { (k, v) -> setKeyRequestProperty(k, v) }
                },
            )
    }

    /** Film eines kostenlosen Angebots (Netzkino, JustWatch TV) läuft – ohne Jellyfin-Server, nichts zu melden. */
    private var vodPlaying = false

    /** Film eines kostenlosen Angebots direkt von seiner Adresse abspielen (ExoPlayer; JustWatch mit Widevine). */
    fun playVod(item: BaseItemDto, stream: TtVodStream, startMs: Long = 0) {
        stop()
        current = null
        currentItem = item
        vodPlaying = true
        Timber.i("Auto-Film %s", stream.url.substringBefore('?'))
        exoPlay(item.id.toString(), item.name, stream, startMs)
    }

    /**
     * Sender einer eingebauten Liste mit Kopierschutz (RTL+) über ExoPlayer statt VLC; zählt wie ein M3U-Sender
     * ([direct]: Kanal +/−, Favoriten, Infoleiste).
     */
    fun playDirectDrm(channel: TtM3uChannel, stream: TtVodStream) {
        stop()
        current = null
        currentItem = null
        direct = channel
        vodPlaying = true
        Timber.i("Auto-Sender (DRM) %s", stream.url.substringBefore('?'))
        exoPlay(channel.url, channel.name, stream, 0)
    }

    private fun exoPlay(id: String, title: String?, stream: TtVodStream, startMs: Long) {
        val metadata = MediaMetadata.Builder().setTitle(title).build()
        val builder = MediaItem.Builder().setMediaId(id).setUri(stream.url).setMediaMetadata(metadata)
        stream.mimeType?.let { builder.setMimeType(it) }
        stream.widevineLicenseUrl?.let {
            builder.setDrmConfiguration(
                MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).setLicenseUri(it).setLicenseRequestHeaders(stream.licenseHeaders).build(),
            )
        }
        openSession()
        // mehrsprachige Filme (JustWatch): deutschen Ton bevorzugen
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredAudioLanguage("de").build()
        player.setMediaSource(vodSourceFactory.createMediaSource(builder.build()))
        if (startMs > 0) player.seekTo(startMs)
        requestFocus()
        player.prepare()
        player.play()
    }

    /** Position im Film (ms). */
    val positionMs: Long get() = player.currentPosition

    /** Gesamtdauer (ms) laut Server, sonst laut Player. */
    val durationMs: Long
        get() = currentItem?.runTimeTicks?.let { it / 10_000 } ?: player.duration.takeIf { it > 0 } ?: 0

    /** Spulen um [deltaMs] (Live-TV: nicht möglich). */
    fun seekBy(deltaMs: Long) {
        if (currentItem == null) return
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0)
        val max = player.duration.takeIf { it > 0 }
        player.seekTo(if (max != null) target.coerceAtMost(max - 1_000) else target)
    }

    private fun audioUrl(src: RemoteJellyfinMediaSource): Pair<String, String?> {
        val info = src.sourceInfo
        return when (src.playMethod) {
            PlayMethod.TRANSCODE -> {
                val path = requireNotNull(info.transcodingUrl) { "Keine Transkodier-Adresse" }
                api.createUrl(path) to (if (info.transcodingSubProtocol == MediaStreamProtocol.HLS) MimeTypes.APPLICATION_M3U8 else null)
            }
            else -> api.audioApi.getAudioStreamUrl(
                itemId = src.itemId,
                static = true,
                playSessionId = src.playSessionId,
                mediaSourceId = src.id,
                deviceId = api.deviceInfo.id,
            ) to null
        }
    }

    private fun reportProgress() {
        val src = source ?: return
        if (currentItem == null) return
        val position = positionMs * 10_000
        val paused = !player.playWhenReady
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    api.playStateApi.reportPlaybackProgress(
                        PlaybackProgressInfo(
                            canSeek = true,
                            itemId = src.itemId,
                            mediaSourceId = src.id,
                            playSessionId = src.playSessionId,
                            playMethod = src.playMethod,
                            positionTicks = position,
                            isPaused = paused,
                            isMuted = false,
                            repeatMode = RepeatMode.REPEAT_NONE,
                            playbackOrder = PlaybackOrder.DEFAULT,
                        ),
                    )
                }
            }.onFailure { Timber.w(it, "reportPlaybackProgress") }
        }
    }

    /** Sender abspielen; vorheriger Stream wird beim Server beendet. */
    suspend fun play(channel: BaseItemDto, maxBitrate: Int, programme: String? = null): Result<Unit> {
        stop()
        currentItem = null
        current = channel
        // Direktwiedergabe (lokaler Tuner-Pfad) wäre unterwegs nicht erreichbar -> Direct Stream oder Transkodierung
        // Live TV: ohne mediaSourceId anfragen (Live-Quellen haben eigene IDs, nicht die Sender-ID)
        val src = try {
            val info = withContext(Dispatchers.IO) {
                api.mediaInfoApi.getPostedPlaybackInfo(
                    itemId = channel.id,
                    data = PlaybackInfoDto(
                        deviceProfile = profiles.getDeviceProfile(),
                        maxStreamingBitrate = maxBitrate,
                        autoOpenLiveStream = true,
                        enableDirectPlay = false,
                    ),
                ).content
            }
            val sourceInfo = info.mediaSources.firstOrNull()
                ?: return Result.failure(IllegalStateException("Keine Quelle (${info.errorCode})"))
            RemoteJellyfinMediaSource(
                itemId = channel.id,
                item = channel,
                sourceInfo = sourceInfo,
                playSessionId = requireNotNull(info.playSessionId),
                liveStreamId = sourceInfo.liveStreamId,
                maxStreamingBitrate = maxBitrate,
                playbackDetails = null,
            )
        } catch (e: Exception) {
            return Result.failure(e)
        }
        source = src
        val (url, mime) = streamUrl(src)
        Timber.i("Auto-Wiedergabe %s: %s", src.playMethod, url.substringBefore('?'))
        // Titel für Autoradio/Android-Auto-Medienanzeige: Sender und laufende Sendung
        val metadata = MediaMetadata.Builder()
            .setTitle(TtLiveTv.label(channel))
            .setArtist(programme)
            .setStation(channel.name)
            .build()
        val item = MediaItem.Builder().setMediaId(channel.id.toString()).setUri(url).setMimeType(mime).setMediaMetadata(metadata).build()
        openSession()
        player.setMediaSource(mediaSourceFactory.createMediaSource(item))
        requestFocus()
        player.prepare()
        player.play()
        reportStart(src, canSeek = false, positionTicks = null)
        return Result.success(Unit)
    }

    private fun streamUrl(src: RemoteJellyfinMediaSource): Pair<String, String?> {
        val info = src.sourceInfo
        return when (src.playMethod) {
            PlayMethod.DIRECT_PLAY -> when (info.protocol) {
                MediaProtocol.HTTP -> requireNotNull(info.path) to null
                else -> api.videosApi.getVideoStreamUrl(
                    itemId = src.itemId,
                    static = true,
                    playSessionId = src.playSessionId,
                    mediaSourceId = src.id,
                    deviceId = api.deviceInfo.id,
                    liveStreamId = src.liveStreamId,
                ) to null
            }
            PlayMethod.DIRECT_STREAM -> api.videosApi.getVideoStreamByContainerUrl(
                itemId = src.itemId,
                container = info.container ?: "ts",
                static = true,
                playSessionId = src.playSessionId,
                mediaSourceId = src.id,
                deviceId = api.deviceInfo.id,
                liveStreamId = src.liveStreamId,
            ) to null
            PlayMethod.TRANSCODE -> {
                val path = requireNotNull(info.transcodingUrl) { "Keine Transkodier-Adresse" }
                require(info.transcodingSubProtocol == MediaStreamProtocol.HLS) { "Nicht unterstützt: ${info.transcodingSubProtocol}" }
                api.createUrl(path) to MimeTypes.APPLICATION_M3U8
            }
        }
    }

    private fun reportStart(src: RemoteJellyfinMediaSource, canSeek: Boolean, positionTicks: Long?) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    api.playStateApi.reportPlaybackStart(
                        PlaybackStartInfo(
                            itemId = src.itemId,
                            playMethod = src.playMethod,
                            playSessionId = src.playSessionId,
                            liveStreamId = src.liveStreamId,
                            mediaSourceId = src.id,
                            isPaused = false,
                            isMuted = false,
                            canSeek = canSeek,
                            positionTicks = positionTicks,
                            repeatMode = RepeatMode.REPEAT_NONE,
                            playbackOrder = PlaybackOrder.DEFAULT,
                        ),
                    )
                }
            }.onFailure { Timber.w(it, "reportPlaybackStart") }
        }
    }

    /** Wiedergabe beenden und beim Server melden (Transkodierung/Live-Stream werden freigegeben). */
    fun stop() {
        stallJob?.cancel()
        closeSession()
        if (direct != null) {
            if (!vodPlaying) {
                vlc.stop()
                onVlcActive(false)
            }
            direct = null
        }
        if (vodPlaying) {
            vodPlaying = false
            player.stop()
            player.clearMediaItems()
            abandonFocus()
        }
        val src = source ?: return
        source = null
        progressJob?.cancel()
        progressJob = null
        // Mediathek: Position mitschicken -> am Fernseher/Handy an derselben Stelle weiterschauen
        val position = if (currentItem != null) positionMs * 10_000 else null
        player.stop()
        player.clearMediaItems()
        abandonFocus()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                api.playStateApi.reportPlaybackStopped(
                    PlaybackStopInfo(
                        itemId = src.itemId,
                        mediaSourceId = src.id,
                        playSessionId = src.playSessionId,
                        liveStreamId = src.liveStreamId,
                        positionTicks = position,
                        failed = false,
                    ),
                )
            }.onFailure { Timber.w(it, "reportPlaybackStopped") }
            if (src.playMethod == PlayMethod.TRANSCODE) {
                runCatching {
                    api.hlsSegmentApi.stopEncodingProcess(deviceId = api.deviceInfo.id, playSessionId = src.playSessionId)
                }
            }
        }
    }

    /** Mediathek beenden (zurück zum Live-TV). */
    fun clearItem() {
        stop()
        currentItem = null
    }

    fun release() {
        appPrefs.unregisterOnSharedPreferenceChangeListener(offsetListener)
        stop()
        vlc.release()
        player.release()
    }

    private companion object {
        const val PROGRESS_MS = 10_000L
        const val STALL_MS = 20_000L
        const val DUCK_VOLUME = 0.3f
    }
}
