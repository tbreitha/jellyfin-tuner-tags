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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.mobile.player.deviceprofile.DeviceProfileBuilder
import org.jellyfin.mobile.player.source.RemoteJellyfinMediaSource
import org.jellyfin.mobile.utils.applyDefaultAudioAttributes
import org.jellyfin.sdk.api.client.ApiClient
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
     * Ton-Versatz in ms (-1000..+1000): + = Ton später, − = Ton früher (Bild wartet).
     * Gegen Verzögerung durch Autoradio/Funkadapter: negativen Wert wählen. Wirkt sofort.
     */
    @Volatile
    var audioOffsetMs: Int = 0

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
        applyDefaultAudioAttributes(C.AUDIO_CONTENT_TYPE_MOVIE)
        playWhenReady = true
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
    }

    private val session: MediaSession? = runCatching {
        MediaSession.Builder(context, sessionPlayer).setId("jellyfin-aa-live-tv-${System.identityHashCode(this)}").build()
    }.onFailure { Timber.w(it, "Mediensitzung") }.getOrNull()

    private var source: RemoteJellyfinMediaSource? = null

    /** Gerade gespielter Sender. */
    var current: BaseItemDto? = null
        private set

    /** Fehlermeldung bei Wiedergabefehler (Text für die Anzeige). */
    var onError: (String) -> Unit = {}

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Timber.e(error, "Auto-Wiedergabe")
                onError(error.errorCodeName)
            }
        })
    }

    /** Sender abspielen; vorheriger Stream wird beim Server beendet. */
    suspend fun play(channel: BaseItemDto, maxBitrate: Int, programme: String? = null): Result<Unit> {
        stop()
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
        player.setMediaSource(mediaSourceFactory.createMediaSource(item))
        player.prepare()
        player.play()
        reportStart(src)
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

    private fun reportStart(src: RemoteJellyfinMediaSource) {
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
                            canSeek = false,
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
        val src = source ?: return
        source = null
        player.stop()
        player.clearMediaItems()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                api.playStateApi.reportPlaybackStopped(
                    PlaybackStopInfo(
                        itemId = src.itemId,
                        mediaSourceId = src.id,
                        playSessionId = src.playSessionId,
                        liveStreamId = src.liveStreamId,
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

    fun release() {
        stop()
        session?.release()
        player.release()
    }
}
