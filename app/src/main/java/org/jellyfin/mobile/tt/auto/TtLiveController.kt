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
class TtLiveController(private val context: Context, private val where: String) : KoinComponent {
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

    /** Mediathek (Filme, Serien, Musik); null bis die Anmeldung geladen ist. */
    var library: TtLibrary? = null
        private set

    /** Mediathek-Wiedergabe: Warteschlange und Position darin. */
    private var queue: List<BaseItemDto> = emptyList()
    private var queueIndex = 0
    val mediaItem: BaseItemDto? get() = autoPlayer.currentItem
    val mediaActive: Boolean get() = autoPlayer.currentItem != null && !youtubeActive
    val mediaIsAudio: Boolean get() = autoPlayer.currentItem?.let(TtLibrary::isAudio) == true

    // von der anderen Variante angehaltenes Mediathek-Element (mit Position)
    private var takenOverMedia: Pair<BaseItemDto, Long>? = null

    /** Listen über dem Bild (Senderliste, Mediathek) – gleiche Ansicht in beiden Einstiegen. */
    val browser = TtBrowser(this)

    /** Bilder für die Mediathek-Listen (Cover/Poster je Element). */
    val images = HashMap<UUID, Bitmap>()

    /** YouTube statt Live-TV (gleiche Fläche). */
    val youtube = TtYouTube()
    var youtubeActive = false
        private set

    private val prefs = context.getSharedPreferences("tt_auto", Context.MODE_PRIVATE)
    private var surfaceInfoSent = false

    /**
     * Fahrt-Sperre (Bild während der Fahrt aus, nur Ton). Gespeichert, gilt für beide Einstiege.
     * Standard aus: die App ist für Beifahrer und Kinder hinten gedacht. Liegt bei den App-Einstellungen
     * (auch am Handy unter Einstellungen → Android Auto umschaltbar).
     */
    val driveLock: Boolean get() = appPrefs.getBoolean(PREF_DRIVE_LOCK, false)
    private val appPrefs = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
    private var lastDriveLock = driveLock

    /** Fahrt-Sperre umgeschaltet: Fahrterkennung (GPS/Geschwindigkeit) starten bzw. beenden. */
    var onDriveLockChanged: (Boolean) -> Unit = {}

    // letzter Stand der Fahrterkennung (wirkt nur bei eingeschalteter Sperre)
    private var sensorMoving = false
    private var sensorMessage = DRIVING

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
        renderer.browser = browser
        browser.onChanged = { onChanged() }
        TtCrashReport.install(api)
        renderer.onTap = { toggleInfo() }
        renderer.onSwipe = { zap(it) }
        autoPlayer.onError = { code ->
            renderer.hideLoading()
            renderer.setMessage("Sender kann gerade nicht abgespielt werden\n($code)")
        }
        // Lenkradtasten / Titel vor-zurück am Autoradio schalten Sender um (bei YouTube nicht)
        autoPlayer.onSkip = { step -> if (!youtubeActive) zap(step) }
        // M3U-Sender laufen über VLC: Bildfläche, Ladeanzeige, Bildformat, Fehler
        autoPlayer.onVlcActive = { on -> renderer.setExternalVideo(if (on) { t -> autoPlayer.vlc.setView(t) } else null) }
        autoPlayer.vlc.onFirstFrame = { renderer.hideLoading() }
        autoPlayer.vlc.onAspect = { renderer.setVideoAspect(it) }
        autoPlayer.vlc.onError = { text ->
            renderer.hideLoading()
            renderer.setMessage("Sender kann gerade nicht abgespielt werden\n($text)")
        }
        // Mediathek: nach dem Ende automatisch das Nächste aus der Warteschlange
        autoPlayer.onEnded = { if (!skipMedia(1)) mediaFinished() }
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

    // Jellyfin-Sender geladen (Server erreichbar)
    private var connected = false

    fun start() {
        renderer.setMessage("Verbinde mit Jellyfin …")
        scope.launch { connect() }
        // Server antwortet nicht schnell: Übersicht schon zeigen (eigene M3U-Listen gehen ohne Server),
        // die Jellyfin-Inhalte kommen dazu, sobald er doch antwortet
        scope.launch {
            kotlinx.coroutines.delay(SERVER_WAIT_MS)
            if (!connected && !stopped && autoPlayer.direct == null && !browser.isOpen) {
                renderer.setMessage("Jellyfin-Server antwortet noch nicht – eigene M3U-Listen gehen trotzdem.")
                browser.showHome()
                onChanged()
            }
        }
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
            offline("Nicht bei Jellyfin angemeldet – eigene M3U-Listen gehen trotzdem.")
            return
        }
        startWithUser(user.userId)
    }

    /** Mit angemeldetem Benutzer starten (auch für die Debug-Vorschau, die sich selbst anmeldet). */
    suspend fun startWithUser(userId: UUID) {
        val t = TtLiveTv(context, api, userId)
        tv = t
        library = TtLibrary(api, userId)
        autoPlayer.audioOffsetMs = t.audioOffsetMs
        val list = runCatching { t.channels() }.getOrElse {
            Timber.e(it, "Sender laden")
            offline("Keine Verbindung zum Jellyfin-Server – eigene M3U-Listen gehen trotzdem.")
            return
        }
        connected = true
        if (list.isEmpty()) {
            renderer.setMessage("Keine Sender in dieser Liste")
            return
        }
        // inzwischen schon etwas anderes gewählt (z. B. M3U-Sender oder Übersicht offen): nicht dazwischenfunken
        if (autoPlayer.direct != null || stopped || browser.isOpen) {
            browser.refreshHome()
            onChanged()
            return
        }
        play(t.channel(t.lastChannelId) ?: list.first())
        onChanged()
    }

    /** Ohne Jellyfin-Server: Hinweis und Übersicht (dort sind die eigenen M3U-Listen). */
    private fun offline(text: String) {
        renderer.setMessage(text)
        stopped = true
        browser.showHome()
        onChanged()
    }

    // ---------- eigene M3U-Listen (direkt, ohne Jellyfin-Server) ----------

    /** Sender der zuletzt geöffneten M3U-Liste (für Kanal +/−). */
    private var m3uChannels: List<TtM3uChannel> = emptyList()
    private var m3uName = ""
    private var takenOverDirect: TtM3uChannel? = null

    /** Senderlogos der M3U-Listen (Adresse des Senders -> Bild). */
    val m3uLogos = HashMap<String, Bitmap>()

    /** Logos (tvg-logo) laden, danach [onLoaded]; nur die ersten paar Hundert, große Listen nicht komplett. */
    fun loadM3uLogos(channels: List<TtM3uChannel>, onLoaded: () -> Unit) {
        val missing = channels.filter { it.logo != null && it.url !in m3uLogos }.take(MAX_M3U_LOGOS)
        if (missing.isEmpty()) return
        scope.launch {
            val loader = SingletonImageLoader.get(context)
            for (c in missing) {
                val image = runCatching {
                    loader.execute(ImageRequest.Builder(context).data(c.logo).allowHardware(false).build()).image
                }.getOrNull() ?: continue
                m3uLogos[c.url] = image.toBitmap()
            }
            onLoaded()
        }
    }

    private val tiles = HashMap<Int, Bitmap>()

    /** Farbige Kachel mit weißem Symbol für die Übersicht (Verlauf von [from] nach [to], einmal gezeichnet). */
    fun tile(@androidx.annotation.DrawableRes icon: Int, from: Int, to: Int): Bitmap = tiles.getOrPut(icon) {
        val size = TILE_PX
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), from, to, android.graphics.Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size * 0.22f, size * 0.22f, paint)
        androidx.core.content.ContextCompat.getDrawable(context, icon)?.mutate()?.let { d ->
            d.setTint(android.graphics.Color.WHITE)
            val inset = (size * 0.2f).toInt()
            d.setBounds(inset, inset, size - inset, size - inset)
            d.draw(canvas)
        }
        bitmap
    }

    /** Gespeicherte M3U-Listen (am Handy angelegt). */
    fun m3uLists(): List<TtM3uList> = TtM3u.lists(context)

    /** M3U-Liste aus dem Netz laden; null = Fehler. */
    fun loadM3u(list: TtM3uList, onLoaded: (List<TtM3uChannel>?) -> Unit) {
        scope.launch {
            val content = runCatching { TtM3u.load(list) }.onFailure { Timber.w(it, "M3U %s", list.name) }.getOrNull()
            onLoaded(content?.channels)
            // EPG im Hintergrund (Adresse aus dem Listenkopf); danach Listen und Infoleiste auffrischen
            if (content != null && content.epgUrls.isNotEmpty()) {
                val epg = runCatching { TtEpg.load(context, content.epgUrls, content.channels) }.getOrDefault(emptyMap())
                if (epg.isNotEmpty()) {
                    m3uEpg.putAll(epg)
                    onEpgLoaded()
                }
            }
        }
    }

    /** EPG der M3U-Sender (Adresse des Senders -> Sendungen). */
    private val m3uEpg = HashMap<String, List<TtProgramme>>()

    /** Laufende und nächste Sendung eines M3U-Senders (null, wenn es keinen EPG gibt). */
    fun m3uNowNext(channel: TtM3uChannel): Pair<TtProgramme?, TtProgramme?> = TtEpg.nowAndNext(m3uEpg[channel.url])

    /** EPG neu da: Listen über dem Bild und – falls ein M3U-Sender läuft – die Infoleiste auffrischen. */
    var onEpgLoaded: () -> Unit = {
        browser.refreshCurrent()
        autoPlayer.direct?.let { d ->
            val (now, next) = m3uNowNext(d)
            renderer.showInfo(d.asItem(now), next?.asItem(), d.logo, m3uName)
        }
    }

    /** M3U-Sender direkt abspielen; [channels] = seine Liste (Kanal +/− schaltet darin). */
    fun playDirect(channel: TtM3uChannel, channels: List<TtM3uChannel>, listName: String) {
        stopped = false
        if (youtubeActive) {
            youtubeActive = false
            renderer.setYouTube(null)
        }
        takenOverMedia = null
        takenOver = null
        takenOverDirect = null
        renderer.setMedia(null, null)
        active?.takeIf { it !== this }?.takeOver()
        active = this
        m3uChannels = channels
        m3uName = listName
        renderer.setVideoHidden(moving)
        renderer.setMessage(if (moving) movingMessage else null)
        val (now, next) = m3uNowNext(channel)
        renderer.showLoading(channel.asItem(now), channel.logo)
        renderer.showInfo(channel.asItem(now), next?.asItem(), channel.logo, listName)
        autoPlayer.playDirect(channel)
        onChanged()
    }

    // ---------- Bedienung ----------

    fun play(channel: BaseItemDto) {
        val t = tv ?: return
        stopped = false
        if (youtubeActive) {
            youtubeActive = false
            renderer.setYouTube(null)
        }
        if (autoPlayer.currentItem != null) autoPlayer.clearItem()
        takenOverMedia = null
        renderer.setMedia(null, null)
        // andere Variante (Vollbild/geteilt) anhalten -> nie zwei Streams gleichzeitig
        active?.takeIf { it !== this }?.takeOver()
        active = this
        takenOver = null
        val current = autoPlayer.current
        if (current != null && current.id != channel.id) t.previousChannelId = current.id
        t.lastChannelId = channel.id
        renderer.setVideoHidden(moving)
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
        autoPlayer.direct?.let { d ->
            takenOverDirect = d
            autoPlayer.stop()
            renderer.setMessage("Läuft gerade in der anderen Ansicht von Jellyfin AA.")
            return
        }
        autoPlayer.currentItem?.let { item ->
            takenOverMedia = item to autoPlayer.positionMs * 10_000
            autoPlayer.stop()
            renderer.setMessage("Läuft gerade in der anderen Ansicht von Jellyfin AA.")
            return
        }
        takenOver = autoPlayer.current
        autoPlayer.stop()
        renderer.setMessage("Läuft gerade in der anderen Ansicht von Jellyfin AA.")
    }

    /** Ansicht wieder sichtbar: war sie von der anderen Variante angehalten, Sender fortsetzen. */
    fun resume() {
        syncDriveLock()
        takenOverMedia?.let { (item, ticks) ->
            takenOverMedia = null
            playMedia(item, queue.ifEmpty { listOf(item) }, ticks)
            return
        }
        takenOverDirect?.let { d ->
            playDirect(d, m3uChannels, m3uName)
            return
        }
        val c = takenOver ?: return
        // Ton-Versatz könnte inzwischen am Handy geändert worden sein
        tv?.let { autoPlayer.audioOffsetMs = it.audioOffsetMs }
        play(c)
    }

    fun zap(step: Int) {
        if (youtubeActive) return
        autoPlayer.direct?.let { d ->
            val i = m3uChannels.indexOfFirst { it.url == d.url }
            if (i >= 0 && m3uChannels.size > 1) playDirect(m3uChannels[(i + step).mod(m3uChannels.size)], m3uChannels, m3uName)
            return
        }
        if (mediaActive) {
            // Musik/Folgen: nächster/vorheriger Titel; einzelner Film: 30 s vor bzw. 10 s zurück
            if (!skipMedia(step)) seek(if (step > 0) FORWARD_MS else -BACK_MS)
            return
        }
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
        autoPlayer.vlc.audioDelayMs = t.audioOffsetMs
    }

    /** Qualität geändert: aktuellen Sender neu starten. */
    fun replay() {
        autoPlayer.current?.let(::play)
    }

    fun togglePause() {
        if (youtubeActive) return youtube.togglePlay()
        val p = autoPlayer.player
        if (takenOver != null || takenOverMedia != null) return resume()
        p.playWhenReady = !p.playWhenReady
        onChanged()
    }

    val playing: Boolean get() = autoPlayer.player.playWhenReady && takenOver == null && takenOverMedia == null

    /** Mit dem Stopp-Knopf beendet: nichts läuft, Tippen ins Bild zeigt die Übersicht. */
    var stopped = false
        private set

    /** Stopp-Knopf: Stream und Ton beenden (beim Server abmelden) und die Übersicht zeigen. */
    fun stopToHome() {
        if (youtubeActive) {
            youtube.pause()
            youtubeActive = false
            renderer.setYouTube(null)
        }
        takenOver = null
        takenOverMedia = null
        takenOverDirect = null
        autoPlayer.clearItem()
        renderer.setMedia(null, null)
        autoPlayer.stop()
        renderer.hideLoading()
        renderer.toggleInfo(null, null, null)
        renderer.setMessage("Gestoppt – tippen für die Übersicht")
        stopped = true
        browser.showHome()
        onChanged()
    }

    fun toggleInfo() {
        if (stopped) return browser.showHome()
        if (youtubeActive) return
        autoPlayer.direct?.let { d ->
            val (now, next) = m3uNowNext(d)
            return renderer.toggleInfo(d.asItem(now), next?.asItem(), d.logo, m3uName)
        }
        if (mediaActive) return renderer.toggleMediaInfo()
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

    // ---------- Mediathek ----------

    /** Einträge einer Mediathek-Stelle laden. */
    fun loadEntries(node: TtNode, onLoaded: (List<TtEntry>?) -> Unit) {
        val lib = library ?: return onLoaded(emptyList())
        scope.launch {
            onLoaded(runCatching { lib.entries(node) }.onFailure { Timber.e(it, "Mediathek %s", node.title) }.getOrNull())
        }
    }

    /** Cover/Poster der Einträge laden (für die Listen), danach [onLoaded]. */
    fun loadImages(entries: List<TtEntry>, onLoaded: () -> Unit) {
        val missing = entries.filter { it.imageId != null && it.imageUrl != null && it.imageId !in images }
        if (missing.isEmpty()) return
        scope.launch {
            val loader = SingletonImageLoader.get(context)
            for (e in missing) {
                val image = runCatching {
                    loader.execute(ImageRequest.Builder(context).data(e.imageUrl).allowHardware(false).build()).image
                }.getOrNull() ?: continue
                images[e.imageId!!] = image.toBitmap()
            }
            onLoaded()
        }
    }

    /** Eintrag gewählt: abspielen (true) – Ordner öffnet die Oberfläche selbst. */
    fun playEntry(entry: TtEntry): Boolean {
        val item = entry.play ?: return false
        playMedia(item, entry.queue.ifEmpty { listOf(item) }, entry.startTicks ?: 0)
        return true
    }

    /** Film/Folge/Titel abspielen; [queue] = was danach kommt (beginnt mit [item]). */
    fun playMedia(item: BaseItemDto, list: List<BaseItemDto>, startTicks: Long = 0) {
        val t = tv ?: return
        stopped = false
        if (youtubeActive) {
            youtubeActive = false
            renderer.setYouTube(null)
        }
        active?.takeIf { it !== this }?.takeOver()
        active = this
        takenOver = null
        takenOverMedia = null
        queue = list
        queueIndex = list.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        renderer.setMessage(if (moving && !TtLibrary.isAudio(item)) movingMessage else null)
        renderer.setVideoHidden(moving && !TtLibrary.isAudio(item))
        renderer.setMedia(item, library?.image(item, COVER_HEIGHT), queueText())
        scope.launch {
            // Folge allein (Weiterschauen/Als Nächstes): restliche Staffel anhängen
            if (item.type == org.jellyfin.sdk.model.api.BaseItemKind.EPISODE && queue.size == 1) {
                library?.seasonQueue(item)?.let { q -> queue = q; queueIndex = 0 }
            }
            autoPlayer.playItem(item, t.bitrate, startTicks).onFailure {
                Timber.e(it, "Mediathek-Wiedergabe")
                renderer.hideLoading()
                renderer.setMessage("Kann nicht abgespielt werden")
            }
            onChanged()
        }
        onChanged()
    }

    private fun queueText(): String? {
        if (queue.size < 2) return null
        val next = queue.getOrNull(queueIndex + 1)
        return "${queueIndex + 1} von ${queue.size}" + (next?.let { " · Danach: ${TtLibrary.title(it)}" } ?: "")
    }

    /** Nächstes/voriges Element der Warteschlange; false = gibt es nicht. */
    fun skipMedia(step: Int): Boolean {
        if (!mediaActive) return false
        // Zurück bei Musik: nach 5 s erst an den Anfang des Titels
        if (step < 0 && mediaIsAudio && autoPlayer.positionMs > RESTART_MS) {
            autoPlayer.player.seekTo(0)
            return true
        }
        val next = queue.getOrNull(queueIndex + step) ?: return false
        playMedia(next, queue, if (TtLibrary.isAudio(next)) 0 else next.userData?.playbackPositionTicks?.takeIf { next.userData?.played != true } ?: 0)
        return true
    }

    /** Spulen in der Mediathek-Wiedergabe. */
    fun seek(deltaMs: Long) {
        if (!mediaActive) return
        autoPlayer.seekBy(deltaMs)
        renderer.showMediaInfo()
    }

    /** Warteschlange zu Ende: Hinweis, Bild bleibt stehen. */
    private fun mediaFinished() {
        renderer.setMessage("Zu Ende – Mediathek oder TV wählen")
        onChanged()
    }

    /** Mediathek beenden, zurück zum zuletzt gesehenen Sender. */
    fun backToTv() {
        val t = tv ?: return
        if (youtubeActive) return closeYouTube()
        autoPlayer.clearItem()
        renderer.setMedia(null, null)
        val c = t.channel(t.lastChannelId)
        if (c != null) play(c) else zap(0)
        onChanged()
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
        stopped = false
        active?.takeIf { it !== this }?.takeOver()
        active = this
        takenOver = null
        takenOverMedia = null
        autoPlayer.clearItem()
        renderer.setMedia(null, null)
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

    /** Hinweis zur Fehlersuche ans Server-Protokoll schicken. */
    fun reportInfo(text: String) {
        scope.launch { TtCrashReport.info(api, where, text) }
    }

    /** Fahrt-Sperre ein-/ausschalten; beim Ausschalten deutlicher Hinweis auf die Rechtslage. */
    fun toggleDriveLock() {
        appPrefs.edit().putBoolean(PREF_DRIVE_LOCK, !driveLock).apply()
        syncDriveLock()
    }

    /** Fahrt-Sperre wurde geändert (hier oder am Handy): übernehmen und Hinweis zeigen. */
    fun syncDriveLock() {
        val on = driveLock
        if (on == lastDriveLock) return
        lastDriveLock = on
        if (!on) sensorMoving = false
        applyMoving()
        renderer.flash(if (on) LOCK_ON else LOCK_OFF, LOCK_MESSAGE_MS)
        Timber.i("Fahrt-Sperre %s (%s)", if (on) "an" else "aus", where)
        onDriveLockChanged(on)
        onChanged()
    }

    /** Fahrt erkannt/beendet: während der Fahrt nur Ton (nur bei eingeschalteter Fahrt-Sperre). */
    fun setMoving(nowMoving: Boolean, message: String = DRIVING) {
        sensorMoving = nowMoving
        sensorMessage = message
        applyMoving()
    }

    private fun applyMoving() {
        val nowMoving = driveLock && sensorMoving
        val message = sensorMessage
        if (nowMoving == moving && (!nowMoving || message == movingMessage)) return
        moving = nowMoving
        movingMessage = message
        // Musik: Cover darf bleiben, nur Bewegtbild wird verdeckt
        val audio = youtubeActive.not() && mediaIsAudio
        renderer.setVideoHidden(nowMoving && !audio)
        renderer.setMessage(if (nowMoving && !audio) message else null)
        onChanged()
    }

    companion object {
        private const val KEY_SCALE = "scale"
        private const val MAX_M3U_LOGOS = 300
        private const val TILE_PX = 192
        private const val SERVER_WAIT_MS = 5_000L
        const val FORWARD_MS = 30_000L
        const val BACK_MS = 10_000L
        private const val RESTART_MS = 5_000L
        private const val COVER_HEIGHT = 600
        private val SCALE_NAMES = listOf("Bild einpassen", "Bild füllen (Ränder abgeschnitten)", "Bild strecken")
        const val PREF_DRIVE_LOCK = "pref_tt_drive_lock"
        private const val LOCK_MESSAGE_MS = 6_000L // Hinweis ca. 6 s, dann wieder aus
        private const val LOCK_ON = "Fahrt-Sperre AN\nWährend der Fahrt nur Ton."
        const val LOCK_OFF = "Fahrt-Sperre AUS – Bild auch während der Fahrt.\n" +
            "Nur für Beifahrer und Mitfahrer hinten!\n" +
            "In Deutschland darf der Fahrer während der Fahrt kein Video sehen (§ 23 Abs. 1a StVO)."
        const val DRIVING = "Während der Fahrt nur Ton – das Bild kommt im Stand zurück."

        // Variante, die gerade spielt
        private var active: TtLiveController? = null
    }
}
