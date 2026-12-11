package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Tuner-Tags: Zugriff auf die öffentliche Schnittstelle der ARD Mediathek (ohne Anmeldung, ohne Kopierschutz). */
internal object TtArdApi {
    const val BASE = "https://api.ardmediathek.de/page-gateway/"

    fun get(pathOrUrl: String): JSONObject {
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else BASE + pathOrUrl
        return JSONObject(String(TtM3u.download(url, 8 * 1024 * 1024), Charsets.UTF_8))
    }

    /** Bild-Adresse aus der Vorlage (…?w={width}…). */
    fun image(o: JSONObject?, width: Int = 480): String? =
        o?.optJSONObject("images")?.let { imgs -> imgs.optJSONObject("aspect16x9") ?: imgs.optJSONObject("aspect1x1") }
            ?.optString("src")?.takeIf { it.startsWith("http") }?.replace("{width}", width.toString())

    /** Stream (HLS, sonst MP4) eines Eintrags aus seiner Seite (Folge, Film oder Livestream). */
    fun stream(itemId: String): TtVodStream {
        val item = get("pages/ard/item/${enc(itemId)}?embedded=true")
        val widgets = item.optJSONArray("widgets") ?: JSONArray()
        val player = (0 until widgets.length()).mapNotNull { widgets.optJSONObject(it) }.firstOrNull { it.has("mediaCollection") }
            ?: error("ARD: nicht verfügbar")
        if (player.optBoolean("blockedByFsk")) error("Jugendschutz: erst ab 22 bzw. 23 Uhr verfügbar")
        val streams = player.optJSONObject("mediaCollection")?.optJSONObject("embedded")?.optJSONArray("streams") ?: error("ARD: kein Stream")
        val main = (0 until streams.length()).mapNotNull { streams.optJSONObject(it) }.let { all -> all.firstOrNull { it.optString("kind") == "main" } ?: all.firstOrNull() }
            ?: error("ARD: kein Stream")
        val media = main.optJSONArray("media") ?: error("ARD: kein Stream")
        val list = (0 until media.length()).mapNotNull { media.optJSONObject(it) }
        val hls = list.firstOrNull { it.optString("mimeType").contains("mpegurl", ignoreCase = true) }
        val mp4 = list.filter { it.optString("mimeType") == "video/mp4" }.maxByOrNull { it.optInt("maxVResolutionPx", 0) }
        val pick = hls ?: mp4 ?: error("ARD: kein Stream")
        val url = pick.optString("url").let { if (it.startsWith("//")) "https:$it" else it }
        return TtVodStream(url, if (pick === hls) "application/x-mpegURL" else "video/mp4")
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/**
 * Tuner-Tags: ARD-Livestreams als eingebaute TV-Liste (Adresse „ard:de“): Das Erste, Dritte (mit allen Regional-
 * fassungen), ONE, tagesschau24, ARD alpha, phoenix, KiKA, 3sat, arte. Liste aus der ARD Mediathek, laufende und
 * nächste Sendung von programm-api.ard.de; Stream (HLS, ohne Kopierschutz) erst beim Abspielen über VLC.
 */
object TtArd : TtFastSource {
    const val LIST_URL = "ard:de"
    const val LIST_NAME = "ARD"
    override val listUrl = LIST_URL
    override val listName = LIST_NAME
    override val epgRefreshMs = 20 * 60_000L

    private const val CHANNEL_PREFIX = "ard:channel/"
    private const val MAIN = "Hauptprogramme"
    private const val REGIONAL = "Regionalprogramme"
    private const val NOWNEXT = "https://programm-api.ard.de/nownext/api/channel?channel=%s&pastHours=0&futureEvents=2"

    private val cache = TtFastCache()

    override fun isList(url: String): Boolean = url.equals(LIST_URL, ignoreCase = true)
    override fun isChannel(url: String): Boolean = url.startsWith(CHANNEL_PREFIX)

    override suspend fun cached(maxAgeMs: Long): TtM3uContent = cache.get(maxAgeMs) ?: load()

    override suspend fun load(): TtM3uContent = withContext(Dispatchers.IO) {
        // Liste „Unsere TV-Programme live“ der Startseite (Reihenfolge der ARD)
        val home = TtArdApi.get("pages/ard/home?embedded=true")
        val widgets = home.optJSONArray("widgets") ?: JSONArray()
        val liveWidget = (0 until widgets.length()).mapNotNull { widgets.optJSONObject(it) }
            .firstOrNull { w -> w.optJSONArray("teasers")?.let { t -> (0 until t.length()).count { t.optJSONObject(it)?.optString("type") == "live" } > 3 } == true }
            ?: error("ARD: keine Livestreams")
        val teasers = liveWidget.optJSONArray("teasers") ?: JSONArray()
        val channels = ArrayList<TtM3uChannel>()
        val seen = HashSet<String>()
        fun add(id: String, name: String, image: String?, group: String) {
            if (!seen.add(id)) return
            channels += TtM3uChannel(name, CHANNEL_PREFIX + id, image, group, channels.size + 1, id, name)
        }
        var firstId: String? = null
        for (i in 0 until teasers.length()) {
            val t = teasers.optJSONObject(i) ?: continue
            if (t.optString("type") != "live") continue
            val id = t.optJSONObject("links")?.optJSONObject("target")?.optString("id")?.takeIf { it.isNotBlank() } ?: continue
            if (firstId == null) firstId = id
            add(id, t.optString("shortTitle").ifBlank { t.optString("mediumTitle") }, TtArdApi.image(t), MAIN)
        }
        // Regionalfassungen (NDR Hamburg, WDR Aachen …): stehen bei jedem Livestream unter „relates“
        firstId?.let { id ->
            runCatching {
                val item = TtArdApi.get("pages/ard/item/${TtArdApi.enc(id)}?embedded=true")
                val relates = item.optJSONArray("widgets")?.optJSONObject(0)?.optJSONArray("relates") ?: JSONArray()
                for (i in 0 until relates.length()) {
                    val r = relates.optJSONObject(i) ?: continue
                    if (r.optString("coreAssetType") != "PERMANENT_LIVESTREAM") continue
                    val rid = r.optJSONObject("links")?.optJSONObject("target")?.optString("id")?.takeIf { it.isNotBlank() } ?: continue
                    add(rid, r.optString("shortTitle").ifBlank { r.optString("title") }, TtArdApi.image(r), REGIONAL)
                }
            }
        }
        if (channels.isEmpty()) error("ARD: keine Livestreams")
        TtM3uContent(channels, emptyList(), epg(channels)).let(cache::put)
    }

    /** Laufende und nächste Sendungen aller Sender (parallel, höchstens 8 gleichzeitig). */
    private suspend fun epg(channels: List<TtM3uChannel>): Map<String, List<TtProgramme>> = coroutineScope {
        val limit = Semaphore(8)
        channels.map { c ->
            async(Dispatchers.IO) {
                limit.withPermit {
                    runCatching {
                        val json = JSONObject(String(TtM3u.download(NOWNEXT.format(TtArdApi.enc(c.tvgId.orEmpty()))), Charsets.UTF_8))
                        val events = json.optJSONArray("events") ?: JSONArray()
                        c.url to (0 until events.length()).mapNotNull { i ->
                            val e = events.optJSONObject(i) ?: return@mapNotNull null
                            val start = time(e.optString("startDate")) ?: return@mapNotNull null
                            val stop = time(e.optString("endDate")) ?: return@mapNotNull null
                            val title = e.optJSONObject("title")
                            TtProgramme(start, stop, title?.optString("short")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null,
                                title.optString("subTitle").takeIf { it.isNotBlank() && it != "null" }, e.optString("synopsis").takeIf { it.isNotBlank() && it != "null" })
                        }.sortedBy { it.start }
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull().filter { it.second.isNotEmpty() }.toMap()
    }

    private fun time(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()

    override suspend fun streamUrl(channelUrl: String): String = withContext(Dispatchers.IO) {
        TtArdApi.stream(channelUrl.removePrefix(CHANNEL_PREFIX)).url
    }
}

/**
 * Tuner-Tags: ARD Mediathek (Filme, Serien, Dokus, Rubriken, Sender) – Seiten bestehen aus Reihen mit Einträgen;
 * Einträge mit Seite „…/item/…“ spielen (HLS, ohne Kopierschutz), Sendungen öffnen ihre Folgen.
 * Schlüssel: "" = Start, „page:<url>“ = Seite, „list:<url>“ = Reihe (seitenweise).
 */
object TtArdVod : TtVodSource {
    override val id = "ard"
    override val name = "ARD Mediathek"

    private const val PAGE_SIZE = 48
    private const val MAX_PAGES = 6
    private const val SEARCH_SHOWS = 12

    private val items = ConcurrentHashMap<UUID, String>()

    override fun owns(item: UUID) = items.containsKey(item)

    override suspend fun stream(item: UUID): TtVodStream? = items[item]?.let { withContext(Dispatchers.IO) { TtArdApi.stream(it) } }

    override val searchable = true

    /** Suche der Mediathek: erst passende Sendungen, dann einzelne Videos (spielen nacheinander). */
    override suspend fun search(query: String): List<TtEntry> = withContext(Dispatchers.IO) {
        val q = TtArdApi.enc(query)
        val shows = runCatching { teasers(TtArdApi.get("widgets/ard/search/grouping?searchString=$q&pageNumber=0&pageSize=$SEARCH_SHOWS")) }
            .onFailure { timber.log.Timber.w(it, "ARD Suche Sendungen") }.getOrDefault(emptyList())
        val videos = teasers(TtArdApi.get("widgets/ard/search/vod?searchString=$q&pageNumber=0&pageSize=$PAGE_SIZE"))
        val queue = videos.mapNotNull { it.play }
        shows + if (queue.size < 2) videos else videos.map { e -> if (e.play != null) TtEntry(e.title, e.subtitle, e.imageId, e.imageUrl, play = e.play, queue = queue) else e }
    }

    override suspend fun entries(key: String): List<TtEntry> = withContext(Dispatchers.IO) {
        when {
            key.isEmpty() -> root()
            key.startsWith("page:") -> page(key.removePrefix("page:"))
            key.startsWith("list:") -> list(key.removePrefix("list:"))
            else -> emptyList()
        }
    }

    private fun root(): List<TtEntry> {
        val start = listOf(
            TtEntry("Startseite", "Empfehlungen der ARD", open = TtNode.Vod(id, "page:pages/ard/home?embedded=true", "Startseite")),
            TtEntry("Filme", open = TtNode.Vod(id, "page:pages/ard/editorial/filme?embedded=true", "Filme")),
            TtEntry("Serien", open = TtNode.Vod(id, "page:pages/ard/editorial/serien?embedded=true", "Serien")),
            TtEntry("Dokus", open = TtNode.Vod(id, "page:pages/ard/editorial/dokus?embedded=true", "Dokus")),
        )
        // alle Rubriken der ARD (Krimi, Kinder, Sport, Comedy …)
        val rubriken = runCatching { TtArdApi.get("widgets/ard/compilation/alle-rubriken").optJSONArray("teasers") }.getOrNull()
        val more = rubriken?.let { t -> (0 until t.length()).mapNotNull { t.optJSONObject(it)?.let(::entry) } }.orEmpty()
            .filter { e -> start.none { it.title.equals(e.title, ignoreCase = true) } }
        return start + more + TtEntry("Sender", "Das Erste, Dritte, ONE, arte, 3sat …", open = TtNode.Vod(id, "list:sender", "Sender"))
    }

    /** Seite: Reihen mit Titel als Ordner; eine einzige Reihe (z. B. Folgen einer Sendung) gleich als Liste. */
    private fun page(url: String): List<TtEntry> {
        val json = TtArdApi.get(url)
        val widgets = json.optJSONArray("widgets") ?: JSONArray()
        val rows = (0 until widgets.length()).mapNotNull { widgets.optJSONObject(it) }
            .filter { (it.optJSONArray("teasers")?.length() ?: 0) > 0 || it.optJSONObject("pagination")?.optInt("totalElements", 0) ?: 0 > 0 }
            .filter { it.optString("type") !in setOf("navigation", "top_navigation", "banner", "player_ondemand", "player_live") }
        if (rows.size == 1) return list(rows[0].optJSONObject("links")?.optJSONObject("self")?.optString("href") ?: return teasers(rows[0]))
        return rows.mapNotNull { w ->
            val title = w.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
            val href = w.optJSONObject("links")?.optJSONObject("self")?.optString("href")
            val total = w.optJSONObject("pagination")?.optInt("totalElements", 0) ?: 0
            if (href.isNullOrBlank()) null else TtEntry(title, if (total > 0) "$total Einträge" else null, open = TtNode.Vod(id, "list:$href", title))
        }
    }

    /** Reihe seitenweise laden; Folgen einer Liste spielen nacheinander. */
    private fun list(url: String): List<TtEntry> {
        if (url == "sender") return senders()
        val result = ArrayList<TtEntry>()
        var page = 0
        while (page < MAX_PAGES) {
            val pageUrl = withPage(url, page)
            val json = TtArdApi.get(pageUrl)
            result += teasers(json)
            val p = json.optJSONObject("pagination") ?: break
            val total = p.optInt("totalElements", 0)
            if (result.size >= total || (json.optJSONArray("teasers")?.length() ?: 0) == 0) break
            page++
        }
        val queue = result.mapNotNull { it.play }
        return if (queue.size < 2) result else result.map { e -> if (e.play != null) TtEntry(e.title, e.subtitle, e.imageId, e.imageUrl, play = e.play, queue = queue) else e }
    }

    /** Seiten der einzelnen Sender (Das Erste, BR, …, arte). */
    private fun senders(): List<TtEntry> = listOf(
        "daserste" to "Das Erste", "br" to "BR", "hr" to "hr", "mdr" to "MDR", "ndr" to "NDR", "radiobremen" to "Radio Bremen",
        "rbb" to "rbb", "sr" to "SR", "swr" to "SWR", "wdr" to "WDR", "one" to "ONE", "alpha" to "ARD alpha",
        "tagesschau24" to "tagesschau24", "phoenix" to "phoenix", "kika" to "KiKA", "3sat" to "3sat", "arte" to "arte",
    ).map { (code, title) -> TtEntry(title, open = TtNode.Vod(id, "page:pages/$code/home?embedded=true", title)) }

    private fun withPage(url: String, page: Int): String {
        val base = url.replace(Regex("""([?&])pageNumber=\d+&?"""), "$1").replace(Regex("""([?&])pageSize=\d+&?"""), "$1").trimEnd('&', '?')
        val sep = if (base.contains('?')) "&" else "?"
        return "$base${sep}pageNumber=$page&pageSize=$PAGE_SIZE"
    }

    private fun teasers(json: JSONObject): List<TtEntry> {
        val t = json.optJSONArray("teasers") ?: return emptyList()
        return (0 until t.length()).mapNotNull { t.optJSONObject(it)?.let(::entry) }
    }

    private fun entry(t: JSONObject): TtEntry? {
        val target = t.optJSONObject("links")?.optJSONObject("target") ?: return null
        val href = target.optString("href").takeIf { it.startsWith(TtArdApi.BASE) } ?: return null
        fun text(k: String) = t.optString(k).takeIf { it.isNotBlank() && it != "null" }
        val title = text("mediumTitle") ?: text("shortTitle") ?: text("longTitle") ?: return null
        val image = TtArdApi.image(t)
        val itemId = target.optString("id").takeIf { it.isNotBlank() }
        if (href.contains("/item/") && itemId != null) {
            val uuid = TtVod.uuid("ard:$itemId")
            items[uuid] = itemId
            val minutes = t.optInt("duration", 0).takeIf { it > 0 }?.let { (it + 30) / 60 }
            val show = t.optJSONObject("show")?.optString("title")?.takeIf { it.isNotBlank() && it != title }
            val date = text("broadcastedOn")?.take(10)?.split('-')?.let { if (it.size == 3) "${it[2]}.${it[1]}.${it[0]}" else null }
            val sub = listOfNotNull(show, minutes?.let { "$it Min." }, date, if (t.optString("type") == "live") "live" else null).joinToString(" · ").ifBlank { null }
            return TtEntry(title, sub, imageId = uuid, imageUrl = image, play = TtVod.movie(uuid, title, null, minutes, text("synopsis")))
        }
        // Sendung, Rubrik, Sammlung, Sender-Seite: als Seite öffnen (Sendungen mit Staffeln)
        val url = if (href.contains("/grouping/") && !href.contains("seasoned")) "$href&seasoned=true" else href
        return TtEntry(title, if (t.optString("type") == "show") "Sendung" else null, imageId = image?.let { TtVod.uuid("ard-img:$href") }, imageUrl = image,
            open = TtNode.Vod(id, "page:$url", title))
    }
}
