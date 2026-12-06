package org.jellyfin.mobile.tt.auto

import android.content.Context
import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.jellyfin.mobile.app.ApiClientController
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.util.UUID

/**
 * Tuner-Tags: Live-TV-Steuerung im Auto (Anmeldung, Senderwahl, Umschalten, Pause, Infoleiste, Fahrt).
 * Gemeinsam genutzt von der Vollbild-Variante (Navigations-App, [TtLiveScreen]) und der Variante für den
 * geteilten Bildschirm ([TtProjectionActivity]).
 * Es spielt immer nur eine Variante: startet die andere, hält diese an und setzt beim Zurückkommen fort.
 */
class TtLiveController(private val context: Context, where: String) : KoinComponent {
    private val controller: ApiClientController by inject()
    private val api: ApiClient by inject()
    val autoPlayer = TtAutoPlayer(context)
    val renderer = TtSurfaceRenderer(context, autoPlayer.player)

    private val errors = TtCrashReport.handler(api, where) { e -> renderer.setMessage("Fehler: ${e.javaClass.simpleName}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + errors)

    /** Vorlage/Knöpfe neu zeichnen (z. B. Pause-Symbol). */
    var onChanged: () -> Unit = {}

    /** Live-TV-Daten (null bis die Anmeldung geladen ist). */
    var tv: TtLiveTv? = null
        private set

    /** Gerade laufender Sender. */
    val currentChannelId: UUID? get() = autoPlayer.current?.id

    /** Senderlogos für die Listen (Bitmap je Sender). */
    val logos = HashMap<UUID, Bitmap>()

    /** Fährt das Auto gerade (dann nur Ton)? */
    var moving = false
        private set
    private var movingMessage = DRIVING

    // von der anderen Variante angehalten -> beim Zurückkommen diesen Sender fortsetzen
    private var takenOver: BaseItemDto? = null

    /** YouTube statt Live-TV (gleiche Fläche). */
    val youtube = TtYouTube()
    var youtubeActive = false
        private set

    private val prefs = context.getSharedPreferences("tt_auto", Context.MODE_PRIVATE)
    private var surfaceInfoSent = false

    init {
        renderer.scaleMode = prefs.getInt(KEY_SCALE, 0)
        // Größe der Auto-Anzeige einmal an den Server melden (Protokolle) – für die Fehlersuche ohne Auto
        renderer.onSurfaceInfo = { text ->
            Timber.i("Android Auto %s: %s", where, text)
            if (!surfaceInfoSent && text.startsWith("freier")) {
                surfaceInfoSent = true
                scope.launch { TtCrashReport.info(api, where, "$text\n${renderer.sizeText()}") }
            }
        }
        TtCrashReport.install(api)
        renderer.onTap = { toggleInfo() }
        renderer.onSwipe = { zap(it) }
        autoPlayer.onError = { code ->
            renderer.hideLoading()
            renderer.setMessage("Sender kann gerade nicht abgespielt werden\n($code)")
        }
        // Lenkradtasten / Titel vor-zurück am Autoradio schalten Sender um (bei YouTube nicht)
        autoPlayer.onSkip = { step -> if (!youtubeActive) zap(step) }
    }

    /** Knopfdruck abgesichert ausführen. */
    fun safe(where: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            renderer.setMessage("Fehler: ${e.javaClass.simpleName}")
            scope.launch { TtCrashReport.report(api, where, e) }
        }
    }

    fun start() {
        renderer.setMessage("Verbinde mit Jellyfin …")
        scope.launch { connect() }
    }

    fun release() {
        if (active === this) active = null
        renderer.setYouTube(null)
        scope.cancel()
        renderer.release()
        autoPlayer.release()
    }

    private suspend fun connect() {
        val user = runCatching { controller.loadSavedServerUser() }.getOrNull()?.user
        if (user?.accessToken == null) {
            renderer.setMessage("Bitte zuerst in der App „Jellyfin AA“ auf dem Handy anmelden.")
            return
        }
        val t = TtLiveTv(context, api, user.userId)
        tv = t
        autoPlayer.audioOffsetMs = t.audioOffsetMs
        val list = runCatching { t.channels() }.getOrElse {
            Timber.e(it, "Sender laden")
            renderer.setMessage("Keine Verbindung zum Jellyfin-Server")
            return
        }
        if (list.isEmpty()) {
            renderer.setMessage("Keine Sender in dieser Liste")
            return
        }
        play(t.channel(t.lastChannelId) ?: list.first())
        onChanged()
    }

    // ---------- Bedienung ----------

    fun play(channel: BaseItemDto) {
        val t = tv ?: return
        if (youtubeActive) {
            youtubeActive = false
            renderer.setYouTube(null)
        }
        // andere Variante (Vollbild/geteilt) anhalten -> nie zwei Streams gleichzeitig
        active?.takeIf { it !== this }?.takeOver()
        active = this
        takenOver = null
        val current = autoPlayer.current
        if (current != null && current.id != channel.id) t.previousChannelId = current.id
        t.lastChannelId = channel.id
        renderer.setMessage(if (moving) movingMessage else null)
        renderer.showLoading(channel, t.logoUrl(channel))
        renderer.showInfo(channel, t.next[channel.id], t.logoUrl(channel), t.selectedList)
        scope.launch {
            autoPlayer.play(channel, t.bitrate, TtLiveTv.nowText(channel)).onFailure {
                Timber.e(it, "Wiedergabe")
                renderer.hideLoading()
                renderer.setMessage("Sender kann nicht abgespielt werden")
            }
            onChanged()
        }
    }

    private fun takeOver() {
        if (youtubeActive) {
            youtube.pause()
            return
        }
        takenOver = autoPlayer.current
        autoPlayer.stop()
        renderer.setMessage("Läuft gerade in der anderen Ansicht von Jellyfin AA.")
    }

    /** Ansicht wieder sichtbar: war sie von der anderen Variante angehalten, Sender fortsetzen. */
    fun resume() {
        val c = takenOver ?: return
        // Ton-Versatz könnte inzwischen am Handy geändert worden sein
        tv?.let { autoPlayer.audioOffsetMs = it.audioOffsetMs }
        play(c)
    }

    fun zap(step: Int) {
        if (youtubeActive) return
        val t = tv ?: return
        scope.launch {
            runCatching { t.channels() } // Liste ggf. auffrischen (60 s Zwischenspeicher)
            t.neighbour(autoPlayer.current?.id ?: takenOver?.id, step)?.let(::play)
        }
    }

    fun previous() {
        val t = tv ?: return
        t.channel(t.previousChannelId)?.let(::play)
    }

    /** Senderliste gewechselt: neu laden, laufender Sender bleibt. */
    fun listChanged(onLoaded: () -> Unit = {}) {
        val t = tv ?: return
        scope.launch {
            val list = runCatching { t.channels(force = true) }.getOrDefault(emptyList())
            if (autoPlayer.current == null) list.firstOrNull()?.let(::play)
            onLoaded()
        }
    }

    /** Sender der gewählten Liste laden (für eigene Listen). */
    fun loadChannels(onLoaded: (List<BaseItemDto>) -> Unit) {
        val t = tv ?: return onLoaded(emptyList())
        scope.launch { onLoaded(runCatching { t.channels() }.getOrDefault(emptyList())) }
    }

    /** Senderlisten (Tuner-Tags) laden. */
    fun loadTags(onLoaded: (List<String>) -> Unit) {
        val t = tv ?: return onLoaded(emptyList())
        scope.launch { onLoaded(t.tags()) }
    }

    /** Ton-Versatz ändern (wirkt sofort). */
    fun setAudioOffset(ms: Int) {
        val t = tv ?: return
        t.audioOffsetMs = ms
        autoPlayer.audioOffsetMs = t.audioOffsetMs
    }

    /** Qualität geändert: aktuellen Sender neu starten. */
    fun replay() {
        autoPlayer.current?.let(::play)
    }

    fun togglePause() {
        if (youtubeActive) return youtube.togglePlay()
        val p = autoPlayer.player
        if (takenOver != null) return resume()
        p.playWhenReady = !p.playWhenReady
        onChanged()
    }

    val playing: Boolean get() = autoPlayer.player.playWhenReady && takenOver == null

    fun toggleInfo() {
        if (youtubeActive) return
        val t = tv ?: return
        val c = autoPlayer.current?.let { t.channel(it.id) ?: it }
        renderer.toggleInfo(c, c?.let { t.next[it.id] }, c?.let { t.logoUrl(it) }, t.selectedList)
    }

    /** Bildformat umschalten: einpassen → füllen (Zoom) → strecken. */
    fun cycleScale() {
        val mode = (renderer.scaleMode + 1) % SCALE_NAMES.size
        renderer.scaleMode = mode
        prefs.edit().putInt(KEY_SCALE, mode).apply()
        renderer.flash("${SCALE_NAMES[mode]}\n${renderer.sizeText()}")
    }

    /** Logos der Sender laden (für die Liste), danach [onLoaded]. */
    fun loadLogos(channels: List<BaseItemDto>, onLoaded: () -> Unit) {
        val t = tv ?: return
        val missing = channels.filter { it.id !in logos }
        if (missing.isEmpty()) return
        scope.launch {
            val loader = SingletonImageLoader.get(context)
            for (c in missing) {
                val url = t.logoUrl(c) ?: continue
                val image = runCatching {
                    loader.execute(ImageRequest.Builder(context).data(url).allowHardware(false).build()).image
                }.getOrNull() ?: continue
                logos[c.id] = image.toBitmap()
            }
            onLoaded()
        }
    }

    /** YouTube öffnen: Live-TV wird beendet (beim Server abgemeldet), dieselbe Fläche zeigt YouTube. */
    fun openYouTube() {
        if (youtubeActive) return
        active?.takeIf { it !== this }?.takeOver()
        active = this
        takenOver = null
        autoPlayer.stop()
        youtubeActive = true
        renderer.hideLoading()
        renderer.setMessage(if (moving) movingMessage else null)
        renderer.setYouTube(youtube)
        onChanged()
    }

    /** Zurück zum Live-TV (zuletzt gesehener Sender). */
    fun closeYouTube() {
        if (!youtubeActive) return
        youtubeActive = false
        renderer.setYouTube(null)
        val t = tv
        val c = t?.channel(t.lastChannelId)
        if (c != null) play(c) else renderer.setMessage(null)
        onChanged()
    }

    /** Fahrt erkannt/beendet: während der Fahrt nur Ton. */
    fun setMoving(nowMoving: Boolean, message: String = DRIVING) {
        if (nowMoving == moving && (!nowMoving || message == movingMessage)) return
        moving = nowMoving
        movingMessage = message
        renderer.setVideoHidden(nowMoving)
        renderer.setMessage(if (nowMoving) message else null)
        onChanged()
    }

    companion object {
        private const val KEY_SCALE = "scale"
        private val SCALE_NAMES = listOf("Bild einpassen", "Bild füllen (Ränder abgeschnitten)", "Bild strecken")
        const val DRIVING = "Während der Fahrt nur Ton – das Bild kommt im Stand zurück."

        // Variante, die gerade spielt
        private var active: TtLiveController? = null
    }
}
