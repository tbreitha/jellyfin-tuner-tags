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
import kotlinx.coroutines.async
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
    val images: MutableMap<UUID, Bitmap> = object : LinkedHashMap<UUID, Bitmap>(64, 0.75f, true) {
        // lange Listen (alle Filme): nur die zuletzt gesehenen Bilder behalten
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<UUID, Bitmap>?) = size > MAX_IMAGES
    }

    /** YouTube statt Live-TV (gleiche Fläche). */
    val youtube = TtYouTube()

    /** Für Einstellungen der Übersicht (Kachelreihenfolge). */
    val appContext: Context get() = context
    var youtubeActive = false
        private set(value) {
            if (field == value) return
            field = value
            // Webseite (YouTube/Prime Video) braucht unter Android 16+ einen Vordergrunddienst für den Audiofokus
            if (value) TtWebAudioService.start(context, if (youtube.prime) "Prime Video" else "YouTube")
            else TtWebAudioService.stop(context)
        }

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
        TtRtl.init(context)
        TtJoynApi.init(context)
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
        autoPlayer.onError = { code -> playbackFailed(code) }
        autoPlayer.onPlaying = { playingNow() }
        autoPlayer.onVoice = { query -> playByVoice(query) }
        // Lenkradtasten / Titel vor-zurück am Autoradio schalten Sender um (bei YouTube nicht)
        autoPlayer.onSkip = { step -> if (!youtubeActive) zap(step) }
        // M3U-Sender laufen über VLC: Bildfläche, Ladeanzeige, Bildformat, Fehler
        autoPlayer.onVlcActive = { on -> renderer.setExternalVideo(if (on) { t -> autoPlayer.vlc.setView(t) } else null) }
        autoPlayer.vlc.onFirstFrame = { renderer.hideLoading() }
        autoPlayer.vlc.onAspect = { renderer.setVideoAspect(it) }
        autoPlayer.vlc.onError = { text -> playbackFailed(text) }
        autoPlayer.vlc.onPlaying = { playingNow() }
        alive.add(this)
        registerNetwork()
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

    // Sender konnten nicht geladen werden (Server nicht erreichbar)
    private var serverFailed = false

    /**
     * Jellyfin nutzbar? Mit gespeicherter Anmeldung gleich ja (Kacheln stehen sofort vollständig da), bis das
     * Laden der Sender scheitert. Sonst nur, was ohne Server geht (TV-Listen, YouTube).
     */
    val serverOnline: Boolean get() = tv != null && !serverFailed

    fun start() {
        // Start immer mit der Übersicht (nichts spielt von selbst); Live TV und Mediathek kommen dazu,
        // sobald der Jellyfin-Server antwortet – TV-Listen und YouTube gehen sofort
        // Übersicht erst nach dem (schnellen) Blick auf die gespeicherte Anmeldung, damit gleich alle Kacheln da sind
        stopped = true
        renderer.setMessage(null)
        scope.launch { connect() }
        resumeAfterVlcCrash()
    }

    /**
     * libVLC ist mitten im Sender abgestürzt (bekannter Fehler im HLS-Teil von VLC 3, reißt die ganze App ab):
     * beim Neustart innerhalb weniger Minuten denselben Sender gleich wieder starten statt der Übersicht.
     */
    private fun resumeAfterVlcCrash() {
        if (!TtVlcPlayer.wasRunning(context)) return
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return
        val exit = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() }.getOrNull() ?: return
        if (exit.reason != android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) return
        if (System.currentTimeMillis() - exit.timestamp > RESUME_AFTER_CRASH_MS) return
        val recent = TtFavorites.recent(context)
        val fav = recent.firstOrNull()?.takeIf { it.isM3u } ?: return
        Timber.w("VLC-Absturz (%s) – %s läuft wieder an", exit.description, fav.name)
        scope.launch { TtCrashReport.info(api, where, "VLC-Absturz: ${exit.description}\nSender: ${fav.name} (${fav.list})") }
        playFav(fav, recent.filter { it.isM3u }, fav.list ?: "Zuletzt gesehen")
    }

    fun release() {
        if (active === this) active = null
        alive.remove(this)
        unregisterNetwork()
        youtubeActive = false
        renderer.setYouTube(null)
        scope.cancel()
        renderer.release()
        autoPlayer.release()
    }

    private var connecting = false
    private var serverRetryJob: kotlinx.coroutines.Job? = null

    private suspend fun connect() {
        if (connecting) return
        connecting = true
        try {
            val user = runCatching { controller.loadSavedServerUser() }.getOrNull()?.user
            if (user?.accessToken == null) {
                connected = false
                serverFailed = true
                offline("Nicht bei Jellyfin angemeldet – TV-Listen und YouTube gehen trotzdem.")
                scheduleServerRetry()
                return
            }
            startWithUser(user.userId)
        } finally {
            connecting = false
        }
    }

    /**
     * Ist Jellyfin nutzbar – Server antwortet **und** die Anmeldung gilt (höchstens [QUICK_CHECK_MS] warten)?
     * Angemeldete Abfrage (/Users/Me): scheitert bei nicht erreichbarem Server und bei Abmeldung in der App.
     */
    private suspend fun serverReachable(): Boolean = kotlinx.coroutines.withTimeoutOrNull(QUICK_CHECK_MS) {
        runCatching {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                api.request(org.jellyfin.sdk.api.client.HttpMethod.GET, "/Users/Me", emptyMap(), emptyMap(), null)
            }
        }.isSuccess
    } ?: false

    /** In der Handy-App noch angemeldet? */
    private suspend fun loggedIn(): Boolean =
        runCatching { controller.loadSavedServerUser() }.getOrNull()?.user?.accessToken != null

    /**
     * Ansicht wieder offen bzw. Netz gewechselt: fehlt Jellyfin, neu versuchen; war es da, kurz prüfen, ob der
     * Server noch antwortet (sonst Live TV und Mediathek aus der Übersicht nehmen und regelmäßig nachsehen).
     */
    private fun retryServer() {
        if (connecting) return
        if (!connected) {
            scope.launch { connect() }
            return
        }
        scope.launch {
            val login = loggedIn()
            if ((login && serverReachable()) || !connected) return@launch
            connected = false
            serverFailed = true
            offline(
                if (!login) "Nicht bei Jellyfin angemeldet – TV-Listen und YouTube gehen trotzdem."
                else "Keine Verbindung zum Jellyfin-Server – TV-Listen und YouTube gehen trotzdem.",
            )
            scheduleServerRetry()
        }
    }

    /** Solange Jellyfin fehlt, regelmäßig nachsehen – Live TV und Mediathek kommen dann von selbst dazu. */
    private fun scheduleServerRetry() {
        if (serverRetryJob?.isActive == true) return
        serverRetryJob = scope.launch {
            while (!connected) {
                kotlinx.coroutines.delay(SERVER_RETRY_MS)
                if (!connected && !connecting) connect()
            }
        }
    }

    /** Mit angemeldetem Benutzer starten (auch für die Debug-Vorschau, die sich selbst anmeldet). */
    suspend fun startWithUser(userId: UUID) {
        val t = TtLiveTv(context, api, userId)
        tv = t
        library = TtLibrary(api, userId)
        autoPlayer.audioOffsetMs = t.audioOffsetMs
        showHomeIfIdle()
        // kurz nachfragen, ob der Server überhaupt antwortet (sonst warten die Abfragen bis zu ~40 s)
        val reachable = serverReachable()
        val list = if (!reachable) null else runCatching { t.channels() }.onFailure { Timber.e(it, "Sender laden") }.getOrNull()
        if (list == null) {
            connected = false
            serverFailed = true
            offline("Nicht angemeldet oder keine Verbindung zum Jellyfin-Server – TV-Listen und YouTube gehen trotzdem.")
            scheduleServerRetry()
            return
        }
        serverFailed = false
        connected = true
        offlineText = null
        serverRetryJob?.cancel()
        Timber.i("Jellyfin verbunden, %d Sender", list.size)
        // Übersicht offen: Live TV und Mediathek dazunehmen (es startet nichts von selbst)
        browser.refreshHome()
        onChanged()
    }

    /** Ohne Jellyfin-Server: Hinweis und Übersicht (dort sind die eigenen M3U-Listen). */
    // zuletzt gemeldeter Grund (die 15-s-Wiederholung soll die Übersicht nicht jedes Mal neu aufbauen)
    private var offlineText: String? = null

    private fun offline(text: String) {
        if (text == offlineText) return
        offlineText = text
        Timber.i("Ohne Jellyfin: %s", text)
        // läuft schon etwas (z. B. M3U-Sender, YouTube), nicht dazwischenfunken – nur die Übersicht auffrischen
        if (!showHomeIfIdle()) browser.refreshHome()
        if (stopped && !browser.isOpen) renderer.setMessage(text)
        onChanged()
    }

    /** Beim Start: Übersicht zeigen, solange nichts läuft und keine Liste offen ist; true = gezeigt. */
    private fun showHomeIfIdle(): Boolean {
        if (!stopped || browser.isOpen || youtubeActive || autoPlayer.direct != null) return false
        browser.showHome()
        onChanged()
        return true
    }

    // ---------- eigene M3U-Listen (direkt, ohne Jellyfin-Server) ----------

    /** Sender der zuletzt geöffneten M3U-Liste (für Kanal +/−). */
    private var m3uChannels: List<TtM3uChannel> = emptyList()
    private var m3uName = ""

    /** Läuft gerade ein M3U-Sender: Name seiner Liste, die Liste und der Sender (für die Listen-Taste). */
    val playingM3u: Triple<String, List<TtM3uChannel>, TtM3uChannel>?
        get() = autoPlayer.direct?.takeIf { !stopped && m3uChannels.isNotEmpty() }?.let { Triple(m3uName, m3uChannels, it) }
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

    private val tiles = HashMap<Triple<Int, Int, Int>, Bitmap>()

    /** Farbige Kachel mit weißem Symbol für die Übersicht (Verlauf von [from] nach [to], einmal gezeichnet). */
    fun tile(@androidx.annotation.DrawableRes icon: Int, from: Int, to: Int): Bitmap = tiles.getOrPut(Triple(icon, from, to)) {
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

    /** Kachel mit farbigem Original-Logo (nicht weiß eingefärbt) auf einfarbigem Grund, z. B. Pluto TV. */
    fun logoTile(@androidx.annotation.DrawableRes logo: Int, background: Int): Bitmap = tiles.getOrPut(Triple(logo, background, 0)) {
        val size = TILE_PX
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = background }
        canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size * 0.22f, size * 0.22f, paint)
        androidx.core.content.ContextCompat.getDrawable(context, logo)?.let { d ->
            // Seitenverhältnis des Logos behalten, mittig mit Rand
            val w = size * 0.78f
            val h = w * d.intrinsicHeight / d.intrinsicWidth.coerceAtLeast(1)
            val left = ((size - w) / 2).toInt()
            val top = ((size - h) / 2).toInt()
            d.setBounds(left, top, left + w.toInt(), top + h.toInt())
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
            // eingebaute Listen (Pluto TV usw.): Programm kommt gleich mit der Liste
            if (content != null && content.epg.isNotEmpty()) {
                m3uEpg.putAll(content.epg)
                onEpgLoaded()
            }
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
    /** Eingebaute Listen (Pluto TV, Samsung TV Plus, Rakuten TV): Programm alle 2 Stunden nachladen, solange ein Sender daraus läuft. */
    private var fastEpgJob: kotlinx.coroutines.Job? = null

    private fun fastPlaying(): TtFastSource? = if (stopped) null else autoPlayer.direct?.url?.let(TtFast::channel)

    private fun keepFastEpgFresh() {
        if (fastEpgJob?.isActive == true) return
        fastEpgJob = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(fastPlaying()?.epgRefreshMs ?: break)
                val source = fastPlaying() ?: break
                val epg = runCatching { source.load().epg }.onFailure { Timber.w(it, "%s Programm", source.listName) }.getOrNull()
                if (!epg.isNullOrEmpty() && fastPlaying() != null) {
                    m3uEpg.putAll(epg)
                    onEpgLoaded()
                }
            }
        }
    }

    /** Eingebaute Liste: Stream-Adresse wird gerade geholt (neuer Sender verwirft den alten Versuch). */
    private var fastJob: kotlinx.coroutines.Job? = null

    fun playDirect(channel: TtM3uChannel, channels: List<TtM3uChannel>, listName: String) {
        fastJob?.cancel()
        stopped = false
        cancelRetry(channel.url)
        TtFavorites.played(context, channel.asFav(listName))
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
        val fast = TtFast.channel(channel.url)
        if (fast != null) {
            // eingebaute Liste: Stream-Adresse erst jetzt holen (Sitzung, Weiterleitung, Abruf beim Anbieter)
            fastJob = scope.launch {
                // mit Kopierschutz (RTL+): Stream samt Lizenz, Wiedergabe über ExoPlayer
                val result = runCatching { if (fast.usesDrm) fast.playStream(channel.url) else TtVodStream(fast.streamUrl(channel.url)) }
                    .onFailure { Timber.w(it, fast.listName) }
                if (stopped || active !== this@TtLiveController) return@launch
                val stream = result.getOrNull()
                if (stream == null) {
                    renderer.hideLoading()
                    val reason = result.exceptionOrNull()?.message?.takeIf { fast.usesDrm }
                    renderer.setMessage(reason ?: "${fast.listName} gerade nicht erreichbar")
                    return@launch
                }
                if (fast.usesDrm) autoPlayer.playDirectDrm(channel, stream) else autoPlayer.playDirect(channel, stream.url)
                onChanged()
                keepFastEpgFresh()
            }
            return
        }
        autoPlayer.playDirect(channel)
        onChanged()
    }

    // ---------- automatisch neu verbinden (Funkloch, Tunnel, Stream abgerissen) ----------

    private var retryKey: String? = null
    private var retryCount = 0
    private var retryJob: kotlinx.coroutines.Job? = null
    private var waitingForNetwork = false
    private var playingSince = 0L
    private var lastMediaPositionMs = 0L

    /** Neuer Sender/Titel von Hand gewählt: laufende Wiederholversuche verwerfen (gleicher Sender: Zähler bleibt). */
    private fun cancelRetry(key: String?) {
        retryJob?.cancel()
        retryJob = null
        waitingForNetwork = false
        if (key != retryKey) {
            retryKey = key
            retryCount = 0
        }
    }

    private fun playingNow() {
        if (playingSince == 0L) playingSince = System.currentTimeMillis()
        if (autoPlayer.currentItem != null) lastMediaPositionMs = autoPlayer.positionMs
        if (retryCount > 0 && renderer.hasMessage()) renderer.setMessage(if (moving) movingMessage else null)
    }

    private fun currentKey(): String? = when {
        youtubeActive || stopped -> null
        autoPlayer.direct != null -> autoPlayer.direct?.url
        autoPlayer.currentItem != null -> autoPlayer.currentItem?.id?.toString()
        else -> autoPlayer.current?.id?.toString()
    }

    /** Wiedergabe abgebrochen: mit wachsender Pause neu verbinden; ohne Netz warten, bis es zurück ist. */
    private fun playbackFailed(reason: String) {
        renderer.hideLoading()
        val key = currentKey()
        if (key == null) {
            renderer.setMessage("Kann gerade nicht abgespielt werden\n($reason)")
            return
        }
        if (autoPlayer.currentItem != null) lastMediaPositionMs = maxOf(lastMediaPositionMs, autoPlayer.positionMs)
        // lief der Stream eine Weile stabil, ist das ein neuer Abriss -> wieder von vorn zählen
        if (key != retryKey || (playingSince > 0 && System.currentTimeMillis() - playingSince > STABLE_MS)) retryCount = 0
        retryKey = key
        playingSince = 0
        retryJob?.cancel()
        if (!networkAvailable()) {
            waitingForNetwork = true
            renderer.setMessage("Keine Internetverbindung – geht automatisch weiter, sobald das Netz wieder da ist.")
            return
        }
        if (retryCount >= MAX_RETRIES) {
            // aufgegeben; ein Netzwechsel (z. B. anderes WLAN/Mobilfunk) startet trotzdem noch einmal
            waitingForNetwork = true
            renderer.setMessage("Sender kann gerade nicht abgespielt werden\n($reason)")
            return
        }
        val wait = RETRY_DELAYS[retryCount.coerceAtMost(RETRY_DELAYS.size - 1)]
        retryCount++
        Timber.i("Neu verbinden %d/%d in %d ms (%s)", retryCount, MAX_RETRIES, wait, reason)
        renderer.setMessage("Verbindung unterbrochen – neuer Versuch ($retryCount von $MAX_RETRIES) …")
        retryJob = scope.launch {
            kotlinx.coroutines.delay(wait)
            restartCurrent()
        }
    }

    /** Dasselbe noch einmal starten (Sender, M3U-Sender oder Film an der letzten Stelle). */
    private fun restartCurrent() {
        if (stopped || youtubeActive) return
        val key = retryKey
        autoPlayer.direct?.let { d ->
            if (d.url == key) playDirect(d, m3uChannels, m3uName)
            return
        }
        autoPlayer.currentItem?.let { item ->
            if (item.id.toString() == key) playMedia(item, queue.ifEmpty { listOf(item) }, lastMediaPositionMs * 10_000)
            return
        }
        autoPlayer.current?.let { c -> if (c.id.toString() == key) play(c) }
    }

    private val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private fun networkAvailable(): Boolean {
        val cm = connectivity ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun registerNetwork() {
        val cm = connectivity ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                scope.launch {
                    // Jellyfin fehlte bisher: mit dem neuen Netz gleich wieder versuchen
                    retryServer()
                    if (!waitingForNetwork) return@launch
                    waitingForNetwork = false
                    retryCount = 0
                    Timber.i("Netz wieder da – neu verbinden")
                    renderer.setMessage("Netz wieder da – verbinde …")
                    restartCurrent()
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
    }

    private fun unregisterNetwork() {
        networkCallback?.let { cb -> runCatching { connectivity?.unregisterNetworkCallback(cb) } }
        networkCallback = null
    }

    // ---------- Favoriten und zuletzt gesehen ----------

    /** Eintrag für den laufenden Sender (Jellyfin oder M3U); null bei Mediathek/YouTube/gestoppt. */
    fun currentFav(): TtFav? {
        if (youtubeActive || stopped || mediaActive) return null
        autoPlayer.direct?.let { return it.asFav(m3uName) }
        val c = autoPlayer.current ?: return null
        return c.asFav(tv?.logoUrl(c))
    }

    fun isFavorite(fav: TtFav): Boolean = TtFavorites.isFavorite(context, fav)

    /** Laufenden Sender zu den Favoriten bzw. heraus. */
    fun toggleFavorite(fav: TtFav) {
        val now = TtFavorites.toggle(context, fav)
        renderer.flash(if (now) "★ ${fav.name} ist jetzt Favorit" else "${fav.name} aus den Favoriten entfernt")
    }

    // ohne Jellyfin-Server nur M3U-Sender (Jellyfin-Sender ließen sich nicht abspielen)
    fun favorites(): List<TtFav> = TtFavorites.favorites(context).filter { serverOnline || it.isM3u }
    fun recent(): List<TtFav> = TtFavorites.recent(context).filter { serverOnline || it.isM3u }

    /** Jellyfin-Sender zu Favoriten/Verlauf laden (laufende Sendung, Logo). */
    fun loadFavChannels(favs: List<TtFav>, onLoaded: (Map<UUID, BaseItemDto>) -> Unit) {
        val t = tv ?: return onLoaded(emptyMap())
        val ids = favs.mapNotNull { it.channelId }
        scope.launch {
            val map = runCatching { t.channelsById(ids) }.getOrDefault(emptyMap())
            onLoaded(map)
            loadLogos(map.values.toList()) { browser.refreshCurrent() }
        }
    }

    /** Favorit/Verlaufseintrag abspielen; M3U-Sender schalten mit Kanal +/− innerhalb von [group]. */
    fun playFav(fav: TtFav, group: List<TtFav>, groupName: String) {
        if (fav.isM3u) {
            val channels = group.filter { it.isM3u }.map { it.asM3u() }
            playDirect(fav.asM3u(), channels, fav.list ?: groupName)
            m3uName = groupName
            return
        }
        val t = tv ?: return renderer.setMessage("Jellyfin-Server nicht erreichbar")
        val id = fav.channelId ?: return
        val known = t.channel(id)
        if (known != null) return play(known)
        scope.launch {
            val c = runCatching { t.channelsById(listOf(id))[id] }.getOrNull()
            if (c != null) play(c) else renderer.setMessage("${fav.name} gibt es nicht mehr")
        }
    }

    // ---------- Sprachbefehle ----------

    /** „Hey Google, spiele ZDF auf Jellyfin AA“ an die laufende Live-TV-Sitzung: Sender suchen und starten. */
    fun playByVoice(query: String) {
        scope.launch { playVoice(query, minScore = 1, reportMiss = true) }
    }

    /** Passenden Sender suchen (Jellyfin, aktuelle M3U-Liste, Favoriten, zuletzt gesehen) und starten; false = keiner. */
    suspend fun playVoice(query: String, minScore: Int, reportMiss: Boolean): Boolean {
        val t = tv
        val jellyfin = if (t != null) runCatching { t.channels() + t.allChannels() }.getOrDefault(emptyList()).distinctBy { it.id } else emptyList()
        // eingebaute Listen immer dabei (Pluto TV, Samsung TV Plus, Rakuten TV – auch ohne Eintrag in den TV-Listen);
        // Kanal +/− schaltet danach in der Kategorie
        val fast = kotlinx.coroutines.coroutineScope {
            TtFast.sources.map { source ->
                async { runCatching { source to source.cached() }.onFailure { Timber.w(it, "Sprachsuche %s", source.listName) }.getOrNull() }
            }.mapNotNull { it.await() }
        }
        fast.forEach { (_, content) -> m3uEpg.putAll(content.epg) }
        val fastChannels = fast.flatMap { (_, content) -> content.channels }
        val m3u = (m3uChannels.map { it to m3uName } +
            fast.flatMap { (source, content) -> content.channels.map { it to "${source.listName} · ${it.group ?: "Alle Sender"}" } } +
            (favorites() + recent()).filter { it.isM3u }.map { it.asM3u() to (it.list ?: "Favoriten") })
            .distinctBy { it.first.url }
        val candidates = jellyfin.map { TtVoice.Candidate(TtLiveTv.label(it), it.name.orEmpty(), it.channelNumber, it) } +
            m3u.map { (c, list) -> TtVoice.Candidate(c.name, c.name, null, c to list) }
        // eindeutiger Sender zuerst; sonst Film/Serie aus der Mediathek; sonst (eigene Sitzung) auch ein schwacher Sendertreffer
        val strong = TtVoice.best(query, candidates, maxOf(minScore, VOICE_MIN_SCORE))
        if (strong == null && playVoiceMedia(query, VOICE_MEDIA_MIN_SCORE)) return true
        when (val hit = (strong ?: TtVoice.best(query, candidates, minScore))?.value) {
            is BaseItemDto -> {
                browser.close()
                play(hit)
            }
            is Pair<*, *> -> {
                val c = hit.first as TtM3uChannel
                val list = hit.second as String
                browser.close()
                val sameList = m3uChannels.any { it.url == c.url }
                val source = TtFast.channel(c.url)
                val fastGroup = if (!sameList && source != null) fastChannels.filter { it.group == c.group && TtFast.channel(it.url) === source }.takeIf { it.isNotEmpty() } else null
                when {
                    sameList -> playDirect(c, m3uChannels, m3uName)
                    fastGroup != null -> playDirect(c, fastGroup, list)
                    else -> playDirect(c, listOf(c), list)
                }
            }
            else -> {
                if (reportMiss) renderer.flash("„$query“ – keinen passenden Sender, Film oder Serie gefunden")
                return false
            }
        }
        return true
    }

    /**
     * Sprachbefehl für die Mediathek: bester Film, beste Serie (nächste ungesehene Folge) oder Folge zum Begriff;
     * Filme laufen an der Stelle weiter, an der man aufgehört hat. false = nichts Passendes.
     */
    private suspend fun playVoiceMedia(query: String, minScore: Int): Boolean {
        val lib = library ?: return false
        if (!serverOnline) return false
        val found = runCatching { lib.searchVideos(TtVoice.searchText(query)) }.onFailure { Timber.w(it, "Sprachsuche Mediathek") }
            .getOrNull().orEmpty()
        if (found.isEmpty()) return false
        // Filme und Serien vor einzelnen Folgen (bei gleicher Übereinstimmung)
        val ordered = found.sortedBy { if (it.type == org.jellyfin.sdk.model.api.BaseItemKind.EPISODE) 1 else 0 }
        val hit = TtVoice.best(query, ordered.map { TtVoice.Candidate(it.name.orEmpty(), it.name.orEmpty(), null, it) }, minScore)
            ?.value as? BaseItemDto ?: return false
        val item = if (hit.type == org.jellyfin.sdk.model.api.BaseItemKind.SERIES) lib.nextEpisode(hit) ?: return false else hit
        val ticks = item.userData?.takeIf { it.played != true }?.playbackPositionTicks ?: 0
        Timber.i("Sprachbefehl Mediathek: %s -> %s", query, item.name)
        browser.close()
        playMedia(item, listOf(item), ticks)
        renderer.flash("▶ ${TtLibrary.title(item)}")
        return true
    }

    // ---------- Bedienung ----------

    fun play(channel: BaseItemDto) {
        fastJob?.cancel()
        val t = tv ?: return
        stopped = false
        cancelRetry(channel.id.toString())
        TtFavorites.played(context, channel.asFav(t.logoUrl(channel)))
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
                playbackFailed(it.message ?: it.javaClass.simpleName)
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
            renderer.setMessage("Läuft gerade in der anderen Ansicht von Watchify.")
            return
        }
        autoPlayer.currentItem?.let { item ->
            takenOverMedia = item to autoPlayer.positionMs * 10_000
            autoPlayer.stop()
            renderer.setMessage("Läuft gerade in der anderen Ansicht von Watchify.")
            return
        }
        takenOver = autoPlayer.current
        autoPlayer.stop()
        renderer.setMessage("Läuft gerade in der anderen Ansicht von Watchify.")
    }

    /** Ansicht wieder sichtbar: war sie von der anderen Variante angehalten, Sender fortsetzen. */
    fun resume() {
        retryServer()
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
        TtLiveTv.setAudioOffset(context, ms)
        val value = TtLiveTv.audioOffset(context)
        autoPlayer.audioOffsetMs = value
        autoPlayer.vlc.audioDelayMs = value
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
        fastJob?.cancel()
        cancelRetry(null)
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
        if (node is TtNode.Vod) {
            val source = TtVod.source(node.source) ?: return onLoaded(emptyList())
            scope.launch {
                val search = node.key.takeIf { it.startsWith(TtVod.SEARCH) }?.removePrefix(TtVod.SEARCH)
                onLoaded(runCatching { if (search != null) source.search(search) else source.entries(node.key) }.onFailure { Timber.e(it, "%s %s", source.name, node.title) }.getOrNull())
            }
            return
        }
        val lib = library ?: return onLoaded(emptyList())
        scope.launch {
            onLoaded(runCatching { lib.entries(node) }.onFailure { Timber.e(it, "Mediathek %s", node.title) }.getOrNull())
        }
    }

    private val imageQueue = ArrayDeque<TtEntry>()
    private val imageLoading = HashSet<UUID>()
    private var imageJob: kotlinx.coroutines.Job? = null

    /**
     * Bild eines Eintrags nachladen, sobald die Zeile sichtbar wird (lange Listen wie „Alle Filme“ nicht komplett);
     * zuletzt angefragte zuerst, Liste wird alle paar Bilder aufgefrischt.
     */
    fun requestImage(e: TtEntry) {
        val id = e.imageId ?: return
        if (e.imageUrl == null || id in images || !imageLoading.add(id)) return
        imageQueue.addLast(e)
        if (imageJob?.isActive == true) return
        imageJob = scope.launch {
            val loader = SingletonImageLoader.get(context)
            var count = 0
            while (imageQueue.isNotEmpty()) {
                val next = imageQueue.removeLast()
                val image = runCatching {
                    loader.execute(ImageRequest.Builder(context).data(next.imageUrl).allowHardware(false).build()).image
                }.getOrNull()
                next.imageId?.let { imageLoading.remove(it) }
                if (image != null) images[next.imageId!!] = image.toBitmap()
                if (++count % IMAGE_REFRESH == 0) browser.refreshCurrent()
            }
            browser.refreshCurrent()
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
        if (entry.imageUrl != null && TtVod.owns(item.id)) vodImages[item.id] = entry.imageUrl
        playMedia(item, entry.queue.ifEmpty { listOf(item) }, entry.startTicks ?: 0)
        return true
    }

    /** Film/Folge/Titel abspielen; [queue] = was danach kommt (beginnt mit [item]). */
    fun playMedia(item: BaseItemDto, list: List<BaseItemDto>, startTicks: Long = 0) {
        fastJob?.cancel()
        if (TtVod.owns(item.id)) return playVod(item, list, startTicks)
        val t = tv ?: return
        stopped = false
        cancelRetry(item.id.toString())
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
                playbackFailed(it.message ?: it.javaClass.simpleName)
            }
            onChanged()
        }
        onChanged()
    }

    /** Film aus Netzkino/JustWatch TV (ohne Jellyfin): Adresse frisch holen, dann wie die Mediathek abspielen. */
    private fun playVod(item: BaseItemDto, list: List<BaseItemDto>, startTicks: Long) {
        stopped = false
        cancelRetry(item.id.toString())
        if (youtubeActive) {
            youtubeActive = false
            renderer.setYouTube(null)
        }
        active?.takeIf { it !== this }?.takeOver()
        active = this
        takenOver = null
        takenOverMedia = null
        takenOverDirect = null
        queue = list
        queueIndex = list.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        renderer.setMessage(if (moving) movingMessage else null)
        renderer.setVideoHidden(moving)
        renderer.setMedia(item, vodImages[item.id], queueText())
        fastJob = scope.launch {
            val stream = runCatching { TtVod.stream(item.id) }.onFailure { Timber.w(it, "Film %s", item.name) }
            if (stopped || active !== this@TtLiveController) return@launch
            val s = stream.getOrNull()
            if (s == null) {
                renderer.hideLoading()
                renderer.setMessage("Film kann gerade nicht abgespielt werden\n(${stream.exceptionOrNull()?.message ?: "nicht gefunden"})")
                onChanged()
                return@launch
            }
            autoPlayer.playVod(item, s, startTicks / 10_000)
            onChanged()
        }
        onChanged()
    }

    /** Cover der Filme aus Netzkino/JustWatch TV (Kennung -> Adresse) für die Infoleiste. */
    private val vodImages = HashMap<UUID, String>()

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
        fastJob?.cancel()
        if (youtubeActive) return
        cancelRetry(null)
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
        private const val TILE_PX = 320
        private const val MAX_IMAGES = 300
        private const val IMAGE_REFRESH = 6
        const val FORWARD_MS = 30_000L
        const val BACK_MS = 10_000L
        private const val RESTART_MS = 5_000L
        private const val RESUME_AFTER_CRASH_MS = 5 * 60_000L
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

        // geöffnete Einstiege (für Sprachbefehle über die Mediathek-Sitzung)
        private val alive = ArrayList<TtLiveController>()

        /**
         * Sprachbefehl aus der Medien-App („Hey Google, spiele ZDF auf Jellyfin AA“): ist ein Live-TV-Einstieg offen,
         * dort den passenden Sender starten. false = kein Einstieg offen (dann sucht die Mediathek wie bisher).
         */
        suspend fun handleVoice(query: String): Boolean = kotlinx.coroutines.withContext(Dispatchers.Main) {
            val target = active?.takeIf { it in alive } ?: alive.lastOrNull() ?: return@withContext false
            // nur eindeutige Treffer – sonst war vermutlich Musik gemeint („spiele Beatles“)
            target.playVoice(query, minScore = VOICE_MIN_SCORE, reportMiss = false)
        }

        private const val VOICE_MIN_SCORE = 70
        private const val VOICE_MEDIA_MIN_SCORE = 50

        private const val MAX_RETRIES = 6
        private const val QUICK_CHECK_MS = 4_000L
        private const val SERVER_RETRY_MS = 15_000L
        private val RETRY_DELAYS = longArrayOf(1_500, 3_000, 5_000, 8_000, 12_000, 20_000)
        private const val STABLE_MS = 30_000L
    }
}
