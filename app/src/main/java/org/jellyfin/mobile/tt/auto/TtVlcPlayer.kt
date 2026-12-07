package org.jellyfin.mobile.tt.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import android.view.View
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IVLCVout

/**
 * Tuner-Tags: VLC für Sender aus eigenen M3U-Listen (direkt, ohne Jellyfin-Server).
 * VLC dekodiert in Software mit FFmpeg (wie Fermata Auto mit „Software-Decoding“) und spielt damit auch IPTV-Streams,
 * an denen Androids Decoder scheitern (z. B. H.264 ohne IDR-Bilder). Bild in dieselbe TextureView wie ExoPlayer.
 */
class TtVlcPlayer(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var libVlc: LibVLC? = null
    private var player: MediaPlayer? = null
    private var view: TextureView? = null
    private var focus: AudioFocusRequest? = null
    private val audio = context.getSystemService(AudioManager::class.java)
    private var firstFrame = false

    /** Erstes Bild da. */
    var onFirstFrame: () -> Unit = {}

    /** Bildformat bekannt: Seitenverhältnis (Breite/Höhe, inkl. Pixel-Seitenverhältnis). */
    var onAspect: (Float) -> Unit = {}

    /** Wiedergabe gescheitert (Text für die Anzeige). */
    var onError: (String) -> Unit = {}

    /** Ton-Versatz in ms (+ = Ton später). */
    var audioDelayMs: Int = 0
        set(value) {
            field = value
            player?.audioDelay = value * 1000L
        }

    val isPlaying: Boolean get() = player?.isPlaying == true

    private val layoutListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> applyWindowSize(v) }

    private fun vlc(): LibVLC = libVlc ?: LibVLC(
        context,
        arrayListOf(
            "--http-reconnect",
            "--http-user-agent=${TtM3u.USER_AGENT}",
            "--network-caching=$CACHING_MS",
            "--live-caching=$CACHING_MS",
            "--audio-time-stretch",
        ),
    ).also { libVlc = it }

    /** [url] abspielen; das Bild geht in die zuletzt mit [setView] gesetzte Fläche. */
    fun play(url: String) {
        stop()
        val p = MediaPlayer(vlc())
        player = p
        firstFrame = false
        p.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Vout -> if (e.voutCount > 0 && !firstFrame) {
                    firstFrame = true
                    Log.i(LOG_TAG, "VLC: erstes Bild")
                    main.post { onFirstFrame() }
                }
                MediaPlayer.Event.Playing -> Log.i(LOG_TAG, "VLC: spielt")
                MediaPlayer.Event.EncounteredError -> {
                    Log.w(LOG_TAG, "VLC: Fehler bei ${url.substringBefore('?')}")
                    main.post { onError("Stream lässt sich nicht öffnen") }
                }
                MediaPlayer.Event.EndReached -> {
                    Log.w(LOG_TAG, "VLC: Stream zu Ende")
                    main.post { onError("Stream beendet") }
                }
            }
        }
        attachVout(p)
        val media = Media(vlc(), Uri.parse(url)).apply {
            // Software-Decoding (FFmpeg) wie Fermata „Software-Decoding“
            setHWDecoderEnabled(false, false)
            addOption(":network-caching=$CACHING_MS")
            addOption(":http-user-agent=${TtM3u.USER_AGENT}")
        }
        p.media = media
        media.release()
        p.audioDelay = audioDelayMs * 1000L
        requestFocus()
        Log.i(LOG_TAG, "VLC: Start ${url.substringBefore('?')}")
        p.play()
    }

    /** Bildfläche setzen oder lösen (null), z. B. wenn die Anzeige neu aufgebaut wird. */
    fun setView(textureView: TextureView?) {
        if (view === textureView) return
        view?.removeOnLayoutChangeListener(layoutListener)
        player?.vlcVout?.let { if (it.areViewsAttached()) it.detachViews() }
        view = textureView
        textureView?.addOnLayoutChangeListener(layoutListener)
        player?.let(::attachVout)
    }

    private fun attachVout(p: MediaPlayer) {
        val v = view ?: return
        val vout = p.vlcVout
        if (vout.areViewsAttached()) vout.detachViews()
        vout.setVideoView(v)
        vout.attachViews { _: IVLCVout, width: Int, height: Int, visibleWidth: Int, visibleHeight: Int, sarNum: Int, sarDen: Int ->
            val w = if (visibleWidth > 0) visibleWidth else width
            val h = if (visibleHeight > 0) visibleHeight else height
            if (w > 0 && h > 0) {
                val sar = if (sarNum > 0 && sarDen > 0) sarNum.toFloat() / sarDen else 1f
                onAspect(w * sar / h)
            }
        }
        applyWindowSize(v)
    }

    private fun applyWindowSize(v: View) {
        if (v.width > 0 && v.height > 0) player?.vlcVout?.setWindowSize(v.width, v.height)
    }

    fun stop() {
        val p = player ?: return
        player = null
        runCatching {
            p.setEventListener(null)
            p.stop()
            if (p.vlcVout.areViewsAttached()) p.vlcVout.detachViews()
            p.release()
        }.onFailure { Log.w(LOG_TAG, "VLC beenden", it) }
        abandonFocus()
    }

    fun release() {
        stop()
        view?.removeOnLayoutChangeListener(layoutListener)
        view = null
        libVlc?.release()
        libVlc = null
    }

    private fun requestFocus() {
        if (focus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
            )
            .setOnAudioFocusChangeListener { change ->
                // anderer Ton (z. B. Navigation) kurz: leiser bzw. Pause; dauerhaft weg: Pause
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> player?.pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player?.volume = DUCK_VOLUME
                    AudioManager.AUDIOFOCUS_GAIN -> player?.let {
                        it.volume = FULL_VOLUME
                        if (!it.isPlaying) it.play()
                    }
                }
            }
            .build()
        focus = request
        audio?.requestAudioFocus(request)
    }

    private fun abandonFocus() {
        focus?.let { audio?.abandonAudioFocusRequest(it) }
        focus = null
    }

    private companion object {
        const val LOG_TAG = "TtDirect"
        const val CACHING_MS = 1500
        const val DUCK_VOLUME = 30
        const val FULL_VOLUME = 100
    }
}
