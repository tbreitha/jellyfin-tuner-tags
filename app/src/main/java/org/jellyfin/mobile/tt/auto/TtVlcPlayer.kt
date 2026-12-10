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

    /** Läuft wirklich (erstes Bild bzw. Zeit läuft weiter) – für das automatische Neuverbinden. */
    var onPlaying: () -> Unit = {}

    // Wächter: kommt nichts an (kein erstes Bild, Zeit bleibt stehen), gilt der Stream als abgerissen
    private var pausedByFocus = false
    private var lastTime = -1L
    private var lastProgressAt = 0L
    private val watchdog = object : Runnable {
        override fun run() {
            val p = player ?: return
            val now = android.os.SystemClock.elapsedRealtime()
            val time = runCatching { p.time }.getOrDefault(-1L)
            if (pausedByFocus || time != lastTime) {
                if (time != lastTime && lastTime >= 0 && firstFrame) onPlaying()
                lastTime = time
                lastProgressAt = now
            } else if (now - lastProgressAt > (if (firstFrame) STALL_MS else START_MS)) {
                Log.w(LOG_TAG, "VLC: seit ${(now - lastProgressAt) / 1000} s keine Daten")
                lastProgressAt = now
                onError(if (firstFrame) "Stream hängt" else "Keine Daten vom Sender")
                return
            }
            main.postDelayed(this, WATCH_MS)
        }
    }

    /** Ton-Versatz in ms (+ = Ton später). */
    var audioDelayMs: Int = 0
        set(value) {
            field = value
            player?.let { applyAudioDelay(it) }
        }

    private fun applyAudioDelay(p: MediaPlayer) {
        val us = audioDelayMs * 1000L
        if (p.audioDelay == us) return
        val ok = p.setAudioDelay(us)
        // Kontrolle: VLC meldet den übernommenen Wert zurück (0 = ohne laufenden Eingang nicht übernommen)
        Log.i(LOG_TAG, "VLC: Ton-Versatz ${audioDelayMs} ms -> ${if (ok) "gesetzt" else "abgelehnt"}, VLC meldet ${p.audioDelay / 1000} ms")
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
                    main.post {
                        onFirstFrame()
                        onPlaying()
                    }
                }
                MediaPlayer.Event.Playing, MediaPlayer.Event.ESAdded -> {
                    // libVLC 3 übernimmt den Ton-Versatz nur bei laufendem Eingang – vor play() gesetzt geht er verloren
                    if (e.type == MediaPlayer.Event.Playing) Log.i(LOG_TAG, "VLC: spielt")
                    applyAudioDelay(p)
                }
                MediaPlayer.Event.EncounteredError -> {
                    Log.w(LOG_TAG, "VLC: Fehler bei ${url.substringBefore('?')}")
                    main.removeCallbacks(watchdog)
                    main.post { onError("Stream lässt sich nicht öffnen") }
                }
                MediaPlayer.Event.EndReached -> {
                    Log.w(LOG_TAG, "VLC: Stream zu Ende")
                    main.removeCallbacks(watchdog)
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
        pausedByFocus = false
        lastTime = -1L
        lastProgressAt = android.os.SystemClock.elapsedRealtime()
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, WATCH_MS)
        requestFocus()
        Log.i(LOG_TAG, "VLC: Start ${url.substringBefore('?')}")
        setRunning(context, true)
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
        main.removeCallbacks(watchdog)
        setRunning(context, false)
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
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        pausedByFocus = true
                        player?.pause()
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player?.volume = DUCK_VOLUME
                    AudioManager.AUDIOFOCUS_GAIN -> player?.let {
                        it.volume = FULL_VOLUME
                        pausedByFocus = false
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

    companion object {
        private const val LOG_TAG = "TtDirect"

        /**
         * Merker „VLC spielt“ – bleibt stehen, wenn libVLC die App abreißt (Absturz im HLS-Teil bei manchen
         * Streams mit Werbeeinblendung), damit der Sender beim nächsten Start wieder anläuft.
         */
        private fun prefs(context: Context) = context.getSharedPreferences("tt_vlc", Context.MODE_PRIVATE)

        private fun setRunning(context: Context, on: Boolean) = prefs(context).edit().putBoolean("running", on).apply()

        /** VLC spielte, als die App zuletzt endete (Merker wird dabei gelöscht). */
        fun wasRunning(context: Context): Boolean {
            val p = prefs(context)
            return p.getBoolean("running", false).also { if (it) p.edit().putBoolean("running", false).apply() }
        }

        // etwas mehr Puffer als 1,5 s: überbrückt kurze Funklöcher unterwegs
        private const val CACHING_MS = 3000
        private const val WATCH_MS = 5_000L
        private const val STALL_MS = 20_000L
        private const val START_MS = 25_000L
        private const val DUCK_VOLUME = 30
        private const val FULL_VOLUME = 100
    }

}
